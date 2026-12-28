package com.github.andreyasadchy.xtra.util

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Test

class LivePriorityCatchUpPolicyTest {
    @Test
    fun waitForResumeSeekThenRequireMeaningfulProgress() {
        val policy = LivePriorityCatchUpPolicy
        fun eligible(since: Long?, now: Long, jump: Long) =
            policy.settled(since, now) && policy.canAdvance(43_061, 43_061 + jump, policy.MINIMUM_PROGRESS_MS)
        assertEquals(false, eligible(null, 10_000, 4_000))
        assertEquals(false, eligible(10_000, 10_012, 3_099))
        assertEquals(false, eligible(10_000, 10_999, 4_000))
        assertEquals(false, eligible(10_000, 11_000, 2_818))
        assertEquals(true, eligible(10_000, 11_000, 3_000))
        assertEquals(false, eligible(10_000, 11_000, 0))
        assertEquals(false, policy.canAdvance(43_061, C.TIME_UNSET, policy.MINIMUM_PROGRESS_MS))
        assertEquals(true, policy.canAdvance(43_061, 43_062))
    }

    @Test
    fun stalePlaylistWaitsForForwardDestinationDespiteHighLiveOffset() {
        val policy = LivePriorityCatchUpPolicy
        val liveOffsetMs = 12_000L
        val destinations = listOf(C.TIME_UNSET, 8_000L, 10_000L, 14_000L)
        val eligible = destinations.filter { destination ->
            liveOffsetMs > policy.thresholdMs(2_000L) && policy.canAdvance(10_000L, destination)
        }
        assertEquals(listOf(14_000L), eligible)
    }
}
