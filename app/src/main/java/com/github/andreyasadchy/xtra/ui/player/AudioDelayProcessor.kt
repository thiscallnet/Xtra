package com.github.andreyasadchy.xtra.ui.player

import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.StreamMetadata
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer

/**
 * Media3 derives the playback clock from audio output. Holding input alone would stall
 * that clock and delay the picture too. Insert silence to advance it while preserving
 * the original samples, and skip only the excess frames when reducing the delay.
 */
@UnstableApi
internal class AudioDelayProcessor(
    private val targetFrames: (Int, Float) -> Int,
) : BaseAudioProcessor() {
    var speed = 1f
    private var appliedFrames = 0

    override fun onConfigure(inputAudioFormat: AudioFormat) = inputAudioFormat

    // DefaultAudioSink anchors the clock to the next source timestamp on every
    // processor flush, including speed changes. Padding belongs to one checkpoint.
    override fun onFlush(streamMetadata: StreamMetadata) {
        appliedFrames = 0
    }

    // Let Media3 bypass this processor entirely at zero. Returning a slice from
    // queueInput would retain decoder-owned memory after the caller releases it.
    var enabled = false
    override fun isActive() = super.isActive() && enabled

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val frameSize = inputAudioFormat.bytesPerFrame
        val delta = targetFrames(inputAudioFormat.sampleRate, speed) - appliedFrames
        val adjustment = delta.coerceAtLeast(-(inputBuffer.remaining() / frameSize))
        appliedFrames += adjustment
        val output = replaceOutputBuffer(inputBuffer.remaining() + adjustment * frameSize)
        if (adjustment < 0) {
            inputBuffer.position(inputBuffer.position() - adjustment * frameSize)
        } else {
            var padding = adjustment * frameSize
            while (padding > 0) {
                val count = minOf(padding, silence.size)
                output.put(silence, 0, count)
                padding -= count
            }
        }
        output.put(inputBuffer).flip()
    }

    private companion object {
        val silence = ByteArray(4096)
    }
}
