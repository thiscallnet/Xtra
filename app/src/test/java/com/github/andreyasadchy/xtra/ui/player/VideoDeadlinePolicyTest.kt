package com.github.andreyasadchy.xtra.ui.player

import org.junit.Assert.assertEquals
import org.junit.Test

class VideoDeadlinePolicyTest {
    @Test fun neverPostponesAnEarlierRequestOrChangesStoppedScheduling() {
        for (request in listOf(0L, 1L, 10_000L, 16_667L, 20_000L, 33_333L, 1_000_000L)) {
            for (policy in VideoDeadlinePolicy.entries) {
                assertEquals(request, policy.intervalUs(request, started = false))
                val expected = if (policy == VideoDeadlinePolicy.BOUNDED && request > 20_000L) 20_000L else request
                assertEquals(expected, policy.intervalUs(request, started = true))
            }
        }
    }
}
