package com.github.andreyasadchy.xtra.ui.following.streams

import com.github.andreyasadchy.xtra.db.StreamFeedState
import org.junit.Assert.assertEquals
import org.junit.Test

class FollowedStatusTest {
    @Test
    fun appliedOrderSurvivesResumeAndRefreshUntilAccountOrDefaultChanges() {
        val applied = FollowedSelection(null, "recommended").applySort("viewers", "recommended")
        assertEquals(applied, applied.sync(null, "recommended").sync(null, "recommended"))
        assertEquals("recommended", applied.sync("new", "recommended").sort)
        assertEquals("newest", applied.sync(null, "newest").sort)
        assertEquals("viewers", applied.sync(null, "viewers").sync(null, "viewers").sort)
    }

    @Test
    fun applyingAfterSavingANewDefaultKeepsTheTemporaryChoice() {
        val saved = FollowedSelection(null, "recommended").applySort("newest", "newest")
        val temporary = saved.applySort("viewers", "newest")
        assertEquals("viewers", temporary.sync(null, "newest").sort)
        assertEquals("newest", temporary.sync("anotherAccount", "newest").sort)
    }

    @Test
    fun distinguishesEmptyLoadingAndFailureWithoutDiscardingRows() {
        val ready = StreamFeedState("feed", lastSuccessAt = 1)
        val failed = ready.copy(failureBackoffUntil = 100)
        assertEquals(FollowedStatus.LOADING, followedStatus(false, null, false, true))
        assertEquals(FollowedStatus.LOADING, followedStatus(false, failed, true, true))
        assertEquals(FollowedStatus.NO_FOLLOWS, followedStatus(false, ready, false, false))
        assertEquals(FollowedStatus.NONE_LIVE, followedStatus(false, ready, false, true))
        assertEquals(FollowedStatus.FAILED, followedStatus(false, failed, false, true))
        assertEquals(FollowedStatus.CACHED, followedStatus(true, failed, false, true))
        assertEquals(FollowedStatus.LIVE, followedStatus(true, ready, false, true))
        assertEquals(FollowedStatus.FAILED, followedStatus(false, ready.copy(rateLimitUntil = 100), false, true))
    }
}
