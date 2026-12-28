package com.github.andreyasadchy.xtra.ui.multiview.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingMultiviewStartTest {
    private val service = PendingMultiviewStart()

    @Test
    fun immediateReleaseWaitsForPromotionAndStopsOnce() {
        assertTrue(service.start { true })
        assertTrue(service.deferStop())
        assertTrue(service.deferStop())
        assertTrue(service.onStartCommand())
        assertFalse(service.onStartCommand())
        assertFalse(service.deferStop())
    }

    @Test
    fun restartCancelsDeferredStopWithoutAnotherServiceRequest() {
        assertTrue(service.start { true })
        assertTrue(service.deferStop())
        assertTrue(service.start { error("Already starting") })
        assertFalse(service.onStartCommand())
        assertFalse(service.deferStop())
    }

    @Test
    fun failedStartDoesNotBlockStopOrRetry() {
        assertFalse(service.start { false })
        assertFalse(service.deferStop())
        assertTrue(service.start { true })
        assertFalse(service.onStartCommand())
        assertFalse(service.deferStop())
    }
}
