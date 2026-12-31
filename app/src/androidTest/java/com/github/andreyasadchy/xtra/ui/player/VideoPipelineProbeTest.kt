package com.github.andreyasadchy.xtra.ui.player

import androidx.test.filters.SdkSuppress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@SdkSuppress(minSdkVersion = 31)
class VideoPipelineProbeTest {
    @Test
    fun submissionGapKeepsFirstDequeueAndIgnoresStartupAndFlush() {
        val gaps = SubmissionGaps()
        gaps.submit(1)
        repeat(4) { gaps.submit(100_000_000L + it * 1_000_000L) }
        gaps.output(104_000_000)
        gaps.render(109_000_000)
        gaps.output(110_000_000)
        gaps.render(121_000_000)
        gaps.submit(124_000_000)
        gaps.reset()
        gaps.submit(999_000_000)
        assertTrue(gaps.report(), gaps.report().contains("steadyGapUs=21000 firstDequeueUs=1000 maxRenderIntervalUs=12000"))
    }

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
