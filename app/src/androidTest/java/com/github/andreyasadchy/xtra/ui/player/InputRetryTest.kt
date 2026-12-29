package com.github.andreyasadchy.xtra.ui.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InputRetryTest {
    @Test
    fun onlyAudioAfterEmptyCanDeferInput() {
        val retry = InputRetry()
        assertFalse(retry.audioOnly(0, 1, 0))
        retry.recordEmpty(10, 1, 2)
        assertFalse(retry.audioOnly(15, 1, 2))
        assertTrue(retry.audioOnly(20, 2, 2))
        assertFalse(retry.audioOnly(21, 2, 3))
        retry.clear()
        assertFalse(retry.audioOnly(22, 2, 2))
    }

    @Test
    fun moreAudioCannotPostponeRealPollIndefinitely() {
        val retry = InputRetry()
        retry.recordEmpty(10, 1, 2)
        assertTrue(retry.audioOnly(5_000_009, 2, 2))
        assertFalse(retry.audioOnly(5_000_010, 3, 2))
        assertFalse(retry.audioOnly(9, 3, 2))
    }
}
