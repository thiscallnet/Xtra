package com.github.andreyasadchy.xtra.ui.player

import android.media.AudioTrack
import android.os.Build
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer

/** Playback-thread observations only. Never poll the sink outside the player's own calls. */
internal class StartupAudioClock(
    private val targetMs: Int,
    private val thresholdMs: Int? = null,
    private val restore: Boolean = false,
) {
    @Volatile private var pending: AudioTrack? = null
    @Volatile private var underrun = false
    private var restoredNs = 0L
    private var restoredFrames = 0
    private var reason = "none"

    // Analytics runs on the application thread. Only touch the track on the playback thread.
    fun underrun() { underrun = true }

    private fun restoreOnce() {
        val track = pending ?: return
        if (Build.VERSION.SDK_INT < 31 || (movingNs == 0L && !underrun)) return
        pending = null
        reason = if (underrun) "underrun" else "moving"
        track.setStartThresholdInFrames(initial)
        restoredNs = System.nanoTime()
        restoredFrames = track.startThresholdInFrames
        check(restoredFrames == initial && track.bufferCapacityInFrames == capacity && track.bufferSizeInFrames == size)
    }

    private var playNs = 0L
    private var writeNs = 0L
    private var positionUs = AudioSink.CURRENT_POSITION_NOT_SET
    private var movingNs = 0L
    private var bufferUs = 0L
    private var tracks = 0
    private var capacity = 0
    private var size = 0
    private var initial = 0
    private var actual = 0
    private var rate = 0

    @androidx.annotation.RequiresApi(31)
    fun wrap(provider: DefaultAudioSink.AudioTrackProvider): DefaultAudioSink.AudioTrackProvider {
        val target = thresholdMs ?: return provider
        return DefaultAudioSink.AudioTrackProvider { config, attributes, session, context ->
            val track = provider.getAudioTrack(config, attributes, session, context)
            try {
                tracks++
                rate = track.sampleRate
                capacity = track.bufferCapacityInFrames
                size = track.bufferSizeInFrames
                initial = track.startThresholdInFrames
                if (target > 0) {
                    track.setStartThresholdInFrames(minOf(initial, (rate * target / 1000).coerceAtLeast(1)))
                }
                actual = track.startThresholdInFrames
                check(track.bufferCapacityInFrames == capacity && track.bufferSizeInFrames == size)
                if (restore && actual != initial) pending = track
                track
            } catch (failure: Throwable) {
                track.release()
                throw failure
            }
        }
    }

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
            if (restore && underrun) restoreOnce()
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
            if (restore) restoreOnce()
            return value
        }

        override fun flush() {
            pending = null
            super.flush()
        }
    }

    // Sink consumption and clock progress do not establish acoustic presentation.
    fun report() = " pcmTargetMs=$targetMs pcmBufferUs=$bufferUs audioPlayNs=$playNs" +
        " audioConsumedNs=$writeNs audioMovingNs=$movingNs" +
        (thresholdMs?.let {
            check(tracks == 1 && actual > 0 && movingNs > 0L) { "Unconfirmed audio startup" }
            check(!restore || actual == initial || restoredNs != 0L) { "Unconfirmed threshold restore" }
            " thresholdMs=$it capacityFrames=$capacity sizeFrames=$size rate=$rate" +
                " initialFrames=$initial startFrames=$actual restore=$restore restoredNs=$restoredNs" +
                " restoredFrames=$restoredFrames restoreReason=$reason"
        } ?: "")
}
