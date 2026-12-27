package com.github.andreyasadchy.xtra.ui.player

import com.github.andreyasadchy.xtra.ui.player.VodDecoderRecovery.Action
import org.junit.Assert.assertEquals
import org.junit.Test

class VodDecoderRecoveryTest {
    private val recovery = VodDecoderRecovery()
    private fun fail(at: Long = 125000L, duration: Long = 300000L, playing: Boolean = true,
                     seekable: Boolean = true, id: String = "vod") =
        recovery.failure(id, at, duration, playing, seekable)

    @Test fun retryThenSkipOnlyOnceEvenWhenTheDecoderKeepsFailing() {
        assertEquals(Action.RESTART, fail())
        assertEquals(Action.SKIP, fail(125300))
        assertEquals(Action.MANUAL, fail(135300))
        assertEquals(Action.MANUAL, fail())
        assertEquals(Action.RESTART, fail(160000))
    }

    @Test fun rewindRearmsRecoveryButAutomaticJumpDoesNot() {
        fail()
        assertEquals(Action.SKIP, fail())
        recovery.onSeek(125000, 135000)
        assertEquals(Action.MANUAL, fail(135000))
        recovery.onSeek(135000, 115000)
        assertEquals(Action.RESTART, fail())
    }

    @Test fun neverJumpWhilePausedOrPastTheEnd() {
        fail()
        assertEquals(Action.MANUAL, fail(playing = false))
        assertEquals(Action.MANUAL, fail(seekable = false))
        assertEquals(Action.MANUAL, fail(duration = -1))
        assertEquals(Action.MANUAL, fail(duration = 135000))
        assertEquals(Action.MANUAL, fail(130000))
    }

    @Test fun manualRetryNewItemAndRewindGetFreshAttempts() {
        fail()
        recovery.reset()
        assertEquals(Action.RESTART, fail())
        assertEquals(Action.RESTART, fail(id = "other"))
        assertEquals(Action.RESTART, fail(20000, id = "other"))
    }
}
