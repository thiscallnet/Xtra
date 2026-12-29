package com.github.andreyasadchy.xtra.ui.chat.v2.ui

import android.os.SystemClock
import android.util.Log
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.model.chat.Emote
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.chat.ChatReadWebSocket
import com.github.andreyasadchy.xtra.util.chat.ChatUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/** Anonymous read-only sample. Keep only message bodies and arrival buckets in memory. */
internal class ChatCapture private constructor(
    private val channel: String,
    val batches: List<List<String>>,
    val catalog: Map<String, Emote>,
    val images: Map<String, ByteArray>,
) {
    val history = batches.flatten().takeLast(64)

    /** Socket callbacks are serialized. Read their counters only after joining the IO job. */
    class Reader(private val consume: (String, String?) -> Unit) : ChatReadWebSocket.Listener {
        private var connections = 0
        private var disconnects = 0
        private lateinit var job: Job
        private val stop = CancellationException("Chat measurement ended")
        private val expectedStop = CompletableDeferred<Boolean>()

        fun start(connect: (ChatReadWebSocket.Listener) -> Job) {
            job = connect(this)
            job.invokeOnCompletion { expectedStop.complete(it === stop) }
        }

        override suspend fun onConnect() { connections++ }
        override suspend fun onDisconnect(message: String, fullMsg: String?) { disconnects++ }

        override suspend fun onChatMessage(message: ChatUtils.IRCMessage, userNotice: Boolean) {
            if (userNotice) return
            val text = ChatUtils.parseChatMessage(message).message ?: return
            consume(text, message.tags["room-id"])
        }

        suspend fun finish(): String = withContext(NonCancellable) {
            job.cancel(stop)
            job.join()
            val terminated = !expectedStop.await()
            // A clean server close during reconnect backoff need not notify the IRC listener.
            // These counters detect observed interruptions, not end-to-end delivery.
            val stats = "connections=$connections disconnects=$disconnects terminated=$terminated delivery=unverified"
            check(!terminated && connections == 1 && disconnects == 0) { "Interrupted chat sample: $stats" }
            stats
        }
    }

    /** For a live smoke test, only the history and asset cache come from the sample. */
    class LiveRows {
        private val pending = ArrayBlockingQueue<String>(256)
        val reader = Reader { text, _ -> offer(text) }
        val queued get() = pending.size
        @Volatile var overflow = 0
            private set

        fun offer(text: String) {
            if (!pending.offer(text)) overflow++
        }

        fun drain(): List<String> = ArrayList<String>().also { pending.drainTo(it, LIMIT) }
    }

    fun listen(app: XtraApp, scope: CoroutineScope): LiveRows {
        val rows = LiveRows()
        rows.reader.start { ChatReadWebSocket(channel, app.xtraModule.trustManager, it).connect(scope) }
        return rows
    }

    companion object {
        const val INTERVAL_MS = 100L
        private const val BUCKETS = 80
        private const val LIMIT = 64

        fun read(app: XtraApp, channel: String): ChatCapture = runBlocking {
            require(channel.matches(Regex("[a-zA-Z0-9_]{1,25}")))
            val batches = List(BUCKETS) { mutableListOf<String>() }
            val started = CompletableDeferred<Long>()
            var overflow = 0
            var start = -1L
            var room: String? = null
            val reader = Reader { text, roomId ->
                val now = SystemClock.elapsedRealtime()
                if (start == -1L) {
                    room = roomId
                    start = now
                    started.complete(now)
                }
                val bucket = batches.getOrNull(((now - start) / INTERVAL_MS).toInt()) ?: return@Reader
                if (bucket.size < LIMIT) bucket.add(text) else overflow++
            }
            reader.start { ChatReadWebSocket(channel, app.xtraModule.trustManager, it).connect(this) }
            val status: String
            try {
                val first = withTimeout(12_000) { started.await() }
                delay(first + INTERVAL_MS * BUCKETS - SystemClock.elapsedRealtime())
            } finally {
                status = reader.finish()
            }
            val total = batches.sumOf { it.size }
            Log.i("VideoBench", "chatCaptureMs=${INTERVAL_MS * BUCKETS} messages=$total peak100ms=${batches.maxOf { it.size }} overflow=$overflow $status")
            check(overflow == 0) { "Chat exceeded per-batch history capacity" }
            val id = checkNotNull(room).also { require(it.all(Char::isDigit)) }
            val repository = app.xtraModule.playerRepository
            val catalog = repository.loadSTVUser(repository.loadSTVUserResponse(C.OKHTTP, id), true)
                .second.orEmpty().filter { !it.isOverlayEmote }.associateBy { it.name.orEmpty() }
            val words = batches.flatten().flatMap { it.split(' ') }.groupingBy { it }.eachCount()
            val client = OkHttpClient.Builder().callTimeout(3, TimeUnit.SECONDS).followRedirects(false).build()
            val images = mutableMapOf<String, ByteArray>()
            val loaded = mutableMapOf<String, Emote>()
            // Freeze a bounded working set. Unmatched tokens stay in the text.
            for (name in words.keys.filter { it in catalog }.sortedByDescending { words[it] }.take(16)) {
                val emote = catalog[name] ?: continue
                val url = emote.url2x ?: emote.url1x ?: continue
                if (!url.startsWith("https://cdn.7tv.app/emote/")) continue
                val request = Request.Builder().url(url).build()
                try {
                    client.newCall(request).execute().use { response ->
                        val source = response.body.source()
                        if (response.isSuccessful && !source.request(512L * 1024 + 1) && !source.exhausted()) {
                            images[url] = source.readByteArray()
                            loaded[name] = emote
                        }
                    }
                } catch (_: IOException) {
                    // This token remains text in every run.
                }
            }
            Log.i("VideoBench", "catalog=${catalog.size} loaded=${loaded.size} occurrences=${loaded.keys.sumOf { words.getValue(it) }}")
            ChatCapture(channel, batches, loaded, images)
        }
    }
}
