package com.github.andreyasadchy.xtra.ui.player.captions

import com.github.andreyasadchy.xtra.ui.player.captions.engine.CaptionRecognitionEvent
import com.github.andreyasadchy.xtra.ui.player.captions.engine.CaptionRecognitionEvent.Final
import com.github.andreyasadchy.xtra.ui.player.captions.engine.CaptionRecognitionEvent.Partial
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class CaptionWorkerTest {
    private val queue = CaptionEventDelayQueue()
    private val delivered = mutableListOf<CaptionRecognitionEvent>()

    @Test
    fun idleUntilDeliveryOrVisibleLineExpiry() {
        assertEquals(0L, queue.nextDeadlineMs(0))
        assertEquals(150L, queue.nextDeadlineMs(150))
        queue.enqueue(Final("one"), delayMs = 100, nowMs = 100) { delivered.add(it) }
        assertEquals(150L, queue.nextDeadlineMs(150))
        queue.drain(150) { delivered.add(it) }
        assertTrue(delivered.isEmpty())
        assertEquals(200L, queue.nextDeadlineMs(0))
        queue.drain(200) { delivered.add(it) }
        assertEquals(listOf(Final("one")), delivered)
        assertEquals(0L, queue.nextDeadlineMs(0))
    }

    @Test
    fun cumulativePartialsKeepTheirDeadlineWithoutCrossingFinals() {
        fun add(event: CaptionRecognitionEvent, timeMs: Long) {
            queue.enqueue(event, delayMs = 200, nowMs = timeMs) { delivered.add(it) }
        }
        add(Partial("a"), 10)
        add(Partial("a b"), 15)
        add(Final("a b c"), 20)
        add(Partial("d"), 30)
        add(Partial("d e"), 40)
        assertEquals(210L, queue.nextDeadlineMs(500))
        queue.drain(210) { delivered.add(it) }
        assertEquals(listOf(Partial("a b")), delivered)
        assertEquals(220L, queue.nextDeadlineMs(500))
        queue.drain(230) { delivered.add(it) }
        assertEquals(listOf(Partial("a b"), Final("a b c"), Partial("d e")), delivered)
        assertEquals(500L, queue.nextDeadlineMs(500))
    }

    @Test
    fun clearingDelayedEventsKeepsVisibleHoldAndDropsStaleText() {
        queue.enqueue(Partial("old"), delayMs = 200, nowMs = 10) { delivered.add(it) }
        queue.clear()
        assertEquals(400L, queue.nextDeadlineMs(400))
        queue.enqueue(Final("now"), delayMs = 0, nowMs = 20) { delivered.add(it) }
        queue.drain(500) { delivered.add(it) }
        assertEquals(listOf(Final("now")), delivered)
        assertEquals(0L, queue.nextDeadlineMs(0))
    }

    @Test
    fun pcmIsOwnedAndReadOnlyViewKeepsItsCursorAndMark() {
        val source = ByteBuffer.allocateDirect(6).apply { put(byteArrayOf(1, 2, 3, 4, 5, 6)) }
        val view = source.asReadOnlyBuffer().apply {
            position(1)
            mark()
            position(2)
            limit(5)
        }
        val bytes = view.copyCaptionPcm()
        source.put(2, 42.toByte())
        assertArrayEquals(byteArrayOf(3, 4, 5), bytes)
        assertEquals(2, view.position())
        assertEquals(5, view.limit())
        view.reset()
        assertEquals(1, view.position())
    }
}
