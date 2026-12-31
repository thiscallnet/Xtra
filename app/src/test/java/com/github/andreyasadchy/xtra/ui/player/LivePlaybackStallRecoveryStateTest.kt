package com.github.andreyasadchy.xtra.ui.player

import androidx.media3.common.PlaybackException
import com.github.andreyasadchy.xtra.model.VideoQuality
import com.github.andreyasadchy.xtra.repository.preload.StreamPreloadPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class LivePlaybackStallRecoveryStateTest {
    @Test
    fun terminalProxyFailuresAdvanceInOrderAndExhaustWithoutWrapping() {
        val urls = StreamPreloadPolicy.customStreamProxyUrls("a\na\nb\nc", "fixture")
        for (error in listOf(
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
        )) {
            val advance = isProxySourceFailure(error)
            assertEquals(1, recoveryProxyIndex(urls, 0, true, advance))
            assertEquals(2, recoveryProxyIndex(urls, 1, true, advance))
            assertNull(recoveryProxyIndex(urls, 2, true, advance))
            assertNull(recoveryProxyIndex(urls, 0, false, advance))
        }
        assertEquals(1, recoveryProxyIndex(urls, 1, true, isProxySourceFailure(PlaybackException.ERROR_CODE_DECODING_FAILED)))
        assertNull(recoveryProxyIndex(emptyList(), 0, true, true))
    }

    @Test
    fun resumeSeekRearmsStallTimeoutWithoutAnotherBufferingTransition() {
        val state = LivePlaybackStallRecoveryState(stallTimeoutMs = 30_000L)
        val generation = state.currentGeneration()
        assertEquals(1, state.claimErrorRecovery())
        state.finishRecoveryAttempt(sourceStarted = false) // Seek cancels the pending retry.
        state.onBufferingChanged(generation, true, 101L) // Controller is still buffering.
        state.onBufferingChanged(generation, true, 500L) // Session sync must not extend it.
        assertNull(state.claimStalledRecovery(generation, 30_100L))
        assertEquals(2, state.claimStalledRecovery(generation, 30_101L))
        assertNull(state.claimStalledRecovery(generation, 60_101L))
    }

    @Test
    fun startupAndPostStartBufferingRecoverAfterTimeout() {
        val state = LivePlaybackStallRecoveryState(stallTimeoutMs = 30_000L)
        var generation = state.currentGeneration()

        state.onBufferingChanged(generation, isBuffering = true, nowMs = 0L)
        assertNull(state.claimStalledRecovery(generation, nowMs = 29_999L))
        assertEquals(1, state.claimStalledRecovery(generation, nowMs = 30_000L))

        generation = state.beginRecoveryGeneration()
        state.finishRecoveryAttempt(sourceStarted = true)
        state.onPlaybackStarted(generation)
        state.onBufferingChanged(generation, isBuffering = true, nowMs = 40_000L)
        assertNull(state.claimStalledRecovery(generation, nowMs = 69_999L))
        assertEquals(2, state.claimStalledRecovery(generation, nowMs = 70_000L))
        assertNull(state.claimStalledRecovery(generation, nowMs = 80_000L))
    }

    @Test
    fun userGenerationInvalidatesOldTimeoutAndResetsBudget() {
        val state = LivePlaybackStallRecoveryState(stallTimeoutMs = 1L)
        val staleGeneration = state.currentGeneration()
        state.onPlaybackStarted(staleGeneration)
        state.onBufferingChanged(staleGeneration, isBuffering = true, nowMs = 0L)
        val currentGeneration = state.beginUserGeneration()

        assertFalse(state.onBufferingChanged(staleGeneration, isBuffering = true, nowMs = 1L))
        assertNull(state.claimStalledRecovery(staleGeneration, nowMs = 2L))
        assertNull(state.claimStalledRecovery(currentGeneration, nowMs = 2L))
    }

    @Test
    fun duplicateRecoveryEventsDoNotConsumeBudgetWhileRecoveryIsPending() {
        val state = LivePlaybackStallRecoveryState()

        assertEquals(1, state.claimErrorRecovery())
        assertNull(state.claimErrorRecovery())
        assertNull(state.claimErrorRecovery(recoveryPending = true))
        assertNull(state.claimErrorRecovery(recoveryPending = true))
        assertEquals(1, state.recoveryAttempts())

        val generation = state.beginRecoveryGeneration()
        state.onPlaybackStarted(generation)
        assertEquals(2, state.claimErrorRecovery())
        assertEquals(2, state.recoveryAttempts())
    }

    @Test
    fun endedRecoveryBudgetSurvivesPlaybackAndResetsAfterStablePlayback() {
        val state = LivePlaybackStallRecoveryState()
        var generation = state.currentGeneration()

        state.onPlaybackStarted(generation, nowMs = 0L)
        assertEquals(1, state.claimEndedRecovery(generation, nowMs = 28_000L))

        generation = state.beginRecoveryGeneration()
        state.onPlaybackStarted(generation, nowMs = 30_000L)
        assertEquals(2, state.claimEndedRecovery(generation, nowMs = 58_000L))

        generation = state.beginRecoveryGeneration()
        state.onPlaybackStarted(generation, nowMs = 60_000L)
        assertEquals(3, state.claimEndedRecovery(generation, nowMs = 88_000L))
        assertEquals(3, state.endedRecoveryAttempts())

        generation = state.beginRecoveryGeneration()
        state.onPlaybackStarted(generation, nowMs = 90_000L)
        assertEquals(1, state.claimEndedRecovery(generation, nowMs = 210_000L))
        assertEquals(1, state.endedRecoveryAttempts())
    }

    @Test
    fun strictQualityRestoreDoesNotChooseNearbyRendition() {
        val identity = SourceSwitchQualityIdentity("1080p60", "avc1", 6_000_000)
        val qualities = listOf(
            VideoQuality("720p60", "avc1", 4_500_000, "720.m3u8"),
            VideoQuality("1080p60", "avc1", 6_000_000, "1080.m3u8"),
        )

        assertEquals("1080.m3u8", identity.resolveExact(qualities)?.url)
        assertNull(identity.resolveExact(qualities - qualities.last()))
    }
}
