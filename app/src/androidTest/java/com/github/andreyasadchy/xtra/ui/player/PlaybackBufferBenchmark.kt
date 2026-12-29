package com.github.andreyasadchy.xtra.ui.player

import android.app.ActivityManager
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.view.SurfaceView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.ui.chat.v2.ChatMessageTextViewTestActivity
import com.github.andreyasadchy.xtra.util.AdaptiveLiveLoadControl
import com.github.andreyasadchy.xtra.util.AdaptiveLivePlaybackController
import com.github.andreyasadchy.xtra.util.LivePlaybackPolicies
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in Media3 replay. Both switch positions use the same local two-second AVC segments. */
class PlaybackBufferBenchmark {
    private val now get() = SystemClock.elapsedRealtime()

    private inner class Link(val dir: File, val live: Boolean, val impaired: Boolean) {
        val start = now
        val failures = AtomicBoolean()
        val requests = AtomicInteger()
        val retries = AtomicInteger()

        private fun playlist(rate: String): ByteArray {
            if (!live) return File(dir, "$rate.m3u8").readBytes()
            val first = ((now - start) / 2000).toInt().coerceAtMost(25)
            return buildString {
                appendLine("#EXTM3U")
                appendLine("#EXT-X-TARGETDURATION:2")
                appendLine("#EXT-X-MEDIA-SEQUENCE:$first")
                for (i in first until first + 18) {
                    appendLine("#EXTINF:2,")
                    appendLine("$rate-${i.toString().padStart(3, '0')}.ts")
                }
            }.toByteArray()
        }

        fun source(): DataSource {
            val upstream = ByteArrayDataSource { uri ->
                val name = checkNotNull(uri.lastPathSegment)
                if (name.endsWith(".m3u8")) playlist(name.substringBefore('.'))
                else File(dir, name).readBytes()
            }
            return object : DataSource by upstream {
                var transfer = false
                var deadline = 0L
                var sequence = 0
                override fun open(dataSpec: DataSpec): Long {
                    transfer = dataSpec.uri.lastPathSegment!!.endsWith(".ts")
                    if (transfer) {
                        sequence = requests.incrementAndGet()
                        if (impaired && sequence == 4 && failures.compareAndSet(false, true)) {
                            throw IOException("Injected segment failure")
                        }
                    }
                    val length = upstream.open(dataSpec)
                    deadline = now * 1000
                    return length
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    val count = upstream.read(buffer, offset, length)
                    if (impaired && transfer && count > 0) {
                        // Slow segments, a bandwidth dip, then recovery. Model a TCP
                        // retransmit as a stall, never by corrupting the decoded bytes.
                        val kbps = when (sequence) {
                            1, 2 -> 2600
                            3, 5 -> 850
                            else -> 8000
                        }
                        deadline += count * 8L * 1000 / kbps
                        if (sequence == 5 && retries.compareAndSet(0, 1)) deadline += 350_000
                        val wait = deadline / 1000 - now
                        if (wait > 0) Thread.sleep(wait)
                    }
                    return count
                }
            }
        }
    }

    @Test fun replay() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("bufferBenchmark") == "true")
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "playback-buffer-benchmark")
        check(File(dir, "1800-000.ts").isFile)
        val mode = args.getString("profile") ?: "memory"
        require(mode in setOf("memory", "live", "vod"))
        for (enabled in listOf(false, true)) {
            val live = mode == "live"
            val impaired = mode != "memory"
            val rate = if (impaired) 1800 else 12000
            val policy = if (live) LivePlaybackPolicies.LOW_LATENCY else LivePlaybackPolicies.NORMAL
            val allocator = DefaultAllocator(true, androidx.media3.common.C.DEFAULT_BUFFER_SEGMENT_SIZE)
            val control = AdaptiveLiveLoadControl(
                AdaptiveLivePlaybackController(policy), policy,
                nonLivePolicy = LivePlaybackPolicies.NORMAL,
                delegate = LivePlaybackPolicies.NORMAL.buffers.buildLoadControl { setAllocator(allocator) },
            ).apply { fastRewindEnabled = enabled }
            val link = Link(dir, live, impaired)
            val label = "$mode rewind=$enabled"
            ActivityScenario.launch(ChatMessageTextViewTestActivity::class.java).use { scenario ->
                lateinit var player: ExoPlayer
                var frames = 0
                var ready = 0
                var error: PlaybackException? = null
                var started = 0L
                fun mark(event: String) {
                    Log.i("BufferBench", "$label $event ms=${now - started} pos=${player.currentPosition} " +
                        "ahead=${player.totalBufferedDuration} bytes=${allocator.totalBytesAllocated} " +
                        "requests=${link.requests} state=${player.playbackState} live=${player.isCurrentMediaItemLive}")
                }
                fun media(rateKbps: Int) = HlsMediaSource.Factory(DataSource.Factory { link.source() })
                    .createMediaSource(MediaItem.fromUri(Uri.parse("https://fixture.invalid/$rateKbps.m3u8")))
                scenario.onActivity { activity ->
                    val memory = activity.getSystemService(ActivityManager::class.java)
                    Log.i("BufferBench", "$label heapMiB=${memory.memoryClass} lowRam=${memory.isLowRamDevice}")
                    val surface = SurfaceView(activity)
                    activity.setContentView(surface)
                    player = ExoPlayer.Builder(activity).setLoadControl(control).build()
                    player.setVideoSurfaceView(surface)
                    player.volume = 0f
                    player.addListener(object : Player.Listener {
                        override fun onPlayerError(e: PlaybackException) { error = e }
                        override fun onRenderedFirstFrame() { frames++; mark("frame") }
                        override fun onPlaybackStateChanged(state: Int) {
                            if (state == Player.STATE_READY) ready++
                            mark("state")
                        }
                    })
                    started = now
                    player.setMediaSource(media(rate))
                    player.prepare()
                    player.play()
                }
                try {
                    fun await(condition: () -> Boolean) {
                        val end = now + 42_000
                        while (now < end) {
                            var done = false
                            scenario.onActivity {
                                error?.let { throw it }
                                done = condition()
                            }
                            if (done) return
                            Thread.sleep(100)
                        }
                        error("Timed out $label")
                    }
                    await {
                        player.isPlaying && frames > 0 && ready > 0 &&
                            if (impaired) link.requests.get() >= 11 && player.currentPosition >= 12_000
                            else player.currentPosition >= 16_000
                    }
                    scenario.onActivity {
                        mark("steady")
                        check(player.isCurrentMediaItemLive == live)
                        check(allocator.totalBytesAllocated > 0)
                        if (impaired) check(link.failures.get() && link.retries.get() == 1)
                        frames = 0
                        player.seekTo(player.currentPosition - 10_000)
                    }
                    await { player.isPlaying && frames > 0 }
                    scenario.onActivity {
                        mark("rewound")
                        frames = 0
                        if (live) player.seekToDefaultPosition() else player.seekTo(76_000)
                    }
                    await { player.isPlaying && frames > 0 }
                    scenario.onActivity {
                        mark("jumped")
                        frames = 0
                        player.setMediaSource(media(if (rate == 1800) 12000 else 1800), player.currentPosition)
                        player.prepare()
                    }
                    await { player.isPlaying && frames > 0 }
                    scenario.onActivity { mark("replacement") }
                } finally {
                    scenario.onActivity { player.release() }
                }
            }
        }
    }
}
