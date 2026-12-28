package com.github.andreyasadchy.xtra.ui.player

import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ThrowingRunnable
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** One player per probe. Leave audio, codec selection, frame timestamps and buffer ownership intact. */
internal class SurfaceHandoffProbe(private val mode: Mode) {
    enum class Mode { CONTROL, COALESCE, POLL }

    private val pending = AtomicBoolean()
    private val notifications = AtomicInteger()
    private val merged = AtomicInteger()
    private var registered = false
    private var releases = 0
    private var releaseNs = 0L
    private var peakNs = 0L
    private var overBudget = 0
    private var lateAtEntry = 0
    private var lateAtReturn = 0
    private var leadNs = 0L

    fun beforeRender() {
        // A callback racing the drain must be able to schedule the next pass.
        if (mode == Mode.COALESCE) pending.set(false)
    }

    fun wrap(factory: MediaCodecAdapter.Factory) = MediaCodecAdapter.Factory { config ->
        val codec = factory.createAdapter(config)
        if (MimeTypes.isVideo(config.format.sampleMimeType)) VideoAdapter(codec) else codec
    }

    private inner class VideoAdapter(private val codec: MediaCodecAdapter) : MediaCodecAdapter by codec {
        // Kotlin delegation alone does not preserve overrides of Java default methods.
        override fun <E : Exception> useBuffer(runnable: ThrowingRunnable<E>) = codec.useBuffer(runnable)

        override fun registerOnBufferAvailableListener(listener: MediaCodecAdapter.OnBufferAvailableListener): Boolean {
            // Return false to request Media3's normal polling fallback. The adapter still
            // consumes platform buffer callbacks and queues asynchronously.
            if (mode == Mode.POLL) return false
            return codec.registerOnBufferAvailableListener(object : MediaCodecAdapter.OnBufferAvailableListener {
                private fun forward(): Boolean {
                    notifications.incrementAndGet()
                    if (mode != Mode.COALESCE || !pending.getAndSet(true)) return true
                    merged.incrementAndGet()
                    return false
                }

                override fun onInputBufferAvailable() {
                    if (forward()) listener.onInputBufferAvailable()
                }

                override fun onOutputBufferAvailable() {
                    if (forward()) listener.onOutputBufferAvailable()
                }
            }).also { registered = it }
        }

        override fun releaseOutputBuffer(index: Int, renderTimeStampNs: Long) {
            val start = System.nanoTime()
            codec.releaseOutputBuffer(index, renderTimeStampNs)
            val end = System.nanoTime()
            val elapsed = end - start
            releases++
            releaseNs += elapsed
            peakNs = maxOf(peakNs, elapsed)
            if (elapsed > 16_666_667L) overBudget++
            leadNs += renderTimeStampNs - start
            if (start > renderTimeStampNs) lateAtEntry++
            if (end > renderTimeStampNs) lateAtReturn++
        }
    }

    // Read after playback ends. Returning after the target is not proof of a missed presentation.
    fun report() = " handoff=$mode registered=$registered notifications=$notifications merged=$merged " +
        "timed=$releases releaseUs=${releaseNs / 1000} peakUs=${peakNs / 1000} over16ms=$overBudget " +
        "meanLeadUs=${leadNs / maxOf(1, releases) / 1000} lateEntry=$lateAtEntry lateReturn=$lateAtReturn"
}
