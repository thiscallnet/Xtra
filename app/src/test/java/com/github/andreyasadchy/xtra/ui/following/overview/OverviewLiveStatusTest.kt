package com.github.andreyasadchy.xtra.ui.following.overview

import com.github.andreyasadchy.xtra.db.StreamFeedState
import com.github.andreyasadchy.xtra.repository.streamfeed.StreamFeedFreshnessPolicy
import org.junit.Assert.assertEquals
import org.junit.Test

class OverviewLiveStatusTest {
    private val saved = StreamFeedState("following", lastSuccessAt = 100L, lastAttemptAt = 100L)
    private val expiry = 100L + StreamFeedFreshnessPolicy.LIVE_STREAM_SOFT_TTL_MS

    @Test
    fun expiresInPlaceAndRecoversAfterRefresh() {
        assertEquals(LiveStatus.CURRENT, liveStatus(saved, expiry - 1, true))
        assertEquals(LiveStatus.CACHED, liveStatus(saved, expiry, false))
        val checking = saved.copy(lastAttemptAt = expiry)
        assertEquals(LiveStatus.CHECKING, liveStatus(checking, expiry, true))
        assertEquals(LiveStatus.CACHED, liveStatus(checking, expiry, false))
        assertEquals(LiveStatus.CURRENT, liveStatus(checking.copy(lastSuccessAt = expiry), expiry, false))
    }

    @Test
    fun retriesFollowActualWorkEvenWithOldBackoffOrSlowRequests() {
        for (state in listOf(saved.copy(failureBackoffUntil = expiry), saved.copy(rateLimitUntil = expiry))) {
            val retry = state.copy(lastAttemptAt = expiry + 1)
            assertEquals(LiveStatus.CACHED, liveStatus(state, expiry, false))
            assertEquals(LiveStatus.CHECKING, liveStatus(retry, expiry + 1, true))
            assertEquals(LiveStatus.CHECKING, liveStatus(retry, expiry + 60_000, true))
            assertEquals(LiveStatus.CACHED, liveStatus(retry, expiry + 60_000, false))
        }
        assertEquals(LiveStatus.CACHED, liveStatus(null, expiry, false))
    }
}
