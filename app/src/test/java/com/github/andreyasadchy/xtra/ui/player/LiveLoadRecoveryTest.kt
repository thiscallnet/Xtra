package com.github.andreyasadchy.xtra.ui.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveLoadRecoveryTest {
    private val error = PlaybackVideoDiagnosticsStore.LastLoadError("IOException", 503, "media", 7L, 500L)

    @Test
    fun onlyMatchingRecoveryRestoresTheHealthyLoadFastPath() {
        val diagnostics = PlaybackVideoDiagnosticsStore()
        assertFalse(diagnostics.hasLoadError())
        diagnostics.recordLoadError("IOException", 503, "media", 7L, 500L)
        assertTrue(diagnostics.hasLoadError())
        diagnostics.clearLoadError("manifest", 9L, 700L, 100L)
        diagnostics.clearLoadError("media", 8L, 700L, 300L)
        assertTrue(diagnostics.hasLoadError())
        diagnostics.clearLoadError("media", 7L, 700L, 600L)
        assertFalse(diagnostics.hasLoadError())
    }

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
