package com.github.andreyasadchy.xtra.ui.player

import androidx.test.filters.SdkSuppress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@SdkSuppress(minSdkVersion = 31)
class VideoPipelineProbeTest {
    @Test
    fun teardownCannotCompletePendingInputsOrExtendStageCounters() {
        val probe = VideoPipelineProbe()
        probe.queued(10, 1_000_000)
        probe.queued(20, 2_000_000)
        probe.output(10, 3_000_000)
        probe.submitted(4_000_000)
        val end = probe.stop()
        val report = probe.codecReport()
        assertTrue(report, report.contains("ptsMatched=1 unmatchedInputs=1 unmatchedOutputs=0"))
        assertTrue(report, report.contains("submitCount=1"))
        probe.output(20, end + 1)
        probe.queued(30, end + 2)
        probe.submitted(end + 3)
        assertEquals(report, probe.codecReport())
    }
}
