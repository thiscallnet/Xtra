package com.github.andreyasadchy.xtra.ui.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveLoadRecoveryTest {
    private val error = PlaybackVideoDiagnosticsStore.LastLoadError("IOException", 503, "media", 7L, 500L)

    @Test
    fun olderParallelLoadCannotClearANewerFailure() {
        assertFalse(error.isRecoveredBy(8L, completedAtMs = 700L, durationMs = 300L))
        assertTrue(error.isRecoveredBy(8L, completedAtMs = 700L, durationMs = 200L))
    }

    @Test
    fun successAfterRetryClearsFailureEvenWhenLoadStartedBeforeIt() {
        assertTrue(error.isRecoveredBy(7L, completedAtMs = 700L, durationMs = 600L))
        assertFalse(error.isRecoveredBy(7L, completedAtMs = 499L, durationMs = 200L))
    }
}
