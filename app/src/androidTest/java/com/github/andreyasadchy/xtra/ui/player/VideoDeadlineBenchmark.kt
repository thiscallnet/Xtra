package com.github.andreyasadchy.xtra.ui.player

import android.content.Context
import android.net.Uri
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
 */
class VideoDeadlineBenchmark {
    private enum class QueueMode { DEFAULT, SYNC, ASYNC }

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
        assumeTrue(InstrumentationRegistry.getArguments().getString("videoBenchmark") == "true")
        val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        check(File(dir, "video-benchmark.ts").isFile)
        val manifest = File.createTempFile("bench", ".m3u8", dir)
        try {
            manifest.writeText(
                "#EXTM3U\n#EXT-X-TARGETDURATION:8\n#EXT-X-PLAYLIST-TYPE:VOD\n" +
                    "#EXTINF:8,\nvideo-benchmark.ts\n#EXT-X-ENDLIST\n",
            )
            ActivityScenario.launch(ChatMessageTextViewTestActivity::class.java).use { scenario ->
                lateinit var surface: SurfaceView
                scenario.onActivity {
                    surface = SurfaceView(it)
                    it.root.addView(surface, it.resources.displayMetrics.widthPixels, it.resources.displayMetrics.widthPixels * 9 / 16)
                }
                val compareQueues = InstrumentationRegistry.getArguments().getString("codecQueueBenchmark") == "true"
                val warmups = if (compareQueues) 3 else 2
                val order = if (compareQueues) {
                    // Warm once per mode, then rotate so each mode runs first, second and third.
                    val modes = QueueMode.entries
                    (modes + modes + modes.drop(1) + modes.take(1) + modes.drop(2) + modes.take(2))
                        .map { it to false }
                } else {
                    listOf(false, true, false, true, true, false, true, false, false, true)
                        .map { QueueMode.DEFAULT to it }
                }
                for ((index, setting) in order.withIndex()) {
                    val (queueMode, deadlines) = setting
                    val metrics = if (compareQueues) QueueMetrics() else null
                    val done = CountDownLatch(1)
                    var failure: PlaybackException? = null
                    val calls = AtomicInteger()
                    lateinit var player: ExoPlayer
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
                        when (queueMode) {
                            QueueMode.DEFAULT -> Unit
                            QueueMode.SYNC -> factory.forceDisableMediaCodecAsynchronousQueueing()
                            QueueMode.ASYNC -> factory.forceEnableMediaCodecAsynchronousQueueing()
                        }
                        val source = HlsMediaSource.Factory(DefaultDataSource.Factory(activity))
                            .setExtractorFactory(NativeHlsExtractorFactory())
                            .createMediaSource(MediaItem.fromUri(Uri.fromFile(manifest)))
                        player = ExoPlayer.Builder(activity, factory).build()
                        if (metrics != null) player.addAnalyticsListener(metrics)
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
                        player.prepare()
                        player.play()
                    }
                    val ended = done.await(30, TimeUnit.SECONDS)
                    val elapsed = SystemClock.elapsedRealtime() - start
                    val used = Process.getElapsedCpuTime() - cpu
                    scenario.onActivity {
                        try {
                            failure?.let { throw it }
                            check(ended)
                            val counters = checkNotNull(player.videoDecoderCounters)
                            counters.ensureUpdated()
                            check(counters.renderedOutputBufferCount > 0)
                            val details = if (metrics == null) "" else {
                                " queue=$queueMode video=${metrics.video} audio=${metrics.audio}" +
                                    " underruns=${metrics.underruns} inputDrops=${counters.droppedInputBufferCount}" +
                                    " maxConsecutive=${counters.maxConsecutiveDroppedBufferCount}"
                            }
                            Log.i(
                                "VideoBench",
                                "run=${index - warmups} deadlines=$deadlines calls=$calls cpuMs=$used wallMs=$elapsed " +
                                    "rendered=${counters.renderedOutputBufferCount} drops=${counters.droppedBufferCount} " +
                                    "width=${player.videoSize.width} height=${player.videoSize.height}$details",
                            )
                        } finally {
                            player.release()
                        }
                    }
                }
            }
        } finally {
            manifest.delete()
        }
    }
}
