package com.github.andreyasadchy.xtra.ui.player

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.SurfaceView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.player.hls.NativeHlsExtractorFactory
import com.github.andreyasadchy.xtra.ui.chat.v2.ChatMessageTextViewTestActivity
import com.github.andreyasadchy.xtra.ui.chat.v2.ui.AnimatedChatWorkload
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Opt in with -e videoBenchmark true and an eight-second AVC/AAC TS in cache/video-benchmark.ts.
 * Add -e codecQueueBenchmark true to compare queueing with deadlines off. Media3 applies the
 * queueing mode to both audio and video. Its default can already be asynchronous.
 * Alternatively specify videoChannel and videoHeight to capture Twitch segments in memory.
 * pacingBenchmark compares video alone and animated chat at three scheduling thresholds.
 * Combine pacingBenchmark and codecQueueBenchmark to hold chat on and vary queueing instead.
 */
class VideoDeadlineBenchmark {
    private enum class QueueMode { DEFAULT, SYNC, ASYNC }

    private data class Run(
        val queue: QueueMode = QueueMode.DEFAULT,
        val deadlines: Boolean = false,
        val chat: Boolean = false,
        val thresholdUs: Long? = null,
    )

    private fun runs(compareQueues: Boolean, pacing: Boolean): List<Run> {
        if (compareQueues) {
            // Warm once per mode, then rotate so each mode runs first, second and third.
            val modes = QueueMode.entries
            return (modes + modes + modes.drop(1) + modes.take(1) + modes.drop(2) + modes.take(2))
                .map { Run(queue = it, chat = pacing) }
        }
        if (pacing) {
            val cases = listOf(Run(), Run(chat = true), Run(chat = true, thresholdUs = 33_333L),
                Run(chat = true, thresholdUs = 66_667L))
            return cases.take(2) + cases + cases.reversed() + cases.drop(2) + cases.take(2)
        }
        return listOf(false, true, false, true, true, false, true, false, false, true)
            .map { Run(deadlines = it) }
    }

    private class QueueMetrics : AnalyticsListener {
        var video = "none"
        var audio = "none"
        var underruns = 0

        override fun onVideoDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long,
        ) {
            video = decoderName
        }

        override fun onAudioDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long,
        ) {
            audio = decoderName
        }

        override fun onAudioUnderrun(
            eventTime: AnalyticsListener.EventTime,
            bufferSize: Int,
            bufferSizeMs: Long,
            elapsedSinceLastFeedMs: Long,
        ) {
            underruns++
        }
    }

    @Test
    fun replayIdenticalTransport() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("videoBenchmark") == "true")
        val pacing = args.getString("pacingBenchmark") == "true"
        val compareQueues = args.getString("codecQueueBenchmark") == "true"
        assumeTrue(!pacing || Build.VERSION.SDK_INT >= 31)
        val workload = if (pacing) AnimatedChatWorkload(args.getString("chatAtlas") == "true") else null
        val replay = args.getString("videoChannel")?.let {
            LiveVideoReplay(it, (args.getString("videoHeight") ?: "1080").toInt())
        }
        val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        if (replay == null) check(File(dir, "video-benchmark.ts").isFile)
        val manifest = if (replay == null) File.createTempFile("bench", ".m3u8", dir) else null
        try {
            manifest?.writeText(
                "#EXTM3U\n#EXT-X-TARGETDURATION:8\n#EXT-X-PLAYLIST-TYPE:VOD\n" +
                    "#EXTINF:8,\nvideo-benchmark.ts\n#EXT-X-ENDLIST\n",
            )
            ActivityScenario.launch(ChatMessageTextViewTestActivity::class.java).use { scenario ->
                lateinit var surface: SurfaceView
                scenario.onActivity {
                    surface = SurfaceView(it)
                    val display = it.resources.displayMetrics
                    val width = if (pacing && display.widthPixels >= display.heightPixels) {
                        display.widthPixels * 2 / 3
                    } else display.widthPixels
                    it.root.addView(surface, width, width * 9 / 16)
                }
                val warmups = if (compareQueues) 3 else 2
                for ((index, setting) in runs(compareQueues, pacing).withIndex()) {
                    val (queueMode, deadlines, withChat, threshold) = setting
                    val metrics = QueueMetrics()
                    val chat = workload?.takeIf { withChat }
                    val done = CountDownLatch(1)
                    var failure: PlaybackException? = null
                    val calls = AtomicInteger()
                    lateinit var player: ExoPlayer
                    val startNs = System.nanoTime()
                    val start = SystemClock.elapsedRealtime()
                    val cpu = Process.getElapsedCpuTime()
                    scenario.onActivity { activity ->
                        val factory = object : PlaybackRenderersFactory(activity) {
                            override fun buildVideoRenderers(
                                context: Context,
                                extensionRendererMode: Int,
                                mediaCodecSelector: MediaCodecSelector,
                                enableDecoderFallback: Boolean,
                                eventHandler: Handler,
                                eventListener: VideoRendererEventListener,
                                allowedVideoJoiningTimeMs: Long,
                                out: ArrayList<Renderer>,
                            ) {
                                val first = out.size
                                super.buildVideoRenderers(
                                    context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback,
                                    eventHandler, eventListener, allowedVideoJoiningTimeMs, out,
                                )
                                for (i in first until out.size) {
                                    out[i] = object : ForwardingRenderer(out[i]) {
                                        override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
                                            calls.incrementAndGet()
                                            super.render(positionUs, elapsedRealtimeUs)
                                        }
                                    }
                                }
                            }
                        }
                        factory.enableNativePlayback()
                        factory.useVideoDeadlines = deadlines
                        if (pacing) {
                            factory.traceVideoPacing = true
                            if (threshold != null) factory.videoEarlySchedulingThresholdUs = threshold
                        }
                        when (queueMode) {
                            QueueMode.DEFAULT -> Unit
                            QueueMode.SYNC -> factory.forceDisableMediaCodecAsynchronousQueueing()
                            QueueMode.ASYNC -> factory.forceEnableMediaCodecAsynchronousQueueing()
                        }
                        val source = HlsMediaSource.Factory(replay?.factory ?: DefaultDataSource.Factory(activity))
                            .setExtractorFactory(NativeHlsExtractorFactory())
                            .createMediaSource(MediaItem.fromUri(replay?.uri ?: Uri.fromFile(checkNotNull(manifest))))
                        player = ExoPlayer.Builder(activity, factory).build()
                        player.addAnalyticsListener(metrics)
                        player.setVideoSurfaceView(surface)
                        player.addListener(object : Player.Listener {
                            override fun onPlayerError(error: PlaybackException) {
                                failure = error
                                done.countDown()
                            }
                            override fun onPlaybackStateChanged(playbackState: Int) {
                                if (playbackState == Player.STATE_ENDED) done.countDown()
                            }
                        })
                        player.setMediaSource(source)
                        chat?.start(activity)
                        player.prepare()
                        player.play()
                    }
                    val ended = done.await(30, TimeUnit.SECONDS)
                    val endNs = System.nanoTime()
                    val elapsed = SystemClock.elapsedRealtime() - start
                    val used = Process.getElapsedCpuTime() - cpu
                    scenario.onActivity {
                        try {
                            val chatReport = chat?.stop().orEmpty()
                            failure?.let { throw it }
                            check(ended)
                            val counters = checkNotNull(player.videoDecoderCounters)
                            counters.ensureUpdated()
                            check(counters.renderedOutputBufferCount > 0)
                            val details = " queue=$queueMode video=${metrics.video} audio=${metrics.audio}" +
                                    " underruns=${metrics.underruns} inputDrops=${counters.droppedInputBufferCount}" +
                                    " maxConsecutive=${counters.maxConsecutiveDroppedBufferCount}" +
                                    " earlyUs=${threshold ?: "default"} chat=${chat != null} $chatReport"
                            Log.i(
                                "VideoBench",
                                "run=${index - warmups} deadlines=$deadlines calls=$calls cpuMs=$used wallMs=$elapsed " +
                                    "rendered=${counters.renderedOutputBufferCount} drops=${counters.droppedBufferCount} " +
                                    "width=${player.videoSize.width} height=${player.videoSize.height} " +
                                    "startNs=$startNs endNs=$endNs$details",
                            )
                        } finally {
                            player.release()
                        }
                    }
                }
            }
        } finally {
            manifest?.delete()
        }
    }
}
