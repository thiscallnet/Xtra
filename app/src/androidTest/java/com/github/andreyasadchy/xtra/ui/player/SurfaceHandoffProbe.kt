package com.github.andreyasadchy.xtra.ui.player

import android.media.MediaCodec
import android.os.Handler
import android.os.Looper
import android.util.SparseLongArray
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ThrowingRunnable
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** One player per probe. Leave audio, codec selection, frame timestamps and buffer ownership intact. */
internal class SurfaceHandoffProbe(private val mode: Mode) {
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
    private var matched = 0
    private var lateFrames = 0
    private var delayedCallbacks = 0
    private var slowReleases = 0
    private var recovery = 0
    private val adaptive = mode == Mode.ADAPTIVE || mode == Mode.PRESSURE || mode == Mode.FEEDBACK

    fun beforeRender() {
        // A callback racing the drain must be able to schedule the next pass.
        if (mode == Mode.COALESCE || adaptive) pending.set(false)
    }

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
        private val timestamps = LongArray(32)
        private val targets = LongArray(32)
        private var cursor = 0
        private var active = true

        fun observe() {
            // This non-tunneled benchmark owns the listener. Codec render callbacks
            // are a proxy. SurfaceFlinger remains the independent presentation check.
            codec.setOnFrameRenderedListener({ _, presentationUs, renderedNs ->
                if (active) for (i in targets.indices) {
                    if (targets[i] == 0L || timestamps[i] != presentationUs) continue
                    matched++
                    val now = System.nanoTime()
                    val lag = renderedNs - targets[i]
                    val callbackLag = now - targets[i]
                    targets[i] = 0L
                    // Some codecs echo the requested timestamp even under load.
                    // A delayed callback can also indicate a busy playback thread.
                    if (lag > 8_333_333L) lateFrames++
                    if (callbackLag > 25_000_000L) delayedCallbacks++
                    if (mode == Mode.FEEDBACK && (lag > 8_333_333L || callbackLag > 25_000_000L)) {
                        recovery++
                        recoverUntilNs = now + 250_000_000L
                        lastTargetNs = 0L
                    }
                    break
                }
            }, Handler(checkNotNull(Looper.myLooper())))
        }

        override fun dequeueOutputBufferIndex(info: MediaCodec.BufferInfo): Int {
            val now = System.nanoTime()
            // Yield at most one drain pass after a slow handoff, with more than
            // two 60 Hz frame periods in reserve. Never sleep or hold a codec buffer.
            if (!yielded && now < blockedUntilNs && now >= recoverUntilNs && lastTargetNs - now > 34_000_000L) {
                yielded = true
                deferred++
                return MediaCodec.INFO_TRY_AGAIN_LATER
            }
            yielded = false
            return codec.dequeueOutputBufferIndex(info).also { if (it >= 0) pts.put(it, info.presentationTimeUs) }
        }

        override fun flush() {
            targets.fill(0L)
            pts.clear()
            pending.set(false)
            lastTargetNs = 0L
            blockedUntilNs = 0L
            recoverUntilNs = 0L
            yielded = false
            codec.flush()
        }

        override fun release() {
            active = false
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

        override fun releaseOutputBuffer(index: Int, renderTimeStampNs: Long) {
            val start = System.nanoTime()
            codec.releaseOutputBuffer(index, renderTimeStampNs)
            val end = System.nanoTime()
            val elapsed = end - start
            timestamps[cursor] = pts.get(index)
            targets[cursor] = renderTimeStampNs
            cursor = (cursor + 1) % targets.size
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
        "matched=$matched lateFrames=$lateFrames delayedCallbacks=$delayedCallbacks " +
        "slowReleases=$slowReleases deferred=$deferred recovery=$recovery"
}
