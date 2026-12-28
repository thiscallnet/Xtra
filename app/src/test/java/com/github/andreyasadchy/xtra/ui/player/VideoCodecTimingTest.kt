package com.github.andreyasadchy.xtra.ui.player

import com.github.andreyasadchy.xtra.ui.player.VideoCodecTiming.Operation
import com.github.andreyasadchy.xtra.ui.player.VideoCodecTiming.Summary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoCodecTimingTest {
    @Test
    fun reportsWindowPeaksAndOnlyTheSlowestRenderBreakdown() {
        val timing = VideoCodecTiming()
        timing.record(Operation.CREATE, 100_000)
        timing.beginRender()
        timing.record(Operation.DEQUEUE_OUTPUT, 9_000)
        timing.record(Operation.RELEASE_DISCARD, 2_000)
        timing.endRender(12)
        timing.beginRender()
        timing.record(Operation.DEQUEUE_OUTPUT, 2_500)
        timing.record(Operation.DEQUEUE_OUTPUT, 1_500)
        timing.record(Operation.RELEASE_TIMED, 16_000)
        timing.endRender(21)
        timing.beginRender()
        timing.record(Operation.RELEASE_TIMED, 1_000)
        timing.endRender(3)
        assertEquals(
            listOf(
                Summary(Operation.DEQUEUE_OUTPUT, 3, 9, 4),
                Summary(Operation.RELEASE_TIMED, 2, 16, 16),
                Summary(Operation.RELEASE_DISCARD, 1, 2, 0),
            ),
            timing.drain(),
        )
        assertTrue(timing.drain().isEmpty())
        timing.beginRender()
        timing.record(Operation.QUEUE_INPUT, 2_000)
        timing.endRender(4)
        assertEquals(listOf(Summary(Operation.QUEUE_INPUT, 1, 2, 2)), timing.drain())
    }
}
