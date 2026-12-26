package com.github.andreyasadchy.xtra.ui.player.captions

import android.os.SystemClock
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.SilenceMediaSource
import androidx.test.core.app.ActivityScenario
import com.github.andreyasadchy.xtra.ui.chat.v2.ChatMessageTextViewTestActivity
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessingPipeline
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import java.nio.ByteBuffer
import androidx.media3.exoplayer.audio.AudioCapabilities
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveCaptionAudioSinkInstrumentationTest {
    @Test
    fun playingSinkRestartsCaptureWithNonzeroDelay() {
        val capturing = AtomicBoolean(false)
        val delayMs = AtomicInteger(0)
        val buffers = AtomicInteger(0)
        val sink = object : TeeAudioProcessor.AudioBufferSink {
            override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) = Unit
            override fun handleBuffer(buffer: ByteBuffer) {
                if (buffer.hasRemaining()) buffers.incrementAndGet()
            }
        }
        // Use the real renderer and AudioTrack path. The default pipeline initially
        // has no active caption processor and is reconfigured during playback.
        var player: ExoPlayer? = null
        ActivityScenario.launch(ChatMessageTextViewTestActivity::class.java).use { scenario ->
            fun awaitPosition(positionMs: Long) {
                val deadline = SystemClock.elapsedRealtime() + 15_000
                while (SystemClock.elapsedRealtime() < deadline) {
                    var reached = false
                    scenario.onActivity { reached = requireNotNull(player).currentPosition >= positionMs }
                    if (reached) return
                    Thread.sleep(25)
                }
                error("Audio did not reach $positionMs ms")
            }
            try {
                scenario.onActivity { activity ->
                    val factory = LiveCaptionRenderersFactory(activity, sink, delayMs::get, capturing::get)
                    player = ExoPlayer.Builder(activity, factory).build().apply {
                        setMediaSource(SilenceMediaSource(12_000_000L))
                        prepare()
                        play()
                    }
                }
                awaitPosition(500)
                assertEquals(0, buffers.get())
                delayMs.set(100)
                capturing.set(true)
                awaitPosition(1800)
                assertTrue(buffers.get() > 0)
                capturing.set(false)
                delayMs.set(0)
                awaitPosition(2400)
                val stopped = buffers.get()
                awaitPosition(3000)
                assertEquals(stopped, buffers.get())
                capturing.set(true)
                awaitPosition(4300)
                assertTrue(buffers.get() > stopped)
            } finally {
                scenario.onActivity { player?.release() }
            }
        }
    }

    @Test
    fun disabledCaptionsBypassPcmCopiesAndCanRestart() {
        var capturing = false
        var delay = 0
        var received = 0
        var configured = false
        val sink = object : TeeAudioProcessor.AudioBufferSink {
            override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
                configured = sampleRateHz == 48000 && channelCount == 2 && encoding == C.ENCODING_PCM_16BIT
            }

            override fun handleBuffer(buffer: ByteBuffer) {
                assertTrue(configured)
                assertTrue(buffer.isReadOnly)
                received += buffer.remaining()
            }
        }
        val captions = CaptionPresentationDelayAudioProcessor(sink, { delay }, { capturing })
        val pipeline = AudioProcessingPipeline(com.google.common.collect.ImmutableList.of<AudioProcessor>(captions))
        pipeline.configure(AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_16BIT))
        pipeline.flush(AudioProcessor.StreamMetadata.DEFAULT)
        assertTrue(!pipeline.isOperational)
        repeat(2) {
            capturing = true
            assertTrue(captions.updateEnabled())
            pipeline.flush(AudioProcessor.StreamMetadata.DEFAULT)
            assertTrue(pipeline.isOperational)
            val data = ByteArray(4096) { it.toByte() }
            pipeline.queueInput(ByteBuffer.allocateDirect(data.size).apply { put(data); flip() })
            val out = ByteArray(data.size)
            pipeline.output.get(out)
            org.junit.Assert.assertArrayEquals(data, out)
            assertEquals((it + 1) * data.size, received)
            delay = 100
            capturing = false
            assertTrue(!captions.updateEnabled())
            delay = 0
            assertTrue(captions.updateEnabled())
            pipeline.flush(AudioProcessor.StreamMetadata.DEFAULT)
            assertTrue(!pipeline.isOperational)
        }
        pipeline.reset()
    }

    @Test
    fun captionSinkRejectsEncodedDirectFormats() {
        val sink = DefaultAudioSink.Builder()
            .setAudioCapabilities(AudioCapabilities.DEFAULT_AUDIO_CAPABILITIES)
            .build()
        try {
            val encoded = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AC3).build()
            val pcm = Format.Builder()
                .setSampleMimeType(MimeTypes.AUDIO_RAW)
                .setPcmEncoding(C.ENCODING_PCM_16BIT)
                .setSampleRate(48_000)
                .setChannelCount(2)
                .build()
            assertEquals(AudioSink.SINK_FORMAT_UNSUPPORTED, sink.getFormatSupport(encoded))
            assertTrue(sink.getFormatSupport(pcm) != AudioSink.SINK_FORMAT_UNSUPPORTED)
        } finally {
            sink.release()
        }
    }
}
