package com.github.andreyasadchy.xtra.ui.player

import org.junit.Assert.assertTrue
import org.junit.Test

class CodecLatencyTest {
    @Test
    fun reorderedOutputsAreMatchedByTimestampAndFlushDiscardsOldInputs() {
        val probe = CodecLatency()
        probe.queue(100, 1_000_000)
        probe.queue(300, 2_000_000)
        probe.queue(200, 3_000_000)
        probe.dequeue(100, 4_000_000)
        probe.dequeue(200, 5_000_000)
        probe.clear()
        probe.dequeue(300, 8_000_000)
        val report = probe.report()
        assertTrue(report, report.contains("ptsMatched=2 unmatchedInputs=1 unmatchedOutputs=1"))
        assertTrue(report, report.contains("adapterP95Ms=3 adapterPeakUs=3000"))
    }

    @Test
    fun overflowAndCappedHistogramKeepTheUncappedPeak() {
        val probe = CodecLatency()
        repeat(65) { probe.queue(it.toLong(), 1_000_000) }
        probe.dequeue(0, 2_000_000)
        probe.dequeue(64, 900_000_000)
        val report = probe.report()
        assertTrue(report, report.contains("ptsMatched=1 unmatchedInputs=64 unmatchedOutputs=1"))
        assertTrue(report, report.contains("adapterP95Ms=500 adapterPeakUs=899000"))
    }
}
