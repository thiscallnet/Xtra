package com.github.andreyasadchy.xtra.util

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SocketHeartbeatTest {
    @Test fun pongReplacesThePendingTimeoutAndDisconnectCancelsTheNextPing() = runTest {
        var pings = 0
        var expired = 0
        val timer = SocketHeartbeat(this, { pings++; true }, { expired++ })
        timer.resetChatPing()
        advanceTimeBy(270_001)
        assertEquals(1, pings)
        timer.resetChatPing()
        advanceTimeBy(10_001)
        assertEquals(0, expired)
        timer.cancel()
        advanceTimeBy(300_000)
        assertEquals(1, pings)
        assertEquals(0, expired)
    }

    @Test fun unansweredPingAndRejectedSendBothExpireOnce() = runTest {
        var expired = 0
        val timer = SocketHeartbeat(this, { true }, { expired++ })
        timer.resetChatPing()
        advanceTimeBy(280_000)
        assertEquals(0, expired)
        runCurrent()
        assertEquals(1, expired)
        SocketHeartbeat(this, { false }, { expired++ }).resetChatPing()
        advanceTimeBy(270_001)
        assertEquals(2, expired)
    }

    @Test fun notificationsExtendOnlyTheCurrentConnection() = runTest {
        var expired = 0
        val timer = SocketHeartbeat(this, { error("Unexpected ping") }, { expired++ })
        repeat(1000) {
            timer.resetReadTimeout(15_000)
            advanceTimeBy(100)
        }
        assertEquals(0, expired)
        advanceTimeBy(15_000)
        assertEquals(1, expired)
        timer.resetReadTimeout(500)
        timer.cancel()
        advanceTimeBy(1000)
        assertEquals(1, expired)
    }
}
