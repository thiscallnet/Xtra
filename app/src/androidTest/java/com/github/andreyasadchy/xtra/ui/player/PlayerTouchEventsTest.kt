package com.github.andreyasadchy.xtra.ui.player

import android.view.MotionEvent
import android.view.VelocityTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerTouchEventsTest {
    @Test
    fun translatedDragMatchesDirectVelocitySamples() {
        val expected = VelocityTracker.obtain()
        val actual = VelocityTracker.obtain()
        try {
            for (i in 0..120) {
                val time = 100L + i * 8L
                val action = if (i == 0) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_MOVE
                val input = MotionEvent.obtain(100L, time, action, 10f, 20f, 0)
                val sample = MotionEvent.obtain(100L, time, action, i * 4f, -i * 2f, 0)
                try {
                    expected.addMovement(sample)
                    actual.addTranslatedMovement(input, sample.x, sample.y)
                    assertEquals(10f, input.x, 0f)
                } finally {
                    sample.recycle()
                    input.recycle()
                }
            }
            expected.computeCurrentVelocity(1000)
            actual.computeCurrentVelocity(1000)
            assertTrue(expected.xVelocity > 0f && expected.yVelocity < 0f)
            assertEquals(expected.xVelocity, actual.xVelocity, 0.001f)
            assertEquals(expected.yVelocity, actual.yVelocity, 0.001f)
        } finally {
            expected.recycle()
            actual.recycle()
        }
    }

    @Test
    fun cancellationPreservesTheOriginalMoveAndItsHistory() {
        val input = MotionEvent.obtain(100L, 108L, MotionEvent.ACTION_MOVE, 11f, 21f, 0)
        try {
            input.addBatch(116L, 12f, 22f, 1f, 1f, 0)
            input.withCancelCopy { cancel ->
                assertNotSame(input, cancel)
                assertEquals(MotionEvent.ACTION_CANCEL, cancel.action)
                assertEquals(input.downTime, cancel.downTime)
                assertEquals(input.eventTime, cancel.eventTime)
                assertEquals(input.x, cancel.x, 0f)
                assertEquals(21f, cancel.getHistoricalY(0), 0f)
            }
            assertEquals(MotionEvent.ACTION_MOVE, input.action)
            assertEquals(1, input.historySize)
        } finally {
            input.recycle()
        }
    }
}
