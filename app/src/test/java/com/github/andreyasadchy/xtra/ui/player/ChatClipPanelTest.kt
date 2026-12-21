package com.github.andreyasadchy.xtra.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatClipPanelTest {
    @Test
    fun portraitReservesOnlyHalfTheRemainderForVisibleReplay() {
        val video = clipPanelSize(400, 800, 48, portrait = true, replay = false, chatPercent = 30)
        assertEquals(ClipPanelSize(360, 250, 0), video)
        val chat = clipPanelSize(400, 800, 48, portrait = true, replay = true, chatPercent = 30)
        assertEquals(video.height + (800 - video.height) / 2, chat.height)
    }

    @Test
    fun landscapeHalvesTheConfiguredChatColumnAndKeepsTheVideoProportional() {
        for (replay in listOf(true, false)) {
            val size = clipPanelSize(800, 400, 48, portrait = false, replay, 30)
            assertEquals(if (replay) 120 else 0, size.replayWidth)
            assertEquals(48 + ((size.width - size.replayWidth) / (16f / 9f)).toInt(), size.height)
            assertTrue(size.width < 800 && size.height < 400)
        }
    }

    @Test
    fun compactLandscapeLeavesRoomForControlsAndMessages() {
        val size = clipPanelSize(410, 310, 48, portrait = false, replay = true, chatPercent = 30)
        assertEquals(96, size.replayWidth)
        assertEquals(240, size.height)
        assertTrue(size.width < 410)
    }

    @Test
    fun draggingClampsAtBothEdgesAndHandlesNoTravel() {
        assertEquals(0f, clipPosition(-52f, 20))
        assertEquals(1f, clipPosition(99f, 20))
        assertEquals(0.5f, clipPosition(10f, 20))
        assertEquals(0.5f, clipPosition(10f, 0))
    }
}
