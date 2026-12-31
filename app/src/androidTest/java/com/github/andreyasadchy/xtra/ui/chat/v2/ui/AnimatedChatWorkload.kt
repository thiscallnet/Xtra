package com.github.andreyasadchy.xtra.ui.chat.v2.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.FrameLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil3.ImageLoader
import coil3.map.Mapper
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.ui.chat.v2.ChatMessageTextViewTestActivity
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.ChatAssetLoader
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.ChatAssetRepository
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.ChatImageHandle
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.CoilChatAssetLoader
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.NativeEmoteAtlas
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetKey
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetSpec
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessageId
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatPiece
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatRowUiModel
import com.github.andreyasadchy.xtra.util.ChatRenderDiagnostics
import java.lang.ref.WeakReference
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okio.Buffer

/** Construct off main once per benchmark. Each run gets a fresh cache and the same arrival schedule. */
internal class AnimatedChatWorkload(
    private val atlas: Boolean = false,
    private val capture: ChatCapture? = null,
    private val stress: Boolean = false,
    private val live: Boolean = false,
    private val textOnly: Boolean = false,
    private val stationary: Boolean = false,
) {
    private val emotes = (0 until 12).associate { "https://example.invalid/$it.webp" to animatedFace(it) }
    private val handler = Handler(Looper.getMainLooper())
    private var running: Run? = null

    private var allowReuse = true
    fun start(activity: ChatMessageTextViewTestActivity, reuse: Boolean = true, animate: Boolean = true, share: Boolean? = false) {
        check(running == null)
        allowReuse = reuse
        ChatRenderDiagnostics.snapshotAndReset()
        running = Run(activity, animate, share)
    }

    // Called by the instrumentation thread between the two ActivityScenario callbacks.
    // Defer validation failures until stop() has detached the list and released assets.
    fun joinLiveReader(): Result<String>? = running?.incoming?.let {
        runCatching { runBlocking { it.reader.finish() } }
    }

    fun setReplayAnimationsPaused(paused: Boolean) = checkNotNull(running).setPaused(paused)

    fun stop(readerStatus: Result<String>? = null): String =
        checkNotNull(running).also { running = null }.finish(readerStatus)

    private inner class Run(
        private val activity: ChatMessageTextViewTestActivity,
        private val animate: Boolean,
        share: Boolean?,
    ) : Runnable {
        private val mainStartNs = Debug.threadCpuTimeNanos()
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        // Replace only the network input. CoilChatAssetLoader still selects the decoder and
        // creates each row's drawable using the app's current settings.
        private val loader = ImageLoader.Builder(activity.applicationContext)
            .diskCache(null)
            .components {
                add(Mapper<String, ByteArray> { url, _ -> capture?.images?.get(url) ?: emotes.getValue(url) })
                if (atlas) add(NativeEmoteAtlas.factory)
            }
            .build()
        private val coil = CoilChatAssetLoader(activity, loader)
        private val drawableTypes = sortedSetOf<String>()
        private var drawableRequests = 0
        private var repeatedInstances = 0
        private var loadFailure: Exception? = null
        private val assets = ChatAssetRepository(scope, ChatAssetLoader { key ->
            val handle = try {
                coil.load(key) ?: return@ChatAssetLoader null
            } catch (error: Exception) {
                if (error !is kotlinx.coroutines.CancellationException) loadFailure = error
                throw error
            }
            object : ChatImageHandle by handle {
                private var previous: WeakReference<Drawable>? = null

                override fun newDrawable() = handle.newDrawable()?.also {
                    drawableRequests++
                    if (previous?.get() === it) repeatedInstances++ else previous = WeakReference(it)
                    drawableTypes.add(it.javaClass.simpleName)
                }
            }
        })
        private val specs = emotes.keys.map {
            ChatAssetSpec(ChatAssetKey(it), SIZE, SIZE, (28 * activity.resources.displayMetrics.density).toInt())
        }
        private val timeline = ChatTimelineAdapter(assets, 14f, animateGifs = animate, messageTextColor = Color.WHITE)
        // null keeps the production timeline policy. Explicit controls preserve the older A/B tests.
        private val frames = when (share) {
            null -> timeline.spriteFrames
            true -> SharedSpriteFrames()
            false -> null
        }
        private var recycled = 0
        private var parentDraws = 0
        private var firstRowsNs = 0L
        private val list = object : RecyclerView(activity) {
            override fun onChildAttachedToWindow(child: android.view.View) {
                super.onChildAttachedToWindow(child)
                (child as ChatMessageTextView).allowSpriteReuse = allowReuse
                child.sharedSpriteFrames = frames
            }

            override fun dispatchDraw(canvas: Canvas) {
                parentDraws++
                super.dispatchDraw(canvas)
                if (firstRowsNs == 0L && childCount > 0) firstRowsNs = System.nanoTime()
            }
        }.apply {
            setBackgroundColor(Color.rgb(20, 20, 24))
            itemAnimator = null
            setHasFixedSize(true)
            layoutManager = LinearLayoutManager(activity).apply { stackFromEnd = true }
            adapter = timeline
            addRecyclerListener { recycled++ }
        }
        fun setPaused(paused: Boolean) = timeline.setReplayAnimationsPaused(list, paused)

        private val bursts = intArrayOf(1, 2, 1, 8)
        private var batch = 0
        private var appended = 0
        private var maxLag = 0L
        val incoming = if (live) capture?.listen(activity.application as XtraApp, scope) else null
        // Keep batches away from the boundary of each eight-second sample.
        private var due = SystemClock.uptimeMillis() + 125L

        init {
            val display = activity.resources.displayMetrics
            activity.root.addView(list, FrameLayout.LayoutParams(-1, -1).apply {
                if (display.widthPixels < display.heightPixels) topMargin = display.widthPixels * 9 / 16
                else leftMargin = display.widthPixels * 2 / 3
            })
            timeline.replaceAll(List(HISTORY) { row(it, capture?.history?.let { lines -> lines[it % lines.size] }) })
            if (!stationary) handler.postAtTime(this, due)
        }

        override fun run() {
            maxLag = maxOf(maxLag, SystemClock.uptimeMillis() - due)
            val lines = incoming?.drain() ?: capture?.batches?.let { it[batch % it.size] }
            val count = lines?.size ?: bursts[batch % bursts.size]
            batch++
            if (count > 0) {
                val rows = List(count) { row(HISTORY + appended + it, lines?.get(it)) }
                check(timeline.appendDelta(rows, evictedHeadCount = count, expectedSize = HISTORY))
                list.scrollToPosition(HISTORY - 1)
                appended += count
            }
            due += if (lines == null) 250L else ChatCapture.INTERVAL_MS
            handler.postAtTime(this, due)
        }

        private fun row(index: Int, line: String?) = ChatRowUiModel(
            id = ChatMessageId("line-$index"), channelId = "test", timestampText = null,
            pieces = buildList {
                add(ChatPiece.Username("viewer${index % 37}", Color.CYAN))
                if (textOnly) {
                    add(ChatPiece.Text(" That was so close! Nice play."))
                    return@buildList
                }
                if (line != null) {
                    val text = StringBuilder()
                    for (token in line.split(' ')) {
                        text.append(' ')
                        val emote = capture?.catalog?.get(token)
                        val url = emote?.url2x ?: emote?.url1x
                        if (emote == null || url == null) {
                            text.append(token)
                            continue
                        }
                        add(ChatPiece.Text(text.toString()))
                        text.clear()
                        val spec = ChatAssetSpec(ChatAssetKey(url), emote.width ?: SIZE, emote.height ?: SIZE, specs.first().targetHeight)
                        add(ChatPiece.Emote(spec, token))
                    }
                    if (text.isNotEmpty()) add(ChatPiece.Text(text.toString()))
                    if (!stress) return@buildList
                }
                add(ChatPiece.Text(if (line == null && index % 4 == 0) " That was so close! " else " "))
                repeat(2 + index % 5) { slot ->
                    // Mix spam, alternating pairs and distinct emotes.
                    val id = (index + slot % (1 + index % 4)) % specs.size
                    add(ChatPiece.Emote(specs[id], "Dance$id"))
                    add(ChatPiece.Text(" "))
                }
            },
            background = Color.TRANSPARENT, accessibilityText = "Animation test row",
            reply = null, source = null, isAction = false,
        )

        fun finish(readerStatus: Result<String>?): String {
            val mainCpuMs = (Debug.threadCpuTimeNanos() - mainStartNs) / 1_000_000
            handler.removeCallbacks(this)
            val stats = ChatRenderDiagnostics.snapshotAndReset()
            val recycledDuringRun = recycled
            activity.root.removeView(list)
            list.adapter = null
            scope.cancel()
            loader.shutdown()
            loadFailure?.let { throw it }
            val transport = if (incoming == null) "" else "${checkNotNull(readerStatus).getOrThrow()} queued=${incoming.queued} "
            val report = "chatTypes=${drawableTypes.joinToString(",")} appended=$appended recycled=$recycledDuringRun " +
                transport + (frames?.let {
                    val status = if (it.hits == 0) "noHits" else "reused"
                    "sharedRecords=${it.recordings} sharedHits=${it.hits} sharedStatus=$status "
                } ?: "") +
                "mainCpuMs=$mainCpuMs parentDraws=$parentDraws firstRowsNs=$firstRowsNs liveChat=${incoming != null} overflow=${incoming?.overflow ?: 0} " +
                "drawableRequests=$drawableRequests repeatedInstances=$repeatedInstances " +
                "maxBatchLagMs=$maxLag binds=${stats.binds} draws=${stats.draws} " +
                "starts=${stats.animationStarts} stops=${stats.animationStops} active=${stats.activeAnimations} " +
                "invalidations=${stats.animationInvalidations} stale=${stats.staleCallbacksDiscarded}"
            check((stationary || appended > 0) && stats.draws > 0) { report }
            check(incoming == null || incoming.overflow == 0) { report }
            if (!animate) check(stats.animationStarts == 0L) { report }
            // A short real burst can fit entirely in the RecyclerView cache.
            if (capture == null && !stationary) check(recycledDuringRun > 0) { report }
            if (!textOnly && (capture == null || stress)) {
                if (animate) check(stats.animationStarts > 0) { report }
                if (atlas && capture == null) check(drawableTypes == setOf("AtlasSprite")) { report }
                if (atlas && capture != null) check("AtlasSprite" in drawableTypes) { report }
            }
            return report
        }
    }

    companion object {
        private const val HISTORY = 64
        private const val SIZE = 56

        // Wrap Android's lossless WebP frames in a looping, transparent animation. Each face
        // moves at a different cadence (40 to 95 ms) and replaces the complete previous frame.
        fun animatedFace(index: Int): ByteArray {
            val bitmap = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            val color = Color.HSVToColor(floatArrayOf(index * 30f, .75f, 1f))
            val body = Buffer().writeUtf8("WEBP")
            body.writeUtf8("VP8X").writeIntLe(10).writeIntLe(0x12)
            repeat(2) { body.writeShortLe(SIZE - 1).writeByte(0) }
            body.writeUtf8("ANIM").writeIntLe(6).writeIntLe(0).writeShortLe(0)
            repeat(12) { frame ->
                val y = 28f + 6f * sin(frame * PI / 6).toFloat()
                bitmap.eraseColor(Color.TRANSPARENT)
                paint.color = color
                canvas.drawCircle(28f, y, 20f, paint)
                paint.color = Color.BLACK
                canvas.drawCircle(21f, y - 5, 3f, paint)
                canvas.drawCircle(35f, y - 5, 3f, paint)
                canvas.drawArc(17f, y - 5, 39f, y + 11, 0f, 180f, false, paint)
                val data = Buffer()
                check(bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSLESS, 100, data.outputStream()))
                // Android may write VP8X and an ICC profile before the pixels. Only a
                // padded lossless image chunk belongs inside an animation frame.
                data.skip(12)
                while (data.peek().readUtf8(4) != "VP8L") {
                    data.skip(4)
                    val size = data.readIntLe()
                    data.skip(size.toLong() + (size and 1))
                }
                val length = data.peek().apply { skip(4) }.readIntLe()
                val chunkSize = 8 + length + (length and 1)
                body.writeUtf8("ANMF").writeIntLe(16 + chunkSize)
                body.writeIntLe(0).writeShortLe(0)
                repeat(2) { body.writeShortLe(SIZE - 1).writeByte(0) }
                body.writeShortLe(40 + index * 5).writeByte(0).writeByte(2)
                body.write(data, chunkSize.toLong())
            }
            bitmap.recycle()
            return Buffer().apply {
                writeUtf8("RIFF").writeIntLe(body.size.toInt())
                writeAll(body)
            }.readByteArray()
        }
    }
}
