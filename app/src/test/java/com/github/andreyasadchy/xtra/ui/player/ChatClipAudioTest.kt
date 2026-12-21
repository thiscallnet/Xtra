package com.github.andreyasadchy.xtra.ui.player

import org.junit.Assert.*
import org.junit.Test

class ChatClipAudioTest {
    @Test
    fun repeatedMuteAndManualTogglePreserveInitialGain() {
        val audio = ChatClipAudio()
        assertNull(audio.update(0.7f, null))
        assertEquals(0f, audio.update(0.7f, true))
        assertEquals(0f, audio.update(0f, true))
        assertTrue(audio.muted)
        assertEquals(0.7f, audio.update(0f, false))
        assertFalse(audio.muted)
        assertEquals(0f, audio.update(0.7f, true))
        assertEquals(0.7f, audio.update(0f, null))
        assertFalse(audio.muted)
        assertNull(audio.update(0.7f, null))
    }

    @Test
    fun silentStreamCanBeHeardTemporarily() {
        val audio = ChatClipAudio()
        assertEquals(0f, audio.update(0f, true))
        assertEquals(1f, audio.update(0f, false))
        assertEquals(0f, audio.update(1f, null))
    }
}
