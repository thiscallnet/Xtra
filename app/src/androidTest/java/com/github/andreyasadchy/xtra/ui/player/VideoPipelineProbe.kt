package com.github.andreyasadchy.xtra.ui.player

import android.net.Uri
import android.os.Debug
import android.os.Trace
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.hls.HlsExtractorFactory
import androidx.media3.exoplayer.hls.HlsMediaChunkExtractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ForwardingExtractorInput
import androidx.media3.extractor.TrackOutput
import com.github.andreyasadchy.xtra.player.hls.NativeTsExtractor

/** Single-rendition benchmark. Loader and playback counters have separate writers. */
internal class VideoPipelineProbe {
    private val reads = Gaps()
    private val samples = Gaps()
    private val inputs = Gaps()
    private val outputs = Gaps()
    private val releases = Gaps()
    private val steady = SubmissionGaps()
    private var bytes = 0L
    private var readWait = 0L
    private var loaderCpu = 0L
    private var nativeExtractors = 0
    private var starts = 0L
    private var singles = 0L
    private var merged = 0L
    private val latency = CodecLatency()
    @Volatile private var recording = true

    // Close admission before joining the live reader. Keep the loader and playback
    // threads independent, and only inspect their counters after player release.
    fun stop(): Long {
        recording = false
        return System.nanoTime()
    }

    private class Gaps {
        private var last = 0L
        private var longest = 0L
        private var peakStart = 0L
        var count = 0
            private set
        private var first = 0L

        fun next(now: Long) {
            if (count++ == 0) first = now
            else if (now - last > longest) {
                longest = now - last
                peakStart = last
            }
            last = now
        }

        fun report(key: String) = " ${key}Count=$count ${key}FirstNs=$first ${key}GapUs=${longest / 1000} ${key}GapStartNs=$peakStart"
    }

    fun observe(factory: HlsExtractorFactory) = object : HlsExtractorFactory by factory {
        override fun createExtractor(
            uri: Uri, format: Format, muxedCaptionFormats: List<Format>?, timestampAdjuster: TimestampAdjuster,
            responseHeaders: Map<String, List<String>>, sniffingExtractorInput: ExtractorInput, playerId: PlayerId,
        ): HlsMediaChunkExtractor {
            val ts = factory.createExtractor(
                uri, format, muxedCaptionFormats, timestampAdjuster, responseHeaders, sniffingExtractorInput, playerId,
            ) as? NativeTsExtractor ?: error("Pipeline benchmark requires native TS")
            if (recording) nativeExtractors++
            return object : HlsMediaChunkExtractor by ts {
                private var previous: ExtractorInput? = null
                private lateinit var observed: ExtractorInput

                override fun init(extractorOutput: ExtractorOutput) {
                    ts.init(object : ExtractorOutput by extractorOutput {
                        override fun track(id: Int, type: Int): TrackOutput {
                            val track = extractorOutput.track(id, type)
                            if (type != C.TRACK_TYPE_VIDEO) return track
                            return object : TrackOutput by track {
                                override fun sampleMetadata(
                                    timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?,
                                ) {
                                    track.sampleMetadata(timeUs, flags, size, offset, cryptoData)
                                    val now = System.nanoTime()
                                    if (recording) {
                                        samples.next(now)
                                        Trace.setCounter("Xtra.sampleUs", timeUs)
                                    }
                                }
                            }
                        }
                    })
                }

                override fun read(input: ExtractorInput): Boolean {
                    if (previous !== input) {
                        previous = input
                        observed = object : ForwardingExtractorInput(input) {
                            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                                val start = System.nanoTime()
                                Trace.beginSection("Xtra.tsRead")
                                try {
                                    val n = super.read(buffer, offset, length)
                                    val now = System.nanoTime()
                                    if (n > 0 && recording) {
                                        bytes += n
                                        reads.next(now)
                                        readWait = maxOf(readWait, now - start)
                                    }
                                    return n
                                } finally {
                                    Trace.endSection()
                                }
                            }
                        }
                    }
                    val before = Debug.threadCpuTimeNanos()
                    val priorStarts = ts.directStarts
                    val priorSingles = ts.directSingles
                    val priorMerged = ts.mergedPackets
                    Trace.beginSection("Xtra.tsExtract")
                    try {
                        return ts.read(observed)
                    } finally {
                        Trace.endSection()
                        val used = Debug.threadCpuTimeNanos() - before
                        if (recording) {
                            loaderCpu += used
                            starts += ts.directStarts - priorStarts
                            singles += ts.directSingles - priorSingles
                            merged += ts.mergedPackets - priorMerged
                        }
                    }
                }
            }
        }
    }

    fun queued(pts: Long, now: Long) {
        if (!recording) return
        inputs.next(now)
        latency.queue(pts, now)
        Trace.setCounter("Xtra.queueUs", pts)
    }

    fun output(pts: Long, now: Long) {
        if (!recording) return
        steady.output(now)
        outputs.next(now)
        latency.dequeue(pts, now)
        Trace.setCounter("Xtra.outputUs", pts)
    }

    fun render(now: Long) {
        if (recording) steady.render(now)
    }

    fun submitted(now: Long) {
        if (!recording) return
        releases.next(now)
        steady.submit(now)
    }

    fun reset() {
        latency.clear()
        steady.reset()
    }

    fun report(): String {
        check(nativeExtractors > 0 && merged > 0 && samples.count > 0 && latency.matched > 0) {
            "Unconfirmed native video path ts=$nativeExtractors merged=$merged samples=${samples.count} matched=${latency.matched}"
        }
        return " nativeTs=$nativeExtractors bytes=$bytes readPeakUs=${readWait / 1000} extractCpuUs=${loaderCpu / 1000}" +
            " merged=$merged directStarts=$starts singles=$singles" +
            reads.report("read") + samples.report("sample") + codecReport()
    }

    internal fun codecReport() =
        inputs.report("input") + outputs.report("output") + releases.report("submit") + latency.report() + steady.report()
}

/** Playback-thread observations between timed releases, excluding startup and flush boundaries.
 * A dequeue can precede a drop. This does not identify a particular buffer or hardware-ready time.
 */
internal class SubmissionGaps {
    private var submitted = 0
    private var last = 0L
    private var firstOutput = 0L
    private var lastRender = 0L
    private var renderGap = 0L
    private var worst = 0L
    private var start = 0L
    private var untilOutput = -1L
    private var betweenCalls = 0L

    fun render(now: Long) {
        if (submitted < 5) return
        renderGap = maxOf(renderGap, now - lastRender)
        lastRender = now
    }

    fun output(now: Long) {
        if (firstOutput == 0L) firstOutput = now
    }

    fun submit(now: Long) {
        if (submitted >= 5 && now - last > worst) {
            worst = now - last
            start = last
            untilOutput = if (firstOutput == 0L) -1L else (firstOutput - last) / 1000
            betweenCalls = maxOf(renderGap, now - lastRender)
        }
        submitted++
        firstOutput = 0L
        last = now
        lastRender = now
        renderGap = 0L
    }

    fun reset() {
        submitted = 0
        firstOutput = 0L
    }

    fun report() = " steadyStartNs=$start steadyGapUs=${worst / 1000} firstDequeueUs=$untilOutput" +
        " maxRenderIntervalUs=${betweenCalls / 1000}"
}

/** Adapter input submission to output dequeue, including async queue and renderer scheduling.
 * Match reordered frames by PTS. Bound memory and report lost matches on flush or overflow.
 */
internal class CodecLatency {
    private val pts = LongArray(64)
    private val starts = LongArray(64)
    private val histogram = IntArray(501)
    private var cursor = 0
    private var peak = 0L
    private var queued = 0
    var matched = 0
        private set
    private var missing = 0

    fun queue(timeUs: Long, now: Long) {
        queued++
        pts[cursor] = timeUs
        starts[cursor] = now
        cursor = (cursor + 1) % starts.size
    }

    fun dequeue(timeUs: Long, now: Long) {
        // The next overwrite slot is also the oldest possible retained input.
        // Consume equal timestamps FIFO, even across the end of the array.
        for (offset in starts.indices) {
            val i = (cursor + offset) % starts.size
            val start = starts[i]
            if (start == 0L || pts[i] != timeUs) continue
            val elapsed = now - start
            starts[i] = 0L
            peak = maxOf(peak, elapsed)
            histogram[minOf(elapsed / 1_000_000L, histogram.lastIndex.toLong()).toInt()]++
            matched++
            return
        }
        missing++
    }

    fun clear() = starts.fill(0L)

    fun report(): String {
        var seen = 0
        val p95 = if (matched == 0) -1 else histogram.indexOfFirst {
            seen += it
            seen * 100 >= 95 * matched
        }
        return " ptsMatched=$matched unmatchedInputs=${queued - matched} unmatchedOutputs=$missing" +
            " adapterP95Ms=$p95 adapterPeakUs=${peak / 1000}"
    }
}
