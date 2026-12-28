package com.github.andreyasadchy.xtra.ui.player

import android.media.MediaCodec
import android.os.SystemClock
import androidx.media3.common.util.ThrowingRunnable
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.CryptoInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import com.github.andreyasadchy.xtra.ui.player.VideoCodecTiming.Operation

/** Playback-thread wall time inside adapter calls. Async worker time is outside this measurement. */
internal class VideoCodecTiming {
    enum class Operation {
        CREATE, DEQUEUE_INPUT, GET_INPUT, QUEUE_INPUT, QUEUE_SECURE, DEQUEUE_OUTPUT, GET_OUTPUT,
        RELEASE_TIMED, RELEASE_RENDER, RELEASE_DISCARD, FLUSH, RELEASE_CODEC,
    }

    data class Summary(val operation: Operation, val calls: Int, val maxUs: Long, val slowestRenderTotalUs: Long)

    private class Counter {
        var calls = 0
        var maxNs = 0L
        var totalNs = 0L
    }

    private val current = Array(Operation.entries.size) { Counter() }
    private val window = Array(Operation.entries.size) { Counter() }
    private var slowestUs = -1L

    // Exclude preparation, stopped playback and any calls between renders.
    fun beginRender() {
        for (counter in current) {
            counter.calls = 0
            counter.maxNs = 0L
            counter.totalNs = 0L
        }
    }

    fun record(operation: Operation, durationNs: Long) {
        val counter = current[operation.ordinal]
        counter.calls++
        counter.maxNs = maxOf(counter.maxNs, durationNs)
        counter.totalNs += durationNs
    }

    fun endRender(durationUs: Long) {
        for (i in current.indices) {
            val counter = window[i]
            counter.calls += current[i].calls
            counter.maxNs = maxOf(counter.maxNs, current[i].maxNs)
            if (durationUs > slowestUs) counter.totalNs = current[i].totalNs
        }
        slowestUs = maxOf(slowestUs, durationUs)
    }

    fun drain(): List<Summary> {
        slowestUs = -1L
        return Operation.entries.mapNotNull { operation ->
            val counter = window[operation.ordinal]
            if (counter.calls == 0) return@mapNotNull null
            window[operation.ordinal] = Counter()
            Summary(operation, counter.calls, counter.maxNs / 1000, counter.totalNs / 1000)
        }
    }
}

@UnstableApi
internal fun VideoCodecTiming.wrap(factory: MediaCodecAdapter.Factory) = MediaCodecAdapter.Factory { config ->
    val adapter = measure(Operation.CREATE) { factory.createAdapter(config) }
    TimedVideoCodecAdapter(adapter, this)
}

private inline fun <T> VideoCodecTiming.measure(operation: Operation, call: () -> T): T {
    val startNs = SystemClock.elapsedRealtimeNanos()
    try {
        return call()
    } finally {
        record(operation, SystemClock.elapsedRealtimeNanos() - startNs)
    }
}

@UnstableApi
internal class TimedVideoCodecAdapter(
    private val adapter: MediaCodecAdapter,
    private val timing: VideoCodecTiming,
) : MediaCodecAdapter by adapter {
    // Preserve overrides of Java default methods, including async buffer notifications.
    override fun registerOnBufferAvailableListener(listener: MediaCodecAdapter.OnBufferAvailableListener) =
        adapter.registerOnBufferAvailableListener(listener)

    override fun <E : Exception> useBuffer(runnable: ThrowingRunnable<E>) = adapter.useBuffer(runnable)

    override fun dequeueInputBufferIndex() = timing.measure(Operation.DEQUEUE_INPUT) { adapter.dequeueInputBufferIndex() }

    override fun getInputBuffer(index: Int) = timing.measure(Operation.GET_INPUT) { adapter.getInputBuffer(index) }

    override fun queueInputBuffer(index: Int, offset: Int, size: Int, presentationTimeUs: Long, flags: Int) =
        timing.measure(Operation.QUEUE_INPUT) { adapter.queueInputBuffer(index, offset, size, presentationTimeUs, flags) }

    override fun queueSecureInputBuffer(index: Int, offset: Int, info: CryptoInfo, presentationTimeUs: Long, flags: Int) =
        timing.measure(Operation.QUEUE_SECURE) { adapter.queueSecureInputBuffer(index, offset, info, presentationTimeUs, flags) }

    override fun dequeueOutputBufferIndex(info: MediaCodec.BufferInfo) =
        timing.measure(Operation.DEQUEUE_OUTPUT) { adapter.dequeueOutputBufferIndex(info) }

    override fun getOutputBuffer(index: Int) = timing.measure(Operation.GET_OUTPUT) { adapter.getOutputBuffer(index) }

    override fun releaseOutputBuffer(index: Int, renderTimeStampNs: Long) =
        timing.measure(Operation.RELEASE_TIMED) { adapter.releaseOutputBuffer(index, renderTimeStampNs) }

    override fun releaseOutputBuffer(index: Int, render: Boolean) =
        timing.measure(if (render) Operation.RELEASE_RENDER else Operation.RELEASE_DISCARD) {
            adapter.releaseOutputBuffer(index, render)
        }

    override fun flush() = timing.measure(Operation.FLUSH) { adapter.flush() }

    override fun release() = timing.measure(Operation.RELEASE_CODEC) { adapter.release() }
}
