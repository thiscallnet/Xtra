package com.github.andreyasadchy.xtra.ui.chat.v2.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatCaptureTest {
    @Test
    fun liveBurstsRespectHistoryCapacityAndExposeOverflow() {
        val rows = ChatCapture.LiveRows()
        assertTrue(rows.drain().isEmpty())
        repeat(257) { rows.offer(it.toString()) }
        assertEquals(1, rows.overflow)
        repeat(4) { batch ->
            assertEquals(List(64) { (batch * 64 + it).toString() }, rows.drain())
        }
        assertTrue(rows.drain().isEmpty())
        rows.offer("next")
        assertEquals(listOf("next"), rows.drain())
        assertEquals(1, rows.overflow)
    }
}
