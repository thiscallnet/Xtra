package com.github.andreyasadchy.xtra.repository.preload

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamPreloadPolicyGateTest {
    @Test
    fun stationaryCardsReconcileOnLossAndRecoveryButNotRepeatedCapabilities() {
        val gate = StreamPreloadPolicyGate()
        assertTrue(gate.shouldReconcile(eligible = true, policyChangeOnly = false))
        assertFalse(gate.shouldReconcile(eligible = true, policyChangeOnly = true))
        assertTrue(gate.shouldReconcile(eligible = false, policyChangeOnly = true))
        assertFalse(gate.shouldReconcile(eligible = false, policyChangeOnly = true))
        assertTrue(gate.shouldReconcile(eligible = true, policyChangeOnly = true))
    }

    @Test
    fun returningToBrowsingMustRestoreWorkEvenIfStillEligible() {
        val gate = StreamPreloadPolicyGate()
        assertTrue(gate.shouldReconcile(eligible = true, policyChangeOnly = false))
        // Minimized playback ends and the retained viewport needs a fresh ranking.
        assertTrue(gate.shouldReconcile(eligible = true, policyChangeOnly = false))
        assertFalse(gate.shouldReconcile(eligible = true, policyChangeOnly = true))
    }
}
