package com.github.andreyasadchy.xtra.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RenderIntervalProbeTest {
    @Test
    fun longestCompletedIntervalKeepsItsOwnCpuAndAudio() {
        val probe = RenderIntervals()
        probe.audio(100)
        probe.enter(1, 10, 4)
        probe.leave(11)
        probe.audio(5)
        probe.audio(12)
        probe.enter(50_000_001, 25, 30)
        probe.leave(50_000_101)
        probe.enter(50_000_201, 60, 33)
        val text = probe.report()
        assertTrue(text, text.contains("intervals=2 over50=1 peakNs=50000000 peakStartNs=1"))
        assertTrue(text, text.contains("videoNs=10 audioNs=17 otherNs=49999973 cpuNs=15 runnableNs=26"))
    }

    @Test
    fun longIntervalsExcludeSamplingFromVideoAndRejectPartialWaitCoverage() {
        val probe = RenderIntervals()
        probe.enter(1, 0, 20)
        probe.sampled(6)
        probe.leave(16)
        probe.audio(11)
        probe.enter(60_000_001, 7, 38)
        probe.sampled(60_000_004)
        probe.leave(60_000_009)
        probe.enter(110_000_001, 12, -1)
        probe.enter(110_000_002, 13, -1)
        val text = probe.report()
        assertTrue(text, text.contains("intervals=3 over50=2"))
        assertTrue(text, text.contains("videoNs=10 audioNs=11 otherNs=59999974"))
        assertTrue(text, text.contains("runnableNs=18 probeNs=5"))
        assertTrue(text, text.contains("longNs=110000000 longVideoNs=15 longAudioNs=11 longProbeNs=8"))
        assertTrue(text, text.contains("longCpuNs=12 longWaitNs=-1"))
    }

    @Test
    fun unavailableOrResetSchedulerCountersAreNotZeroWait() {
        for (start in listOf(-1L, 105L)) {
            val probe = RenderIntervals()
            probe.enter(10, 1, start)
            probe.enter(20, 2, 100)
            assertTrue(probe.report().contains("runnableNs=-1"))
        }
    }

    @Test
    fun boundedSchedulerReadRejectsTruncationAndOverflow() {
        fun parse(text: String) = RenderIntervalProbe.parseWait(text.toByteArray(), text.length)
        assertEquals(12345678901L, parse("900  12345678901 12\n"))
        for (text in listOf("", "900 11", "900 0 1", "12 x 2", "8 9223372036854775808 1")) {
            assertEquals(-1L, parse(text))
        }
    }
}
