package com.github.andreyasadchy.xtra.util

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Test

class LivePriorityCatchUpPolicyTest {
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
