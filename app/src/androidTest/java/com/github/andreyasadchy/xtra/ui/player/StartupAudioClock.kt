package com.github.andreyasadchy.xtra.ui.player

import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer

/** Playback-thread observations only. Never poll the sink outside the player's own calls. */
internal class StartupAudioClock(private val targetMs: Int) {
    private var playNs = 0L
    private var writeNs = 0L
    private var positionUs = AudioSink.CURRENT_POSITION_NOT_SET
    private var movingNs = 0L
    private var bufferUs = 0L

    fun configure(builder: DefaultAudioSink.Builder) {
        if (targetMs == 0) return
        builder.setAudioTrackBufferSizeProvider(
            DefaultAudioTrackBufferSizeProvider.Builder()
                .setTargetPcmBufferDurationUs(targetMs * 1000)
                .build(),
        )
    }

    fun observe(sink: AudioSink): AudioSink = object : ForwardingAudioSink(sink) {
        override fun play() {
            if (playNs == 0L) playNs = System.nanoTime()
            super.play()
        }

        override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
            val before = buffer.position()
            val result = super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
            if (writeNs == 0L && buffer.position() > before) {
                writeNs = System.nanoTime()
                bufferUs = getAudioTrackBufferSizeUs()
            }
            return result
        }

        override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
            val value = super.getCurrentPositionUs(sourceEnded)
            if (playNs != 0L && movingNs == 0L && value != AudioSink.CURRENT_POSITION_NOT_SET) {
                if (positionUs == AudioSink.CURRENT_POSITION_NOT_SET) positionUs = value
                else if (value > positionUs) movingNs = System.nanoTime()
            }
            return value
        }
    }

    // Sink consumption and clock progress do not establish acoustic presentation.
    fun report() = " pcmTargetMs=$targetMs pcmBufferUs=$bufferUs audioPlayNs=$playNs" +
        " audioConsumedNs=$writeNs audioMovingNs=$movingNs"
}
