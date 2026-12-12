package com.github.andreyasadchy.xtra.util.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EventSubWebSocketTest {
    @Test
    fun missingWelcomeAfterRetryKeepsWatchdogArmed() {
        val state = EventSubConnectionState()

        state.onSessionWelcome()
        state.onTransportConnect()

        assertTrue(state.shouldRestartForMissingWelcome())
    }

    @Test
    fun handoffWelcomeDoesNotCreateSubscriptionsOrAnnounceJoin() {
        val connection = EventSubConnectionState(EventSubConnectionRole.HANDOFF_PENDING)
        val reconnectState = EventSubReconnectState()
        val announcementState = EventSubConnectionAnnouncementState()

        connection.onTransportConnect()
        val handoffEvent = connection.onSessionWelcome()
        assertEquals(EventSubConnectionEvent.HANDOFF_WELCOME, handoffEvent)
        assertFalse(connection.shouldNotifyConnected(handoffEvent))
        assertFalse(reconnectState.shouldCreateSubscriptions(isReplacement = true))
        assertTrue(connection.promoteHandoff())
        connection.onTransportConnect()
        val normalEvent = connection.onSessionWelcome()
        assertEquals(EventSubConnectionEvent.NORMAL_WELCOME, normalEvent)
        assertTrue(connection.shouldNotifyConnected(normalEvent))
        assertTrue(reconnectState.shouldCreateSubscriptions(isReplacement = false))
        assertTrue(announcementState.shouldAnnounce())
        assertFalse(announcementState.shouldAnnounce())
    }
}
