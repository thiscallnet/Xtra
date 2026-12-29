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
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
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
 * handoffBenchmark compares video wakeups and release lead with animated chat and unchanged audio.
 * Add handoffLive true with videoChannel for one network smoke test per case, not a paired replay.
 * adaptiveHandoff true selects incremental wakeup, backpressure and frame feedback experiments.
 * deadlineHandoff true compares default, Media3 and bounded deadlines on frozen replay with animated chat.
 */
class VideoDeadlineBenchmark {
    private enum class QueueMode { DEFAULT, SYNC, ASYNC }

    private data class Run(
        val queue: QueueMode = QueueMode.DEFAULT,
        val deadlines: Boolean = false,
        val chat: Boolean = false,
        val thresholdUs: Long? = null,
        val handoff: SurfaceHandoffProbe.Mode? = null,
        val policy: VideoDeadlinePolicy = if (deadlines) VideoDeadlinePolicy.MEDIA3 else VideoDeadlinePolicy.DEFAULT,
    )

    private fun deadlineRuns(): List<Run> {
        val cases = VideoDeadlinePolicy.entries.map { policy ->
            Run(chat = true, deadlines = policy != VideoDeadlinePolicy.DEFAULT,
                handoff = SurfaceHandoffProbe.Mode.CONTROL, policy = policy)
        }
        // Warm each mode, then balance both position and order within blocks.
        return cases + listOf(0, 1, 2, 1, 2, 0, 2, 0, 1, 0, 2, 1, 2, 1, 0, 1, 0, 2).map { cases[it] }
    }

    private fun handoffRuns(adaptive: Boolean): List<Run> {
        val cases = if (adaptive) listOf(
            Run(chat = true, handoff = SurfaceHandoffProbe.Mode.CONTROL),
            Run(chat = true, handoff = SurfaceHandoffProbe.Mode.ADAPTIVE),
            Run(chat = true, handoff = SurfaceHandoffProbe.Mode.PRESSURE),
            Run(chat = true, handoff = SurfaceHandoffProbe.Mode.FEEDBACK),
        ) else listOf(
            Run(chat = true, handoff = SurfaceHandoffProbe.Mode.CONTROL),
            Run(chat = true, handoff = SurfaceHandoffProbe.Mode.COALESCE),
            Run(chat = true, handoff = SurfaceHandoffProbe.Mode.POLL),
            Run(chat = true, handoff = SurfaceHandoffProbe.Mode.POLL, thresholdUs = 33_333L),
        )
        // Warm each case, then balance order and preceding case across four blocks.
        return cases + listOf(0, 1, 3, 2, 1, 2, 0, 3, 2, 3, 1, 0, 3, 0, 2, 1).map { cases[it] }
    }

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
        val adaptive = args.getString("adaptiveHandoff") == "true"
        val deadlineComparison = args.getString("deadlineHandoff") == "true"
        val handoff = deadlineComparison || adaptive || args.getString("handoffBenchmark") == "true"
        require(!deadlineComparison || (!adaptive && args.getString("handoffLive") != "true"))
        val live = args.getString("handoffLive") == "true"
        require(!live || (handoff && !args.getString("videoChannel").isNullOrBlank()))
        val pacing = handoff || args.getString("pacingBenchmark") == "true"
        val compareQueues = args.getString("codecQueueBenchmark") == "true"
        require(!handoff || !compareQueues)
        assumeTrue(!pacing || Build.VERSION.SDK_INT >= 31)
        val workload = if (pacing) AnimatedChatWorkload(args.getString("chatAtlas") == "true") else null
        val replay = args.getString("videoChannel")?.let {
            LiveVideoReplay(it, (args.getString("videoHeight") ?: "1080").toInt(), live)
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
                val handoffModes = if (deadlineComparison) 3 else 4
                val warmups = if (live) 0 else if (handoff) handoffModes else if (compareQueues) 3 else 2
                val settings = when {
                    live -> handoffRuns(adaptive).take(4)
                    deadlineComparison -> deadlineRuns()
                    handoff -> handoffRuns(adaptive)
                    else -> runs(compareQueues, pacing)
                }
                for ((index, setting) in settings.withIndex()) {
                    val (queueMode, deadlines, withChat, threshold) = setting
                    val probe = setting.handoff?.let(::SurfaceHandoffProbe)
                    val metrics = QueueMetrics()
                    val chat = workload?.takeIf { withChat }
                    val done = CountDownLatch(1)
                    val firstFrame = CountDownLatch(1)
                    var firstFrameNs = 0L
                    var rebuffers = 0
                    var failure: PlaybackException? = null
                    val calls = AtomicInteger()
                    var requests = 0
                    var longerThanPoll = 0
                    var maxRequestUs = 0L
                    lateinit var player: ExoPlayer
                    val startNs = System.nanoTime()
                    val start = SystemClock.elapsedRealtime()
                    val cpu = Process.getElapsedCpuTime()
                    scenario.onActivity { activity ->
                        val factory = object : PlaybackRenderersFactory(activity) {
                            override fun getCodecAdapterFactory(): MediaCodecAdapter.Factory {
                                val factory = super.getCodecAdapterFactory()
                                return probe?.wrap(factory) ?: factory
                            }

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
                                        override fun getDurationToProgressUs(positionUs: Long, elapsedRealtimeUs: Long): Long {
                                            val duration = super.getDurationToProgressUs(positionUs, elapsedRealtimeUs)
                                            if (deadlineComparison && state == Renderer.STATE_STARTED) {
                                                requests++
                                                if (duration > 10_000L) longerThanPoll++
                                                maxRequestUs = maxOf(maxRequestUs, duration)
                                            }
                                            return duration
                                        }

                                        override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
                                            calls.incrementAndGet()
                                            probe?.beforeRender()
                                            super.render(positionUs, elapsedRealtimeUs)
                                        }
                                    }
                                }
                            }
                        }
                        factory.enableNativePlayback()
                        factory.videoDeadlines = setting.policy
                        if (pacing) {
                            factory.traceVideoPacing = !handoff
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
                            override fun onRenderedFirstFrame() {
                                if (firstFrameNs == 0L) {
                                    firstFrameNs = System.nanoTime()
                                    firstFrame.countDown()
                                }
                            }

                            override fun onPlayerError(error: PlaybackException) {
                                failure = error
                                firstFrame.countDown()
                                done.countDown()
                            }
                            override fun onPlaybackStateChanged(playbackState: Int) {
                                if (firstFrameNs != 0L && playbackState == Player.STATE_BUFFERING) rebuffers++
                                if (playbackState == Player.STATE_ENDED) done.countDown()
                            }
                        })
                        player.setMediaSource(source)
                        chat?.start(activity)
                        player.prepare()
                        player.play()
                    }
                    val completed = if (live) {
                        firstFrame.await(20, TimeUnit.SECONDS) && !done.await(15, TimeUnit.SECONDS)
                    } else done.await(30, TimeUnit.SECONDS)
                    val endNs = System.nanoTime()
                    val elapsed = SystemClock.elapsedRealtime() - start
                    val used = Process.getElapsedCpuTime() - cpu
                    scenario.onActivity {
                        val result = try {
                            val chatReport = chat?.stop().orEmpty()
                            failure?.let { throw it }
                            check(completed)
                            val counters = checkNotNull(player.videoDecoderCounters)
                            counters.ensureUpdated()
                            check(counters.renderedOutputBufferCount > 0)
                            val details = " queue=$queueMode video=${metrics.video} audio=${metrics.audio}" +
                                    " underruns=${metrics.underruns} inputDrops=${counters.droppedInputBufferCount}" +
                                    " maxConsecutive=${counters.maxConsecutiveDroppedBufferCount}" +
                                    " earlyUs=${threshold ?: "default"} chat=${chat != null} $chatReport" +
                                    " live=$live firstFrameNs=$firstFrameNs rebuffers=$rebuffers"
                            "run=${index - warmups} deadlines=$deadlines calls=$calls cpuMs=$used wallMs=$elapsed " +
                                "rendered=${counters.renderedOutputBufferCount} drops=${counters.droppedBufferCount} " +
                                "width=${player.videoSize.width} height=${player.videoSize.height} " +
                                "startNs=$startNs endNs=$endNs$details"
                        } finally {
                            player.release()
                        }
                        // Live playback can still be releasing output until the playback thread stops.
                        val scheduling = if (deadlineComparison) {
                            " policy=${setting.policy} requests=$requests over10ms=$longerThanPoll maxRequestUs=$maxRequestUs"
                        } else ""
                        Log.i("VideoBench", result + probe?.report().orEmpty() + scheduling)
                    }
                }
            }
        } finally {
            manifest?.delete()
        }
    }
}
