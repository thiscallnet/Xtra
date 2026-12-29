package com.github.andreyasadchy.xtra.ui.chat.v2.ui

import android.os.SystemClock
import android.util.Log
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.model.chat.Emote
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.chat.ChatReadWebSocket
import com.github.andreyasadchy.xtra.util.chat.ChatUtils
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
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

    /** For a live smoke test, only the history and asset cache come from the sample. */
    class LiveRows {
        private val pending = ArrayBlockingQueue<String>(256)
        @Volatile var overflow = 0
            private set

        fun offer(text: String) {
            if (!pending.offer(text)) overflow++
        }

        fun drain(): List<String> = ArrayList<String>().also { pending.drainTo(it, LIMIT) }
    }

    fun listen(app: XtraApp, scope: CoroutineScope): LiveRows {
        val rows = LiveRows()
        ChatReadWebSocket(channel, app.xtraModule.trustManager, object : ChatReadWebSocket.Listener {
            override suspend fun onChatMessage(message: ChatUtils.IRCMessage, userNotice: Boolean) {
                if (!userNotice) ChatUtils.parseChatMessage(message).message?.let(rows::offer)
            }
        }).connect(scope)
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
            val socket = ChatReadWebSocket(channel, app.xtraModule.trustManager, object : ChatReadWebSocket.Listener {
                override suspend fun onChatMessage(message: ChatUtils.IRCMessage, userNotice: Boolean) {
                    if (userNotice) return
                    val text = ChatUtils.parseChatMessage(message).message ?: return
                    val now = SystemClock.elapsedRealtime()
                    if (start == -1L) {
                        room = message.tags["room-id"]
                        start = now
                        started.complete(now)
                    }
                    val bucket = batches.getOrNull(((now - start) / INTERVAL_MS).toInt()) ?: return
                    if (bucket.size < LIMIT) bucket.add(text) else overflow++
                }
            })
            val job = socket.connect(this)
            try {
                val first = withTimeout(12_000) { started.await() }
                delay(first + INTERVAL_MS * BUCKETS - SystemClock.elapsedRealtime())
            } finally {
                socket.disconnect(job)
                job.join()
            }
            val total = batches.sumOf { it.size }
            Log.i("VideoBench", "chatCaptureMs=${INTERVAL_MS * BUCKETS} messages=$total peak100ms=${batches.maxOf { it.size }} overflow=$overflow")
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
