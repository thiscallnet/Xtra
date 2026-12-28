package com.github.andreyasadchy.xtra.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SwipeFeedbackContentTest {
    private val content = SwipeFeedbackContent()

    @Test
    fun repeatedSpeedStepUpdatesOnce() {
        val updates = (1..120).count { content.update(SwipeControlAction.SPEED, "Speed", 1.25f) }
        assertEquals(1, updates)
        assertEquals("1.25x", content.valueText)
        assertEquals(1f / 7.75f, content.fraction, 0f)
        assertTrue(content.update(SwipeControlAction.SPEED, "Speed", 8f))
        assertEquals("8.00x", content.valueText)
        assertEquals(1f, content.fraction, 0f)
    }

    @Test
    fun equalPercentageLabelsStillAdvanceProgress() {
        for (action in listOf(SwipeControlAction.BRIGHTNESS, SwipeControlAction.VOLUME)) {
            assertTrue(content.update(action, action.name, 0.501f))
            assertEquals("50%", content.valueText)
            assertTrue(content.update(action, action.name, 0.504f))
            assertEquals("50%", content.valueText)
            assertEquals(0.504f, content.fraction, 0f)
            assertFalse(content.update(action, action.name, 0.504f))
        }
    }

    @Test
    fun sameValueRefreshesAfterActionOrLocalizedTitleChanges() {
        assertTrue(content.update(SwipeControlAction.VOLUME, "Volume", 1f))
        assertEquals("100%", content.valueText)
        assertTrue(content.update(SwipeControlAction.SPEED, "Volume", 1f))
        assertEquals("1.00x", content.valueText)
        assertTrue(content.update(SwipeControlAction.SPEED, "Speed", 1f))
        assertEquals("Speed", content.title)
    }
}
