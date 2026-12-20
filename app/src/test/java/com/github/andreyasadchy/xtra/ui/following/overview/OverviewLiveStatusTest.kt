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
        assertEquals(LiveStatus.CURRENT, liveStatus(saved, expiry - 1))
        assertEquals(LiveStatus.CACHED, liveStatus(saved, expiry))
        val checking = saved.copy(lastAttemptAt = expiry)
        assertEquals(LiveStatus.CHECKING, liveStatus(checking, expiry))
        assertEquals(LiveStatus.CACHED, liveStatus(checking, expiry + StreamFeedFreshnessPolicy.AUTO_REFRESH_DEBOUNCE_MS))
        assertEquals(LiveStatus.CURRENT, liveStatus(checking.copy(lastSuccessAt = expiry), expiry))
    }

    @Test
    fun staleFailuresAndRateLimitsDoNotClaimToBeLive() {
        val attempted = saved.copy(lastAttemptAt = expiry)
        assertEquals(LiveStatus.CACHED, liveStatus(attempted.copy(failureBackoffUntil = expiry + 1), expiry))
        assertEquals(LiveStatus.CACHED, liveStatus(attempted.copy(rateLimitUntil = expiry + 1), expiry))
        assertEquals(LiveStatus.CACHED, liveStatus(null, expiry))
    }
}
