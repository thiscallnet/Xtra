package com.github.andreyasadchy.xtra.ui.player

import android.os.SystemClock
import android.view.SurfaceView
import androidx.core.content.edit
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.StreamMetadata
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.exoplayer.DefaultLivePlaybackSpeedControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LivePlaybackSpeedControl
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.SilenceMediaSource
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.ui.chat.v2.ChatMessageTextViewTestActivity
import com.github.andreyasadchy.xtra.util.AdaptiveLivePlaybackSpeedControl
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VideoDelayPlaybackTest {
    @Test
    fun audioDelayPadsOnceDropsOnlyExcessFramesAndResetsOnSeek() {
        var target = 2
        val processor = AudioDelayProcessor { _, _ -> target }
        processor.enabled = true
        processor.configure(AudioProcessor.AudioFormat(
            48_000, 1, androidx.media3.common.C.ENCODING_PCM_16BIT,
        ))
        fun process(vararg samples: Int): List<Int> {
            val input = ByteBuffer.allocateDirect(samples.size * 2).order(java.nio.ByteOrder.nativeOrder())
            samples.forEach { input.putShort(it.toShort()) }
            input.flip()
            processor.queueInput(input)
            val output = processor.output
            return buildList { while (output.hasRemaining()) add(output.short.toInt()) }
        }
        processor.flush(StreamMetadata.DEFAULT)
        org.junit.Assert.assertEquals(listOf(0, 0, 1, 2), process(1, 2))
        org.junit.Assert.assertEquals(listOf(3, 4), process(3, 4))
        target = 0
        org.junit.Assert.assertEquals(emptyList<Int>(), process(5))
        org.junit.Assert.assertEquals(listOf(7), process(6, 7))
        target = 1
        org.junit.Assert.assertEquals(listOf(0, 8), process(8))
        processor.flush(StreamMetadata.DEFAULT)
        org.junit.Assert.assertEquals(listOf(0, 9), process(9))
        processor.enabled = false
        org.junit.Assert.assertFalse(processor.isActive)
    }

    @Test
    fun automaticCatchUpCannotReinsertSilenceWhileDelayed() {
        var requested = 1f
        val delegate = object : LivePlaybackSpeedControl by DefaultLivePlaybackSpeedControl.Builder().build() {
            override fun getAdjustedPlaybackSpeed(liveOffsetUs: Long, bufferedDurationUs: Long) = requested
        }
        val processor = AudioDelayProcessor { rate, speed -> (rate * speed * 0.4f).toInt() }
        processor.enabled = true
        val control = AdaptiveLivePlaybackSpeedControl(delegate) { processor.enabled }
        processor.configure(AudioProcessor.AudioFormat(48_000, 1, androidx.media3.common.C.ENCODING_PCM_16BIT))
        processor.flush(StreamMetadata.DEFAULT)
        val samples = 4800
        var outputFrames = 0
        for ((block, speed) in listOf(1f, 1.01f, 1.02f, 1.03f, 1.01f, 1f).withIndex()) {
            requested = speed
            val adjusted = control.getAdjustedPlaybackSpeed(5_000_000L, 3_000_000L)
            if (adjusted != processor.speed) {
                processor.speed = adjusted
                processor.flush(StreamMetadata.DEFAULT)
            }
            val input = ByteBuffer.allocateDirect(samples * 2).order(java.nio.ByteOrder.nativeOrder())
            repeat(samples) { input.putShort((block * samples + it + 1).toShort()) }
            input.flip()
            processor.queueInput(input)
            val output = processor.output
            if (block == 0) repeat(19_200) { assertTrue(output.short.toInt() == 0) }
            repeat(samples) { assertTrue(output.short.toInt() == block * samples + it + 1) }
            assertTrue(!output.hasRemaining())
            outputFrames += output.limit() / 2
            // The audible sample stays 400 ms behind the video clock at every boundary.
            org.junit.Assert.assertEquals(19_200, outputFrames - (block + 1) * samples)
        }
        processor.enabled = false
        requested = 1.03f
        org.junit.Assert.assertEquals(requested, control.getAdjustedPlaybackSpeed(5_000_000L, 3_000_000L), 0f)
    }

    @Test
    fun videoFollowsDelayChangesWithoutRestartingOrBlockingEndOfPlayback() = checkPlayback(false)

    @Test
    fun matchingAudioAndVideoMarkersStayAlignedAcrossSpeedChanges() = checkPlayback(true)

    // Put a single sample marker in the first frame of each real sink checkpoint,
    // measure where it emerges before Sonic, and remove it before playback.
    private class Marker(private val observedUs: AtomicLong? = null) : BaseAudioProcessor() {
        private var pending = true

        override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat) = inputAudioFormat

        override fun onFlush(streamMetadata: StreamMetadata) {
            pending = true
        }

        override fun queueInput(inputBuffer: ByteBuffer) {
            if (!inputBuffer.hasRemaining()) return
            val out = replaceOutputBuffer(inputBuffer.remaining())
            out.put(inputBuffer).flip()
            if (!pending) return
            pending = false
            if (observedUs == null) {
                out.putShort(0, 1)
            } else {
                val frameSize = inputAudioFormat.bytesPerFrame
                val index = (0 until out.limit() step frameSize).firstOrNull { out.getShort(it).toInt() == 1 }
                observedUs.set(if (index == null) -1 else index / frameSize * 1_000_000L / inputAudioFormat.sampleRate)
                if (index != null) out.putShort(index, 0)
            }
        }
    }

    private fun checkPlayback(changeSpeed: Boolean) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = context.prefs()
        val previous = preferences.all
        val frameUs = AtomicLong(-1)
        val audioUs = AtomicLong(-1)
        ActivityScenario.launch(ChatMessageTextViewTestActivity::class.java).use { scenario ->
            var player: ExoPlayer? = null
            try {
                scenario.onActivity { activity ->
                    preferences.edit {
                        putInt(C.PLAYER_AUDIO_DELAY_MS, if (changeSpeed) 400 else 0)
                        putInt(C.PLAYER_VIDEO_DELAY_MS, if (changeSpeed) 400 else 0)
                        putBoolean(C.PLAYER_VIDEO_DELAY_BLUETOOTH_ONLY, false)
                    }
                    val surface = SurfaceView(activity)
                    activity.root.addView(surface)
                    val video = DefaultMediaSourceFactory(activity).createMediaSource(
                        MediaItem.fromUri("android.resource://${context.packageName}/${R.raw.player_preview}"),
                    )
                    val factory = if (changeSpeed) object : PlaybackRenderersFactory(activity) {
                        override fun audioProcessors(sync: AudioProcessor) = arrayOf(Marker(), sync, Marker(audioUs))
                    } else PlaybackRenderersFactory(activity)
                    player = ExoPlayer.Builder(activity, factory).build().apply {
                        setVideoSurfaceView(surface)
                        setVideoFrameMetadataListener { pts, _, _, _ -> frameUs.set(pts) }
                        setMediaSource(MergingMediaSource(video, SilenceMediaSource(8_000_000L)))
                        prepare()
                        play()
                    }
                }
                // Compare the same player and decoder before and after the change,
                // cancelling the renderer's fixed frame-release lookahead.
                fun lagAt(positionMs: Long): Long {
                    val deadline = SystemClock.elapsedRealtime() + 15_000
                    while (SystemClock.elapsedRealtime() < deadline) {
                        var lag: Long? = null
                        scenario.onActivity {
                            val position = requireNotNull(player).currentPosition
                            val pts = frameUs.get()
                            if (position >= positionMs && pts >= 0) lag = position - pts / 1000
                        }
                        lag?.let { return it }
                        SystemClock.sleep(40)
                    }
                    error("Playback did not reach $positionMs ms")
                }
                if (changeSpeed) {
                    fun checkMarkers(positionMs: Long, speed: Float) {
                        val videoMs = lagAt(positionMs) / speed
                        val audioMs = audioUs.get() / 1000 / speed
                        android.util.Log.i("VideoDelayTest", "speed=$speed audioMs=$audioMs videoMs=$videoMs")
                        assertTrue("audio at $speed = $audioMs", audioMs in 399f..401f)
                        assertTrue("video at $speed = $videoMs", videoMs in 260f..520f)
                    }
                    checkMarkers(1500, 1f)
                    scenario.onActivity { requireNotNull(player).setPlaybackSpeed(2f) }
                    checkMarkers(4500, 2f)
                    scenario.onActivity { requireNotNull(player).setPlaybackSpeed(1f) }
                    checkMarkers(6900, 1f)
                    return
                }
                val baseline = lagAt(1250)
                preferences.edit { putInt(C.PLAYER_VIDEO_DELAY_MS, 400) }
                val delayed = lagAt(3000)
                preferences.edit { putInt(C.PLAYER_VIDEO_DELAY_MS, 0) }
                val restored = lagAt(4750)
                android.util.Log.i("VideoDelayTest", "lagMs baseline=$baseline delayed=$delayed restored=$restored")
                assertTrue("delay shift = ${delayed - baseline}", delayed - baseline in 275..525)
                assertTrue("restored shift = ${restored - baseline}", restored - baseline in -125..125)
                preferences.edit {
                    putInt(C.PLAYER_VIDEO_DELAY_MS, 400)
                    putInt(C.PLAYER_AUDIO_DELAY_MS, 400)
                }
                scenario.onActivity { requireNotNull(player).seekTo(6500) }
                val deadline = SystemClock.elapsedRealtime() + 10_000
                var ended = false
                while (!ended && SystemClock.elapsedRealtime() < deadline) {
                    scenario.onActivity { ended = player?.playbackState == Player.STATE_ENDED }
                    SystemClock.sleep(100)
                }
                assertTrue("Delayed video did not drain after seek", ended)
            } finally {
                scenario.onActivity { player?.release() }
                preferences.edit {
                    val audio = previous[C.PLAYER_AUDIO_DELAY_MS] as? Int
                    if (audio == null) remove(C.PLAYER_AUDIO_DELAY_MS) else putInt(C.PLAYER_AUDIO_DELAY_MS, audio)
                    val delay = previous[C.PLAYER_VIDEO_DELAY_MS] as? Int
                    val bluetooth = previous[C.PLAYER_VIDEO_DELAY_BLUETOOTH_ONLY] as? Boolean
                    if (delay == null) remove(C.PLAYER_VIDEO_DELAY_MS) else putInt(C.PLAYER_VIDEO_DELAY_MS, delay)
                    if (bluetooth == null) remove(C.PLAYER_VIDEO_DELAY_BLUETOOTH_ONLY)
                    else putBoolean(C.PLAYER_VIDEO_DELAY_BLUETOOTH_ONLY, bluetooth)
                }
            }
        }
    }
}
