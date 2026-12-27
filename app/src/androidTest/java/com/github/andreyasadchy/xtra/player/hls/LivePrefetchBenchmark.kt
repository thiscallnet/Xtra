package com.github.andreyasadchy.xtra.player.hls

import android.os.SystemClock
import android.util.Log
import android.view.SurfaceView
import androidx.media3.common.MediaItem
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParserFactory
import androidx.media3.exoplayer.upstream.ParsingLoadable
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.ui.chat.v2.ChatMessageTextViewTestActivity
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt in with -e livePrefetch true and 16 consecutive two-second TS files in cache/live-test. */
class LivePrefetchBenchmark {
    @Test
    fun compareMediaRequestsAcrossPlaylistRefreshes() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("livePrefetch") == "true")
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "live-test")
        val clips = List(16) { File(dir, "$it.ts").readBytes() }
        val baseline = replay(clips, false)
        val retained = replay(clips, true)
        assertTrue("control did not reproduce repeated loads", baseline > 0)
        assertTrue("repeated loads after promotion: $retained", retained == 0)
    }

    private fun replay(clips: List<ByteArray>, retain: Boolean): Int {
        val refresh = AtomicInteger()
        val requests = ConcurrentLinkedQueue<Int>()
        val factory = DataSource.Factory {
            ByteArrayDataSource { uri ->
                val path = requireNotNull(uri.lastPathSegment)
                if (path == "live.m3u8") {
                    val edge = (5 + refresh.getAndIncrement()).coerceAtMost(clips.lastIndex)
                    buildString {
                        appendLine("#EXTM3U")
                        appendLine("#EXT-X-TARGETDURATION:2")
                        appendLine("#EXT-X-MEDIA-SEQUENCE:0")
                        repeat(edge) { appendLine("#EXTINF:2.0,\n$it.ts") }
                        appendLine("#EXT-X-TWITCH-PREFETCH:$edge.ts")
                    }.toByteArray()
                } else {
                    val index = path.removeSuffix(".ts").toInt()
                    requests.add(index)
                    clips[index]
                }
            }
        }
        val parser = TwitchHlsPlaylistParserFactory(lowLatencyEnabled = true)
        // Withhold the previous snapshot to reproduce the original missing part.
        val control = object : HlsPlaylistParserFactory by parser {
            override fun createPlaylistParser(
                multivariantPlaylist: HlsMultivariantPlaylist,
                previousMediaPlaylist: HlsMediaPlaylist?,
            ): ParsingLoadable.Parser<HlsPlaylist> =
                parser.createPlaylistParser(multivariantPlaylist, null)
        }
        ActivityScenario.launch(ChatMessageTextViewTestActivity::class.java).use { scenario ->
            var player: ExoPlayer? = null
            try {
                scenario.onActivity { activity ->
                    val surface = SurfaceView(activity)
                    activity.root.addView(surface)
                    val source = HlsMediaSource.Factory(factory)
                        .setPlaylistParserFactory(if (retain) parser else control)
                        .createMediaSource(MediaItem.fromUri("https://example.test/live.m3u8"))
                    player = ExoPlayer.Builder(activity).build().also {
                        it.volume = 0f
                        it.setVideoSurfaceView(surface)
                        it.setMediaSource(source)
                        it.prepare()
                        it.play()
                    }
                }
                val start = SystemClock.elapsedRealtime()
                while (refresh.get() < 7 && SystemClock.elapsedRealtime() - start < 25_000) {
                    SystemClock.sleep(100)
                }
                scenario.onActivity {
                    val active = requireNotNull(player)
                    Log.i("LivePrefetch", "retain=$retain requests=$requests rendered=${active.videoDecoderCounters?.renderedOutputBufferCount} error=${active.playerError?.errorCode}")
                    assertTrue(active.playerError == null && (active.videoDecoderCounters?.renderedOutputBufferCount ?: 0) > 0)
                }
            } finally {
                scenario.onActivity { player?.release() }
            }
        }
        assertTrue(refresh.get() >= 7 && requests.distinct().size >= 6)
        return requests.size - requests.distinct().size
    }
}
