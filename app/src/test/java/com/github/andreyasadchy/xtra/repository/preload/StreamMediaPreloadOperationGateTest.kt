package com.github.andreyasadchy.xtra.repository.preload

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamMediaPreloadOperationGateTest {
    @Test
    fun playbackEntryInvalidatesStaleReconcileButAllowsTheSelectedClear() {
        val gate = StreamMediaPreloadOperationGate()
        val staleResolverEpoch = gate.begin()
        gate.invalidate() // onPlaybackEntered()
        val selectedClearEpoch = gate.begin()
        var selectedClearApplied = false

        assertFalse(gate.runIfCurrent(staleResolverEpoch) { error("stale reconcile applied") })
        assertTrue(gate.runIfCurrent(selectedClearEpoch) { selectedClearApplied = true })
        assertTrue(selectedClearApplied)
    }
}
