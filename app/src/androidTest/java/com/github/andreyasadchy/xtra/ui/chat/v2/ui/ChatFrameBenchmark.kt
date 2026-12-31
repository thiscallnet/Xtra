package com.github.andreyasadchy.xtra.ui.chat.v2.ui

import android.net.Uri
import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.FrameMetrics
import android.view.Window
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.ui.chat.v2.ChatMessageTextViewTestActivity
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.ceil
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt in with -e chatFrameBenchmark true and a 16-second local AVC fixture in cache/chat-frames.mp4. */
class ChatFrameBenchmark {
    private enum class Case { VIDEO, TEXT, STILL, ANIMATED, CONTROLS, PAUSED_VIDEO, PAUSED, PAUSED_STILL }

    @Test fun fixedVideoAndTimeline() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(Build.VERSION.SDK_INT >= 31 && args.getString("chatFrameBenchmark") == "true")
        val clip = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "chat-frames.mp4")
        check(clip.isFile)
        val atlas = args.getString("chatAtlas") == "true"
        val cases = args.getString("chatCases")?.split(',')?.map { Case.valueOf(it) } ?: Case.entries
        val repetitions = (args.getString("chatRepeats")?.toInt() ?: 4).coerceIn(1, 10)
        val collector = HandlerThread("Frame samples").apply { start() }
        try {
            ActivityScenario.launch(ChatMessageTextViewTestActivity::class.java).use { scenario ->
                for (round in -1 until repetitions) {
                    for (case in if (round % 2 == 0) cases else cases.reversed()) {
                        sample(scenario, clip, case, round, atlas, Handler(collector.looper))
                    }
                }
            }
        } finally {
            collector.quitSafely()
            collector.join()
        }
    }

    private fun sample(
        scenario: ActivityScenario<ChatMessageTextViewTestActivity>,
        clip: File,
        case: Case,
        round: Int,
        atlas: Boolean,
        collector: Handler,
    ) {
        val paused = case in setOf(Case.PAUSED_VIDEO, Case.PAUSED, Case.PAUSED_STILL)
        val animate = case == Case.ANIMATED || case == Case.CONTROLS || case == Case.PAUSED
        val args = InstrumentationRegistry.getArguments()
        val share = args.getString("chatSharedFrames")?.toBooleanStrict()
        val pauseAnimations = paused && args.getString("chatPauseAnimations") == "true"
        val chat = if (case == Case.VIDEO || case == Case.PAUSED_VIDEO) null else AnimatedChatWorkload(
            atlas = atlas, textOnly = case == Case.TEXT, stationary = paused,
        )
        val ready = CountDownLatch(1)
        lateinit var player: ExoPlayer
        lateinit var view: PlayerView
        val frames = mutableListOf<FrameMetrics>()
        var lost = 0
        var registered = false
        var fromNanos = 0L
        var endNanos = 0L
        val listener = Window.OnFrameMetricsAvailableListener { _, metrics, skipped ->
            frames.add(FrameMetrics(metrics))
            lost += skipped
        }
        scenario.onActivity { activity ->
            val exo = ExoPlayer.Builder(activity).build()
            player = exo
            view = PlayerView(activity).apply {
                this.player = exo
                useController = case == Case.CONTROLS
                controllerShowTimeoutMs = 0
                if (case == Case.CONTROLS) showController()
            }
            val display = activity.resources.displayMetrics
            check(display.widthPixels < display.heightPixels) { "Use a portrait phone" }
            activity.root.addView(view, display.widthPixels, display.widthPixels * 9 / 16)
            player.volume = 0f
            player.addListener(object : Player.Listener {
                override fun onRenderedFirstFrame() = ready.countDown()
            })
            player.setMediaItem(MediaItem.fromUri(Uri.fromFile(clip)), 1000)
            player.prepare()
            chat?.start(activity, animate = animate, share = share)
        }
        lateinit var report: String
        var mainCpu = 0L
        var drops = 0
        var rendered = 0
        var position = 0L
        var refresh = 0f
        var cpu = 0L
        var elapsed = 0L
        try {
            // Decode the same first frame before advancing the clock. Slow startup must not
            // eat into the fixed playback sample or leave too little media for the controls case.
            check(ready.await(30, TimeUnit.SECONDS)) { "No video frame for $case" }
            if (!paused) scenario.onActivity { player.play() }
            if (pauseAnimations) scenario.onActivity { chat?.setReplayAnimationsPaused(true) }
            Thread.sleep(1500)
            scenario.onActivity { activity ->
                check(player.playbackState == Player.STATE_READY && player.isPlaying == !paused) {
                    "$case state=${player.playbackState} position=${player.currentPosition} error=${player.playerError}"
                }
                if (case == Case.CONTROLS) check(view.isControllerFullyVisible)
                refresh = activity.display!!.refreshRate
                val counters = checkNotNull(player.videoDecoderCounters)
                counters.ensureUpdated()
                rendered = counters.renderedOutputBufferCount
                drops = counters.droppedBufferCount
                position = player.currentPosition
                activity.window.addOnFrameMetricsAvailableListener(listener, collector)
                registered = true
                mainCpu = Debug.threadCpuTimeNanos()
                cpu = Process.getElapsedCpuTime()
                fromNanos = System.nanoTime()
                elapsed = SystemClock.elapsedRealtime()
            }
            Thread.sleep(4000)
            scenario.onActivity { activity ->
                endNanos = System.nanoTime()
                elapsed = SystemClock.elapsedRealtime() - elapsed
                cpu = Process.getElapsedCpuTime() - cpu
                mainCpu = Debug.threadCpuTimeNanos() - mainCpu
                activity.window.removeOnFrameMetricsAvailableListener(listener)
                registered = false
                val counters = checkNotNull(player.videoDecoderCounters)
                counters.ensureUpdated()
                rendered = counters.renderedOutputBufferCount - rendered
                drops = counters.droppedBufferCount - drops
                check(player.playbackState == Player.STATE_READY && player.isPlaying == !paused) {
                    "$case state=${player.playbackState} position=${player.currentPosition} error=${player.playerError}"
                }
                position = player.currentPosition - position
                check(if (paused) position == 0L else rendered > 0)
            }
        } finally {
            scenario.onActivity { activity ->
                if (registered) activity.window.removeOnFrameMetricsAvailableListener(listener)
                view.player = null
                player.release()
                activity.root.removeView(view)
                report = chat?.stop().orEmpty()
            }
        }
        val drained = CountDownLatch(1)
        collector.post { drained.countDown() }
        check(drained.await(2, TimeUnit.SECONDS))
        // Exclude callbacks for frames scheduled before the sample began.
        val windowFrames = frames.filter {
            it.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP) in fromNanos until endNanos
        }
        fun p95(metric: Int): Long {
            val samples = windowFrames.map { it.getMetric(metric) }.filter { it >= 0L }.sorted()
            return if (samples.isEmpty()) -1 else samples[ceil(samples.size * .95).toInt() - 1] / 1000
        }
        val timed = windowFrames.filter {
            it.getMetric(FrameMetrics.TOTAL_DURATION) >= 0L && it.getMetric(FrameMetrics.DEADLINE) >= 0L
        }
        val late = timed.count { it.getMetric(FrameMetrics.TOTAL_DURATION) > it.getMetric(FrameMetrics.DEADLINE) }
        Log.i("ChatFrames", "round=$round mode=$case atlas=$atlas share=$share pauseAnimations=$pauseAnimations hz=$refresh elapsedMs=$elapsed " +
            "processMs=$cpu uiUs=${mainCpu / 1000} mediaMs=$position rendered=$rendered drops=$drops " +
            "frames=${windowFrames.size} timed=${timed.size} late=$late lost=$lost " +
            "excluded=${frames.size - windowFrames.size} totalUs=${p95(FrameMetrics.TOTAL_DURATION)} " +
            "drawUs=${p95(FrameMetrics.DRAW_DURATION)} issueUs=${p95(FrameMetrics.COMMAND_ISSUE_DURATION)} " +
            "swapUs=${p95(FrameMetrics.SWAP_BUFFERS_DURATION)} $report")
    }
}
