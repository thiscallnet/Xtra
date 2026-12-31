package com.github.andreyasadchy.xtra.ui.player

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.SurfaceView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.mediacodec.DefaultMediaCodecAdapterFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.player.hls.NativeHlsExtractorFactory
import com.github.andreyasadchy.xtra.repository.preload.StreamPreviewMode
import com.github.andreyasadchy.xtra.repository.preload.StreamPreviewPolicy
import com.github.andreyasadchy.xtra.ui.chat.v2.ChatMessageTextViewTestActivity
import com.github.andreyasadchy.xtra.ui.chat.v2.ui.AnimatedChatWorkload
import com.github.andreyasadchy.xtra.ui.chat.v2.ui.ChatCapture
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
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
 * rendererBenchmark compares stock scheduling with periodic work, a 2 ms cooperative
 * audio render limit, and both. For live playback set handoffLive and rendererCase
 * (CONTROL, PERIODIC, AUDIO, BOTH). schedulerStats optionally samples Linux run-queue wait.
 * pacingBenchmark compares video alone and animated chat at three scheduling thresholds.
 * Combine pacingBenchmark and codecQueueBenchmark to hold chat on and vary queueing instead.
 * wakeupBenchmark true compares stock scheduling with a 5 ms audio-only input retry guard.
 * With handoffLive true it traces one live control run without suppressing any input polls.
 * Add requireHardware true to reject the Android emulator and software video decoders.
 * contentionBenchmark true isolates chat drawing, animation and synchronous video input/output.
 * handoffBenchmark compares video wakeups and release lead with animated chat and unchanged audio.
 * Add handoffLive true with videoChannel for one network smoke test per case, not a paired replay.
 * adaptiveHandoff true selects incremental wakeup, backpressure and frame feedback experiments.
 * codecPriorityBenchmark compares default and display priority for async video callback/queue threads.
 * captureChat replays public chat text and a bounded subset of channel 7TV emotes from videoChannel.
 * With handoffLive the sample seeds history and assets, then new messages arrive over live IRC.
 * extraEmotes adds synthetic animations to that replay. Feed previews are off during the benchmark.
 * pipelineBenchmark compares direct PES delivery and shared sprite nodes separately and together.
 * handoffLive selects a single combined smoke test. Use pipelineControl for the live baseline.
 * scheduleBenchmark runs a balanced four-way replay with constant TS and sprite settings.
 * With handoffLive, specify scheduleCase as CONTROL, LEAD, INPUT or PREPARE.
 * audioClockBenchmark compares stock PCM sizing with 160, 100 and 60 ms targets.
 * With handoffLive, specify pcmTargetMs (0 for stock). Android may clamp the result.
 * startupBenchmark keeps the full buffer and compares AudioTrack start thresholds on API 31+.
 * With handoffLive, set thresholdMs to 0 (stock), 160, 100 or 60. earlyPlaylist starts the
 * selected playlist before ActivityScenario launch. resolveNs excludes chat fixture acquisition.
 * playlistWaitMs selects 750 (stock) or 1500 for earlyPlaylist. restoreThreshold returns to
 * stock on clock progress or underrun. Replay compares stock, fixed 160 and restored 160/100.
 */
class VideoDeadlineBenchmark {
    private enum class QueueMode { DEFAULT, SYNC, ASYNC }
    private enum class Contention { VIDEO_ONLY, STATIC_EMOTES, ANIMATED, SYNC_VIDEO }

    private data class Run(
        val queue: QueueMode = QueueMode.DEFAULT,
        val deadlines: Boolean = false,
        val chat: Boolean = false,
        val thresholdUs: Long? = null,
        val gate: Boolean = false,
        val contention: Contention? = null,
        val handoff: SurfaceHandoffProbe.Mode? = null,
        val codecPriority: Int? = null,
        val renderCase: RenderCase? = null,
        val directPes: Boolean = false,
        val share: Boolean = false,
        val schedule: FrameSchedule? = null,
        val pcmMs: Int? = null,
        val thresholdMs: Int? = null,
        val restore: Boolean = false,
    )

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
        return balanced(cases)
    }

    // Warm each case, then balance order and preceding case across four blocks.
    private fun balanced(cases: List<Run>): List<Run> {
        require(cases.size == 4)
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
        var clock: StartupAudioClock? = null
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
            clock?.underrun()
        }
    }

    @Test
    fun replayIdenticalTransport() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("videoBenchmark") == "true")
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as XtraApp
        val prefs = app.prefs()
        val original = prefs.getString(C.STREAM_PREVIEW_MODE, null)
        try {
            prefs.edit().putString(C.STREAM_PREVIEW_MODE, StreamPreviewMode.OFF.preferenceValue).apply()
            check(StreamPreviewPolicy.mode(app) == StreamPreviewMode.OFF)
            Log.i("VideoBench", "streamPreviews=off")
            benchmark(app, args)
        } finally {
            val editor = prefs.edit()
            if (original == null) editor.remove(C.STREAM_PREVIEW_MODE) else editor.putString(C.STREAM_PREVIEW_MODE, original)
            check(editor.commit()) { "Could not restore the stream preview preference" }
            check(prefs.getString(C.STREAM_PREVIEW_MODE, null) == original)
            Log.i("VideoBench", "streamPreviews=restored")
        }
    }

    private fun benchmark(app: XtraApp, args: android.os.Bundle) {
        val priority = args.getString("codecPriorityBenchmark") == "true"
        val adaptive = args.getString("adaptiveHandoff") == "true"
        val handoff = adaptive || args.getString("handoffBenchmark") == "true"
        val live = args.getString("handoffLive") == "true"
        val renderer = args.getString("rendererBenchmark") == "true"
        val renderCase = args.getString("rendererCase")?.let(RenderCase::valueOf)
        val schedulerStats = args.getString("schedulerStats") == "true"
        require((renderCase != null) == (renderer && live))
        require(!schedulerStats || renderer)
        val wakeups = args.getString("wakeupBenchmark") == "true"
        val contention = args.getString("contentionBenchmark") == "true"
        require(!contention || !(wakeups || handoff || live))
        val schedulingTest = args.getString("scheduleBenchmark") == "true"
        val audioClock = args.getString("audioClockBenchmark") == "true"
        val startup = args.getString("startupBenchmark") == "true"
        val modes = listOf(schedulingTest, audioClock, startup, args.getString("pipelineBenchmark") == "true")
        require(modes.count { it } <= 1)
        require(!renderer || modes.none { it } && args.getString("pipelineControl") != "true")
        val pipeline = renderer || modes.any { it }
        val targets = listOf(0, 160, 100, 60)
        val thresholdMs = args.getString("thresholdMs")?.toInt()
        require((thresholdMs != null) == (startup && live))
        require(thresholdMs == null || thresholdMs in targets)
        val early = args.getString("earlyPlaylist") == "true"
        require(!early || startup && live)
        val waitMs = args.getString("playlistWaitMs")?.toLong()
        require(waitMs == null || early && waitMs in listOf(750L, 1500L))
        val restore = args.getString("restoreThreshold") == "true"
        require(!restore || startup && thresholdMs != 0)
        val livePcm = args.getString("pcmTargetMs")?.toInt()
        require((livePcm != null) == (audioClock && live))
        require(livePcm == null || livePcm in targets)
        val liveCase = args.getString("scheduleCase")?.let(FrameSchedule::valueOf)
        require((liveCase != null) == (schedulingTest && live))
        val control = args.getString("pipelineControl") == "true"
        require(!control || pipeline && live && !schedulingTest && !audioClock && !startup)
        require(!pipeline || !(wakeups || contention || priority || handoff))
        val observeCodec = wakeups || contention || priority || pipeline
        val requireHardware = args.getString("requireHardware") == "true"
        require(!requireHardware || observeCodec)
        require(!wakeups || !handoff)
        require(!live || ((handoff || wakeups || pipeline) && !args.getString("videoChannel").isNullOrBlank()))
        val pacing = observeCodec || handoff || args.getString("pacingBenchmark") == "true"
        val compareQueues = args.getString("codecQueueBenchmark") == "true"
        require(!(handoff || observeCodec) || !compareQueues)
        assumeTrue(!pacing || Build.VERSION.SDK_INT >= 31)
        require(!priority || !(handoff || wakeups || contention))
        val stress = args.getString("extraEmotes") == "true"
        val captureChat = args.getString("captureChat") == "true"
        require(!stress || captureChat)
        val capture = if (captureChat) {
            require(pacing)
            ChatCapture.read(app, requireNotNull(args.getString("videoChannel")))
        } else null
        val workload = if (pacing) AnimatedChatWorkload(pipeline || args.getString("chatAtlas") == "true", capture, stress, live) else null
        val replay = args.getString("videoChannel")?.let {
            LiveVideoReplay(it, (args.getString("videoHeight") ?: "1080").toInt(), live)
        }
        val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        if (replay == null) check(File(dir, "video-benchmark.ts").isFile)
        val manifest = if (replay == null) File.createTempFile("bench", ".m3u8", dir) else null
        val network = if (startup && live) LiveStartup(checkNotNull(replay), early, waitMs ?: 750) else null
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
                val warmups = if (live) 0 else if (handoff || contention || pipeline) 4 else if (compareQueues) 3 else 2
                val settings = when {
                    thresholdMs != null -> listOf(Run(chat = true, thresholdMs = thresholdMs, restore = restore))
                    restore -> balanced(listOf(
                        Run(chat = true, thresholdMs = 0),
                        Run(chat = true, thresholdMs = 160),
                        Run(chat = true, thresholdMs = 160, restore = true),
                        Run(chat = true, thresholdMs = 100, restore = true),
                    ))
                    startup -> balanced(targets.map { Run(chat = true, thresholdMs = it) })
                    livePcm != null -> listOf(Run(chat = true, pcmMs = livePcm))
                    renderCase != null -> listOf(Run(chat = true, renderCase = renderCase))
                    renderer -> balanced(RenderCase.entries.map { Run(chat = true, renderCase = it) })
                    audioClock -> balanced(targets.map { Run(chat = true, pcmMs = it) })
                    liveCase != null -> listOf(Run(chat = true, schedule = liveCase))
                    schedulingTest -> balanced(FrameSchedule.entries.map { Run(chat = true, schedule = it) })
                    pipeline && live -> listOf(Run(chat = true, directPes = !control, share = !control))
                    pipeline -> balanced(listOf(
                        Run(chat = true),
                        Run(chat = true, directPes = true),
                        Run(chat = true, share = true),
                        Run(chat = true, directPes = true, share = true),
                    ))
                    contention -> balanced(Contention.entries.map {
                        Run(chat = it != Contention.VIDEO_ONLY, contention = it)
                    })
                    wakeups && live -> listOf(Run(chat = true))
                    // Two warmups, then three ABBA blocks on the same captured bytes.
                    wakeups -> (listOf(false, true) + List(12) { it % 4 in 1..2 })
                        .map { Run(chat = true, gate = it) }
                    priority -> (listOf(false, true) + List(12) { it % 4 in 1..2 }).map {
                        Run(chat = true, codecPriority = if (it) Process.THREAD_PRIORITY_DISPLAY else Process.THREAD_PRIORITY_DEFAULT)
                    }
                    live -> handoffRuns(adaptive).take(4)
                    handoff -> handoffRuns(adaptive)
                    else -> runs(compareQueues, pacing)
                }
                for ((index, setting) in settings.withIndex()) {
                    val (queueMode, deadlines, withChat, threshold) = setting
                    val probe = setting.handoff?.let(::SurfaceHandoffProbe)
                    val timing = setting.renderCase?.let { RenderIntervalProbe(it, schedulerStats) }
                    val metrics = QueueMetrics()
                    val stages = if (pipeline) VideoPipelineProbe() else null
                    val clock = when {
                        setting.thresholdMs != null -> StartupAudioClock(0, setting.thresholdMs, setting.restore)
                        setting.pcmMs != null -> StartupAudioClock(setting.pcmMs)
                        else -> null
                    }
                    val decoder = if (observeCodec) DecoderWakeupProbe(setting.gate, stages, setting.schedule) else null
                    if (setting.restore) metrics.clock = clock
                    val chat = workload?.takeIf { withChat }
                    val done = CountDownLatch(1)
                    val firstFrame = CountDownLatch(1)
                    var firstFrameNs = 0L
                    var firstReadyNs = 0L
                    var firstPlayingNs = 0L
                    var rebuffers = 0
                    var failure: PlaybackException? = null
                    val calls = AtomicInteger()
                    val callbackPriority = AtomicInteger(Int.MAX_VALUE)
                    val queuePriority = AtomicInteger(Int.MAX_VALUE)
                    lateinit var player: ExoPlayer
                    val startNs = System.nanoTime()
                    val start = SystemClock.elapsedRealtime()
                    val cpu = Process.getElapsedCpuTime()
                    scenario.onActivity { activity ->
                        val factory = object : PlaybackRenderersFactory(activity) {
                            override fun audioTrackProvider(provider: DefaultAudioSink.AudioTrackProvider) =
                                if (Build.VERSION.SDK_INT >= 31) clock?.wrap(provider) ?: provider else provider

                            override fun audioSinkBuilder(context: Context) =
                                super.audioSinkBuilder(context).also { clock?.configure(it) }

                            override fun buildAudioSink(
                                context: Context,
                                enableFloatOutput: Boolean,
                                enableAudioOutputPlaybackParams: Boolean,
                            ) = super.buildAudioSink(context, enableFloatOutput, enableAudioOutputPlaybackParams)
                                .let { clock?.observe(it) ?: it }

                            private fun thread(name: String, priority: Int, observed: AtomicInteger) =
                                object : HandlerThread(name, priority) {
                                    override fun onLooperPrepared() {
                                        observed.set(Process.getThreadPriority(Process.myTid()))
                                    }
                                }
                            private val videoFactory = setting.codecPriority?.let {
                                DefaultMediaCodecAdapterFactory(activity,
                                    { thread("BenchCallback", it, callbackPriority) },
                                    { thread("BenchQueue", it, queuePriority) },
                                ).forceEnableAsynchronous()
                            } ?: if (setting.contention == Contention.SYNC_VIDEO) {
                                DefaultMediaCodecAdapterFactory(activity).forceDisableAsynchronous()
                            } else null

                            override fun getCodecAdapterFactory(): MediaCodecAdapter.Factory {
                                val normal = super.getCodecAdapterFactory()
                                val factory = if (videoFactory == null) normal else MediaCodecAdapter.Factory { config ->
                                    val selected = if (MimeTypes.isVideo(config.format.sampleMimeType)) videoFactory else normal
                                    selected.createAdapter(config)
                                }
                                return decoder?.wrap(factory) ?: probe?.wrap(factory) ?: factory
                            }

                            override fun buildAudioRenderers(
                                context: Context,
                                extensionRendererMode: Int,
                                mediaCodecSelector: MediaCodecSelector,
                                enableDecoderFallback: Boolean,
                                audioSink: AudioSink,
                                eventHandler: Handler,
                                eventListener: AudioRendererEventListener,
                                out: ArrayList<Renderer>,
                            ) {
                                val first = out.size
                                super.buildAudioRenderers(
                                    context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback,
                                    audioSink, eventHandler, eventListener, out,
                                )
                                if (timing == null) return
                                for (i in first until out.size) {
                                    val audio = out[i] as? MediaCodecAudioRenderer ?: continue
                                    if (setting.renderCase.limitAudio) audio.setRenderTimeLimitMs(2L)
                                    out[i] = object : ForwardingRenderer(audio) {
                                        override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
                                            val start = System.nanoTime()
                                            super.render(positionUs, elapsedRealtimeUs)
                                            timing.audioEnd(start)
                                        }
                                    }
                                }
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
                                        override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
                                            calls.incrementAndGet()
                                            stages?.render(System.nanoTime())
                                            decoder?.beforeRender()
                                            probe?.beforeRender()
                                            val measured = timing?.videoStart() == true
                                            super.render(positionUs, elapsedRealtimeUs)
                                            if (measured) timing.videoEnd()
                                        }
                                    }
                                }
                            }
                        }
                        factory.enableNativePlayback()
                        factory.useVideoDeadlines = deadlines
                        if (pacing) {
                            factory.traceVideoPacing = !handoff && !observeCodec
                            if (threshold != null) factory.videoEarlySchedulingThresholdUs = threshold
                        }
                        when (queueMode) {
                            QueueMode.DEFAULT -> Unit
                            QueueMode.SYNC -> factory.forceDisableMediaCodecAsynchronousQueueing()
                            QueueMode.ASYNC -> factory.forceEnableMediaCodecAsynchronousQueueing()
                        }
                        val extractor = NativeHlsExtractorFactory(directPes = setting.directPes)
                        val hls = if (network != null) HlsMediaSource.Factory(network.source)
                            else HlsMediaSource.Factory(replay?.factory ?: DefaultDataSource.Factory(activity))
                        val source = hls
                            .setExtractorFactory(stages?.observe(extractor) ?: extractor)
                            .createMediaSource(MediaItem.fromUri(replay?.uri ?: Uri.fromFile(checkNotNull(manifest))))
                        player = ExoPlayer.Builder(activity, factory).apply {
                            if (setting.renderCase?.periodic == true) experimentalSetDynamicSchedulingEnabled(false)
                        }.build()
                        player.addAnalyticsListener(metrics)
                        player.setVideoSurfaceView(surface)
                        player.addListener(object : Player.Listener {
                            override fun onRenderedFirstFrame() {
                                if (firstFrameNs == 0L) {
                                    firstFrameNs = System.nanoTime()
                                    timing?.firstFrame(firstFrameNs)
                                    firstFrame.countDown()
                                }
                            }

                            override fun onPlayerError(error: PlaybackException) {
                                failure = error
                                firstFrame.countDown()
                                done.countDown()
                            }
                            override fun onIsPlayingChanged(isPlaying: Boolean) {
                                if (isPlaying && firstPlayingNs == 0L) firstPlayingNs = System.nanoTime()
                            }
                            override fun onPlaybackStateChanged(playbackState: Int) {
                                if (playbackState == Player.STATE_READY && firstReadyNs == 0L) firstReadyNs = System.nanoTime()
                                if (firstFrameNs != 0L && playbackState == Player.STATE_BUFFERING) rebuffers++
                                if (playbackState == Player.STATE_ENDED) done.countDown()
                            }
                        })
                        player.setMediaSource(source)
                        // Let the player thread resolve HLS and start decoding while the UI
                        // constructs the initial chat list. Do not defer chat to first frame.
                        fun prepare() {
                            player.prepare()
                            player.play()
                        }
                        if (setting.schedule == FrameSchedule.PREPARE) prepare()
                        chat?.start(activity, animate = setting.contention != Contention.STATIC_EMOTES, share = setting.share)
                        if (setting.schedule != FrameSchedule.PREPARE) prepare()
                    }
                    val completed = if (live) {
                        firstFrame.await(20, TimeUnit.SECONDS) && !done.await(15, TimeUnit.SECONDS)
                    } else done.await(30, TimeUnit.SECONDS)
                    val endNs = stages?.stop() ?: System.nanoTime()
                    timing?.stop()
                    val elapsed = SystemClock.elapsedRealtime() - start
                    val used = Process.getElapsedCpuTime() - cpu
                    val readerStatus = chat?.joinLiveReader()
                    scenario.onActivity {
                        val playback = try {
                            val chatReport = chat?.stop(readerStatus).orEmpty()
                            failure?.let { throw it }
                            check(completed)
                            val counters = checkNotNull(player.videoDecoderCounters)
                            counters.ensureUpdated()
                            check(counters.renderedOutputBufferCount > 0)
                            val details = " queue=$queueMode video=${metrics.video} audio=${metrics.audio}" +
                                    " underruns=${metrics.underruns} inputDrops=${counters.droppedInputBufferCount}" +
                                    " maxConsecutive=${counters.maxConsecutiveDroppedBufferCount}" +
                                    " earlyUs=${threshold ?: "default"} chat=${chat != null} $chatReport" +
                                    " live=$live firstFrameNs=$firstFrameNs rebuffers=$rebuffers" +
                                    " firstReadyNs=$firstReadyNs firstPlayingNs=$firstPlayingNs"
                            "run=${index - warmups} deadlines=$deadlines calls=$calls cpuMs=$used wallMs=$elapsed " +
                                "rendered=${counters.renderedOutputBufferCount} drops=${counters.droppedBufferCount} " +
                                "width=${player.videoSize.width} height=${player.videoSize.height} " +
                                "startNs=$startNs endNs=$endNs$details"
                        } finally {
                            try {
                                player.release()
                            } finally {
                                timing?.close()
                            }
                        }
                        if (timing != null) Log.i("RenderBench", "run=${index - warmups} " + timing.report())
                        val result = playback + decoder?.report(
                            requireHardware, expectVideoCallbacks = setting.contention != Contention.SYNC_VIDEO,
                        ).orEmpty() +
                            setting.contention?.let { " contention=$it" }.orEmpty()
                        // Live playback can still be releasing output until the playback thread stops.
                        val scheduling = setting.codecPriority?.let {
                            check(callbackPriority.get() == it && queuePriority.get() == it) {
                                "Requested $it but got callback=$callbackPriority queue=$queuePriority"
                            }
                            " callbackPriority=$callbackPriority queuePriority=$queuePriority"
                        }.orEmpty()
                        val stagesReport = stages?.let {
                            " pes=${setting.directPes} share=${setting.share} pipelineUntil=endNs decoderUntil=release" + it.report()
                        }.orEmpty()
                        Log.i("VideoBench", result + probe?.report().orEmpty() + scheduling + stagesReport + clock?.report().orEmpty() +
                            network?.report().orEmpty() + " capturedChat=${capture != null} extraEmotes=$stress")
                    }
                }
            }
        } finally {
            network?.close()
            manifest?.delete()
        }
    }
}
