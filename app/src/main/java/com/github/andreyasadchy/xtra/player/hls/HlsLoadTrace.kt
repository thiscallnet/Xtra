package com.github.andreyasadchy.xtra.player.hls

import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.hls.HlsDataSourceFactory

/** One measurement per open, including retries. Only the loader thread touches it. */
internal class HlsLoadTiming(private val startNs: Long) {
    private var openNs = 0L
    private var lastEndNs = startNs
    private var readNs = 0L
    private var maxReadNs = 0L
    private var maxGapNs = 0L
    private var reads = 0
    private var bytes = 0L
    private var firstPayloadNs: Long? = null
    private var eof = false
    private var failed = false

    fun opened(endNs: Long, success: Boolean) {
        openNs = endNs - startNs
        lastEndNs = endNs
        failed = !success
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    fun read(beginNs: Long, endNs: Long, count: Int) {
        reads++
        maxGapNs = maxOf(maxGapNs, beginNs - lastEndNs)
        lastEndNs = endNs
        readNs += endNs - beginNs
        maxReadNs = maxOf(maxReadNs, endNs - beginNs)
        when {
            count > 0 -> {
                if (firstPayloadNs == null) firstPayloadNs = endNs - startNs
                bytes += count
            }
            count == C.RESULT_END_OF_INPUT -> eof = true
            count < 0 -> failed = true
        }
    }

    // Include work before the first read and after the last. Gaps include scheduling
    // delays and extraction. Reads include data source processing as well as I/O.
    fun summary(closeNs: Long, endNs: Long, closed: Boolean): String {
        val gapNs = closeNs - startNs - openNs - readNs
        return "bytes=$bytes totalMs=${(endNs - startNs).ms} openMs=${openNs.ms} readMs=${readNs.ms} " +
            "gapMs=${gapNs.ms} closeMs=${(endNs - closeNs).ms} maxReadMs=${maxReadNs.ms} " +
            "maxGapMs=${maxOf(maxGapNs, closeNs - lastEndNs).ms} firstPayloadMs=${firstPayloadNs?.ms ?: -1} " +
            "reads=$reads eof=$eof failed=${failed || !closed}"
    }
}

private val Long.ms get() = this / 1_000_000L

@UnstableApi
internal class HlsLoadTrace private constructor(
    private val source: DataSource,
    private val native: Boolean,
) : DataSource by source {
    private var timing: HlsLoadTiming? = null
    private var startCpuNs = 0L

    override fun getResponseHeaders(): Map<String, List<String>> = source.responseHeaders

    override fun open(dataSpec: DataSpec): Long {
        startCpuNs = Debug.threadCpuTimeNanos()
        val load = HlsLoadTiming(SystemClock.elapsedRealtimeNanos())
        timing = load
        var opened = false
        try {
            return source.open(dataSpec).also { opened = true }
        } finally {
            load.opened(SystemClock.elapsedRealtimeNanos(), opened)
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val begin = SystemClock.elapsedRealtimeNanos()
        var count = Int.MIN_VALUE
        try {
            count = source.read(buffer, offset, length)
            return count
        } finally {
            timing?.read(begin, SystemClock.elapsedRealtimeNanos(), count)
        }
    }

    override fun close() {
        val load = timing ?: return source.close()
        timing = null
        val begin = SystemClock.elapsedRealtimeNanos()
        var closed = false
        try {
            source.close()
            closed = true
        } finally {
            val end = SystemClock.elapsedRealtimeNanos()
            val cpu = Debug.threadCpuTimeNanos() - startCpuNs
            Log.i("PlaybackPerf", "hls_load t=${end.ms} native=$native cpuMs=${cpu.ms} ${load.summary(begin, end, closed)}")
        }
    }

    companion object {
        fun factory(upstream: HlsDataSourceFactory, native: Boolean) = HlsDataSourceFactory { type ->
            val source = upstream.createDataSource(type)
            if (type == C.DATA_TYPE_MEDIA) HlsLoadTrace(source, native) else source
        }
    }
}
