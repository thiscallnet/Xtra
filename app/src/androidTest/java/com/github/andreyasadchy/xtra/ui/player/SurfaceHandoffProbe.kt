package com.github.andreyasadchy.xtra.ui.player

import android.media.MediaCodec
import android.os.Handler
import android.os.Looper
import android.util.SparseLongArray
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ThrowingRunnable
import androidx.media3.decoder.CryptoInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** One player per probe. Leave audio, codec selection, frame timestamps and buffer ownership intact. */
internal class SurfaceHandoffProbe(private val mode: Mode, refreshHz: Float) {
    enum class Mode { CONTROL, COALESCE, POLL, ADAPTIVE, PRESSURE, FEEDBACK }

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
    private var deferred = 0
    private val callbacks = FrameCallbackSamples(refreshHz)
    private val polls = CodecPollSamples()
    private var slowReleases = 0
    private var recovery = 0
    private val adaptive = mode == Mode.ADAPTIVE || mode == Mode.PRESSURE || mode == Mode.FEEDBACK

    fun beforeRender() {
        polls.begin()
        // A callback racing the drain must be able to schedule the next pass.
        if (mode == Mode.COALESCE || adaptive) pending.set(false)
    }

    fun afterRender() = polls.end()

    fun wrap(factory: MediaCodecAdapter.Factory) = MediaCodecAdapter.Factory { config ->
        val codec = factory.createAdapter(config)
        if (MimeTypes.isVideo(config.format.sampleMimeType)) {
            VideoAdapter(codec).also {
                try {
                    it.observe()
                } catch (failure: Exception) {
                    codec.release()
                    throw failure
                }
            }
        } else codec
    }

    private inner class VideoAdapter(private val codec: MediaCodecAdapter) : MediaCodecAdapter by codec {
        @Volatile private var lastTargetNs = 0L
        private var blockedUntilNs = 0L
        private var recoverUntilNs = 0L
        private var yielded = false
        private val pts = SparseLongArray()
        private var active = true

        fun observe() {
            // This non-tunneled benchmark owns the listener. Codec render callbacks
            // are a proxy. SurfaceFlinger remains the independent presentation check.
            codec.setOnFrameRenderedListener({ _, presentationUs, renderedNs ->
                if (active) {
                    val now = System.nanoTime()
                    if (callbacks.rendered(presentationUs, renderedNs, now) && mode == Mode.FEEDBACK) {
                        recovery++
                        recoverUntilNs = now + 250_000_000L
                        lastTargetNs = 0L
                    }
                }
            }, Handler(checkNotNull(Looper.myLooper())))
        }

        override fun dequeueInputBufferIndex() = codec.dequeueInputBufferIndex().also {
            polls.input(empty = it == MediaCodec.INFO_TRY_AGAIN_LATER)
        }

        override fun queueInputBuffer(index: Int, offset: Int, size: Int, presentationTimeUs: Long, flags: Int) {
            codec.queueInputBuffer(index, offset, size, presentationTimeUs, flags)
            polls.queue()
        }

        override fun queueSecureInputBuffer(index: Int, offset: Int, info: CryptoInfo, presentationTimeUs: Long, flags: Int) {
            codec.queueSecureInputBuffer(index, offset, info, presentationTimeUs, flags)
            polls.queue()
        }

        override fun dequeueOutputBufferIndex(info: MediaCodec.BufferInfo): Int {
            val now = System.nanoTime()
            // Yield at most one drain pass after a slow handoff, with more than
            // two 60 Hz frame periods in reserve. Never sleep or hold a codec buffer.
            if (!yielded && now < blockedUntilNs && now >= recoverUntilNs && lastTargetNs - now > 34_000_000L) {
                yielded = true
                deferred++
                polls.excludePass()
                return MediaCodec.INFO_TRY_AGAIN_LATER
            }
            yielded = false
            return codec.dequeueOutputBufferIndex(info).also {
                polls.output(empty = it == MediaCodec.INFO_TRY_AGAIN_LATER, buffer = it >= 0)
                if (it >= 0) pts.put(it, info.presentationTimeUs)
            }
        }

        override fun flush() {
            polls.excludePass()
            callbacks.resetPending()
            pts.clear()
            pending.set(false)
            lastTargetNs = 0L
            blockedUntilNs = 0L
            recoverUntilNs = 0L
            yielded = false
            codec.flush()
        }

        override fun release() {
            polls.excludePass()
            active = false
            callbacks.resetPending()
            codec.release()
        }

        // Kotlin delegation alone does not preserve overrides of Java default methods.
        override fun <E : Exception> useBuffer(runnable: ThrowingRunnable<E>) = codec.useBuffer(runnable)

        override fun registerOnBufferAvailableListener(listener: MediaCodecAdapter.OnBufferAvailableListener): Boolean {
            // Return false to request Media3's normal polling fallback. The adapter still
            // consumes platform buffer callbacks and queues asynchronously.
            if (mode == Mode.POLL) return false
            return codec.registerOnBufferAvailableListener(object : MediaCodecAdapter.OnBufferAvailableListener {
                private fun forward(): Boolean {
                    notifications.incrementAndGet()
                    val merge = mode == Mode.COALESCE || (adaptive && lastTargetNs - System.nanoTime() > 25_000_000L)
                    if (!merge || !pending.getAndSet(true)) return true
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

        override fun releaseOutputBuffer(index: Int, render: Boolean) {
            codec.releaseOutputBuffer(index, render)
            polls.release(render)
        }

        override fun releaseOutputBuffer(index: Int, renderTimeStampNs: Long) {
            val start = System.nanoTime()
            codec.releaseOutputBuffer(index, renderTimeStampNs)
            val end = System.nanoTime()
            val elapsed = end - start
            polls.excludePass()
            callbacks.submit(pts.get(index), renderTimeStampNs)
            if (adaptive && end >= recoverUntilNs) lastTargetNs = renderTimeStampNs
            if (elapsed > 4_000_000L) {
                slowReleases++
                if (mode == Mode.PRESSURE || mode == Mode.FEEDBACK) blockedUntilNs = end + 50_000_000L
            }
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
        "meanLeadUs=${leadNs / maxOf(1, releases) / 1000} lateEntry=$lateAtEntry lateReturn=$lateAtReturn " +
        "${polls.report()} ${callbacks.report()} " +
        "slowReleases=$slowReleases deferred=$deferred recovery=$recovery"
}
