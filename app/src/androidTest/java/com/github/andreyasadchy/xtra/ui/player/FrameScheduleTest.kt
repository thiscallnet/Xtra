package com.github.andreyasadchy.xtra.ui.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameScheduleTest {
    @Test
    fun duplicateInputDoesNotExtendWindowAndRenderRearmsIt() {
        val burst = InputBurst()
        assertTrue(burst.forward(1))
        assertFalse(burst.forward(1_999_999))
        assertTrue(burst.forward(2_000_001))
        burst.clear()
        assertTrue(burst.forward(2_000_002))
    }

    @Test
    fun onlyYieldOnceWithEnoughLeadAndConsistentCadence() {
        val lead = SurfaceLead()
        fun submit(target: Long, ahead: Long = 40L) {
            lead.submit(target * 1_000_000, (target - ahead) * 1_000_000)
        }
        submit(100)
        submit(117)
        assertFalse(lead.yieldOnce(78_000_000))
        submit(134)
        assertTrue(lead.yieldOnce(95_000_000))
        assertFalse(lead.yieldOnce(95_000_001))
        submit(151, 24)
        assertFalse(lead.yieldOnce(127_000_000))
        submit(184)
        submit(217)
        assertFalse(lead.yieldOnce(178_000_000))
        submit(250, 60)
        assertTrue(lead.yieldOnce(191_000_000))
        submit(283, 60)
        lead.clear()
        assertFalse(lead.yieldOnce(224_000_000))
    }
}
