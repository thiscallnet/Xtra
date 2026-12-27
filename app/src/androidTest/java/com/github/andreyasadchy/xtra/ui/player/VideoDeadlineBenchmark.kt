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

/** Opt in with -e videoBenchmark true and an eight-second AVC/AAC TS in cache/video-benchmark.ts. */
class VideoDeadlineBenchmark {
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
                // Warm both paths, then alternate which one goes first.
                val order = listOf(false, true, false, true, true, false, true, false, false, true)
                for ((index, deadlines) in order.withIndex()) {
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
                        val source = HlsMediaSource.Factory(DefaultDataSource.Factory(activity))
                            .setExtractorFactory(NativeHlsExtractorFactory())
                            .createMediaSource(MediaItem.fromUri(Uri.fromFile(manifest)))
                        player = ExoPlayer.Builder(activity, factory).build()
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
                            Log.i(
                                "VideoBench",
                                "run=${index - 2} deadlines=$deadlines calls=$calls cpuMs=$used wallMs=$elapsed " +
                                    "rendered=${counters.renderedOutputBufferCount} drops=${counters.droppedBufferCount} " +
                                    "width=${player.videoSize.width} height=${player.videoSize.height}",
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
