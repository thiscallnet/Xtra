package com.github.andreyasadchy.xtra.repository.preload

import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectedUrlTest {
    @Test
    fun matchingUrlCannotSuppressMasterForUnreadyOrExpiredPreload() {
        val entry = MediaPreloadPlanEntry("alice", "url", rank = 0, samplesLoadedAtMs = 100L)
        fun usable(age: Long, achieved: Boolean) = StreamMediaPreloadHandoff.isUsable(
            entry, "alice", "url", configurationMatches = true, nowMs = 100L + age, stageAchieved = achieved,
        )
        val limit = StreamMediaPreloadHandoff.MAX_PRELOADED_HANDOFF_AGE_MS
        assertFalse(usable(0, false))
        assertTrue(usable(limit, true))
        assertFalse(usable(limit + 1, true))
    }

    @Test
    fun aWarmMasterWaitsForInflationAndDoesNotRestartOnViewRecreation() {
        val master = StreamPreloadCoordinator.SelectedMasterStart()
        var requests = 0
        master.whenInflated { requests++ }
        assertEquals(0, requests)
        master.onInflated()
        master.onInflated()
        assertEquals(1, requests)
    }

    @Test
    fun aLateUrlCanStartImmediatelyAfterInflation() {
        val master = StreamPreloadCoordinator.SelectedMasterStart()
        var requests = 0
        master.onInflated()
        master.whenInflated { requests++ }
        assertEquals(1, requests)
    }

    @Test
    fun miniPlayerOnlyResolvesOneOtherClearlyVisibleStream() {
        val current = StreamPreloadCandidate("1", "Alice", 1f, 1f)
        val next = StreamPreloadCandidate("2", "bob", 1f, 0.9f)
        val another = StreamPreloadCandidate("3", "carol", 1f, 0.8f)
        val cards = listOf(current, another, next)
        assertEquals(listOf(current, next), StreamPreloadPolicy.urlCandidates(cards, null))
        assertEquals(listOf(next), StreamPreloadPolicy.urlCandidates(cards, "alice"))
        assertTrue(StreamPreloadPolicy.urlCandidates(listOf(current, next.copy(visibleFraction = 0.1f)), "alice").isEmpty())
    }

    @Test
    fun onlyCurrentSelectionWithUnchangedPlaybackConfigurationCanConsumeRequest() {
        val request = StreamPreloadCoordinator.SelectedUrl("alice", "config", 1L, CompletableDeferred())
        assertTrue(request.matches("alice", "config", StreamPreloadPolicy.URL_TTL_MS))
        assertFalse(request.matches("bob", "config", 1L))
        assertFalse(request.matches("alice", "changed", 1L))
        assertFalse(request.matches("alice", "config", 1L + StreamPreloadPolicy.URL_TTL_MS))
    }
}
