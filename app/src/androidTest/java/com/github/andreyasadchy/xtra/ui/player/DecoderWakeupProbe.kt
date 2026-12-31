package com.github.andreyasadchy.xtra.ui.player

import android.media.MediaCodec
import android.os.Build
import android.os.Debug
import android.os.Trace
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ThrowingRunnable
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.LongSupplier

/** Playback-thread state, with atomic counters and a pending input signal shared with callbacks. */
internal class DecoderWakeupProbe(
    private val gate: Boolean,
    private val pipeline: VideoPipelineProbe? = null,
    private val schedule: FrameSchedule? = null,
    private val clock: LongSupplier = LongSupplier(System::nanoTime),
) {
    private val audio = AtomicInteger()
    private val video = AtomicInteger()
    private val burst = if (schedule == FrameSchedule.INPUT) InputBurst() else null
    private val combined = AtomicInteger()
    private var yields = 0
    private var fifthReleaseNs = 0L
    fun beforeRender() = burst?.clear()
    private var videoInstances = 0
    private var audioInstances = 0
    private val replaced get() = videoInstances > 1 || audioInstances > 1
    private var hardware = true
    private var videoRegistered: Boolean? = null
    private var audioRegistered: Boolean? = null
    private var polls = 0
    private var empty = 0
    private var eligible = 0
    private var avoided = 0
    private var unexpectedReady = 0
    private var releases = 0
    private var firstReleaseNs = 0L
    private var secondReleaseNs = 0L
    private var firstTargetNs = 0L
    private var secondTargetNs = 0L
    private var wallNs = 0L
    private var cpuNs = 0L
    private var peakNs = 0L
    private var peakCpuNs = 0L
    private var peakStartNs = 0L
    private var crossedTarget = 0

    fun wrap(factory: MediaCodecAdapter.Factory) = MediaCodecAdapter.Factory { config ->
        val codec = factory.createAdapter(config)
        when {
            MimeTypes.isVideo(config.format.sampleMimeType) -> {
                hardware = hardware && config.codecInfo.hardwareAccelerated && !config.codecInfo.softwareOnly
                ObservedCodec(codec, true)
            }
            MimeTypes.isAudio(config.format.sampleMimeType) -> ObservedCodec(codec, false)
            else -> codec
        }
    }

    internal inner class ObservedCodec(
        private val codec: MediaCodecAdapter,
        private val isVideo: Boolean,
    ) : MediaCodecAdapter by codec {
        private val events = if (isVideo) video else audio
        private val retry = InputRetry()
        private val lead = if (isVideo && schedule == FrameSchedule.LEAD) SurfaceLead() else null

        init {
            if (isVideo) {
                pipeline?.reset()
                videoInstances++
                videoRegistered = null
            } else {
                audioInstances++
                audioRegistered = null
            }
        }

        override fun <E : Exception> useBuffer(runnable: ThrowingRunnable<E>) = codec.useBuffer(runnable)

        override fun registerOnBufferAvailableListener(listener: MediaCodecAdapter.OnBufferAvailableListener): Boolean {
            val registered = codec.registerOnBufferAvailableListener(object : MediaCodecAdapter.OnBufferAvailableListener {
                override fun onInputBufferAvailable() {
                    events.incrementAndGet()
                    if (isVideo && burst != null && !burst.forward(clock.asLong)) {
                        combined.incrementAndGet()
                        return
                    }
                    listener.onInputBufferAvailable()
                }

                override fun onOutputBufferAvailable() {
                    events.incrementAndGet()
                    listener.onOutputBufferAvailable()
                }
            })
            if (isVideo) videoRegistered = registered else audioRegistered = registered
            return registered
        }

        override fun dequeueInputBufferIndex(): Int {
            if (!isVideo) return codec.dequeueInputBufferIndex()
            // Snapshot before dequeue so a notification racing a failed poll allows a retry.
            val now = clock.asLong
            val audioCount = audio.get()
            val videoCount = video.get()
            val candidate = !replaced && videoRegistered == true && audioRegistered == true &&
                retry.audioOnly(now, audioCount, videoCount)
            if (candidate) {
                eligible++
                if (gate) {
                    avoided++
                    return MediaCodec.INFO_TRY_AGAIN_LATER
                }
            }
            polls++
            val index = codec.dequeueInputBufferIndex()
            if (index == MediaCodec.INFO_TRY_AGAIN_LATER) {
                empty++
                retry.recordEmpty(now, audioCount, videoCount)
            } else {
                if (candidate && index >= 0) unexpectedReady++
                retry.clear()
            }
            return index
        }

        override fun queueInputBuffer(index: Int, offset: Int, size: Int, presentationTimeUs: Long, flags: Int) {
            if (isVideo && pipeline != null && size > 0 && flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                pipeline.queued(presentationTimeUs, clock.asLong)
            }
            codec.queueInputBuffer(index, offset, size, presentationTimeUs, flags)
        }

        override fun dequeueOutputBufferIndex(info: MediaCodec.BufferInfo): Int {
            if (lead != null && !replaced && videoRegistered == true && lead.yieldOnce(clock.asLong)) {
                yields++
                return MediaCodec.INFO_TRY_AGAIN_LATER
            }
            val index = codec.dequeueOutputBufferIndex(info)
            if (isVideo && pipeline != null && index >= 0 && info.size > 0) {
                pipeline.output(info.presentationTimeUs, clock.asLong)
            }
            return index
        }

        override fun flush() {
            lead?.clear()
            if (isVideo) burst?.clear()
            if (isVideo) pipeline?.reset()
            retry.clear()
            codec.flush()
        }

        override fun releaseOutputBuffer(index: Int, renderTimeStampNs: Long) {
            if (!isVideo) return codec.releaseOutputBuffer(index, renderTimeStampNs)
            Trace.beginSection("Xtra.videoRelease")
            try {
                val cpu = Debug.threadCpuTimeNanos()
                val start = System.nanoTime()
                pipeline?.submitted(start)
                codec.releaseOutputBuffer(index, renderTimeStampNs)
                val end = System.nanoTime()
                val used = Debug.threadCpuTimeNanos() - cpu
                lead?.submit(renderTimeStampNs, end)
                val elapsed = end - start
                // Codec submission times and requested presentation times are distinct from
                // actual presentation. Correlate with SurfaceFlinger on the monotonic clock.
                when (releases) {
                    4 -> fifthReleaseNs = start
                    0 -> {
                        firstReleaseNs = start
                        firstTargetNs = renderTimeStampNs
                    }
                    1 -> {
                        secondReleaseNs = start
                        secondTargetNs = renderTimeStampNs
                    }
                }
                releases++
                wallNs += elapsed
                cpuNs += used
                if (elapsed > peakNs) {
                    peakNs = elapsed
                    peakCpuNs = used
                    peakStartNs = start
                }
                if (start <= renderTimeStampNs && end > renderTimeStampNs) crossedTarget++
            } finally {
                Trace.endSection()
            }
        }
    }

    // A replacement mixes counters from distinct adapters, even when both accept callbacks.
    internal fun callbackStatus(expectVideoCallbacks: Boolean) = when {
        replaced -> "adapterReplaced"
        videoRegistered == null || audioRegistered == null -> "unconfirmed"
        audioRegistered != true || videoRegistered != expectVideoCallbacks -> "unexpected"
        else -> "matched"
    }

    internal fun retryStatus() = when {
        replaced -> "adapterReplaced"
        videoRegistered != true || audioRegistered != true -> "callbacksUnavailable"
        eligible == 0 -> "noOpportunities"
        gate -> "guarded"
        else -> "control"
    }

    // Read after player.release(). A wall/CPU gap includes descheduling and blocking.
    fun report(requireHardware: Boolean, expectVideoCallbacks: Boolean): String {
        val emulator = Build.HARDWARE == "goldfish" || Build.HARDWARE == "ranchu"
        check(videoInstances > 0 && releases > 0) { "No timed video releases observed" }
        check(!requireHardware || (hardware && !emulator)) { "Physical hardware decoder required" }
        return " gate=$gate retryStatus=${retryStatus()} hardware=$hardware emulator=$emulator videoInstances=$videoInstances " +
            "audioInstances=$audioInstances callbackStatus=${callbackStatus(expectVideoCallbacks)} " +
            "videoRegistered=$videoRegistered audioRegistered=$audioRegistered audioEvents=$audio videoEvents=$video " +
            "polls=$polls empty=$empty eligible=$eligible avoided=$avoided unexpectedReady=$unexpectedReady " +
            "timed=$releases releaseUs=${wallNs / 1000} releaseCpuUs=${cpuNs / 1000} crossedTarget=$crossedTarget " +
            "firstReleaseNs=$firstReleaseNs secondReleaseNs=$secondReleaseNs " +
            "firstTargetNs=$firstTargetNs secondTargetNs=$secondTargetNs " +
            "peakUs=${peakNs / 1000} peakCpuUs=${peakCpuNs / 1000} peakStartNs=$peakStartNs" +
            (schedule?.let { " schedule=$it fifthReleaseNs=$fifthReleaseNs leadYields=$yields inputCombined=$combined" } ?: "")
    }
}

/** Never extend the retry window on a synthetic miss. Audio activity alone is not a video signal. */
internal class InputRetry {
    private var valid = false
    private var startNs = 0L
    private var audio = 0
    private var video = 0

    fun recordEmpty(nowNs: Long, audioCount: Int, videoCount: Int) {
        valid = true
        startNs = nowNs
        audio = audioCount
        video = videoCount
    }

    fun clear() { valid = false }

    fun audioOnly(nowNs: Long, audioCount: Int, videoCount: Int): Boolean =
        valid && audioCount != audio && videoCount == video && nowNs - startNs in 0L until 5_000_000L
}
