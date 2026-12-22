package com.github.andreyasadchy.xtra.ui.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveNotificationEventSubProtocolTest {

    @Test
    fun smartBacksOffOnBatteryAndResumesWhenActive() {
        fun minutes(
            foreground: Boolean = false, interactive: Boolean = false, charging: Boolean = false,
            save: Boolean = false, idle: Boolean = false, offMinutes: Long = 0,
        ) = smartLiveIntervalMs(foreground, interactive, charging, save, idle, offMinutes * 60_000) / 60_000
        assertEquals(1L, minutes(foreground = true, interactive = true))
        assertEquals(2L, minutes(interactive = true))
        assertEquals(2L, minutes(offMinutes = 4))
        assertEquals(5L, minutes(offMinutes = 5))
        assertEquals(15L, minutes(offMinutes = 30))
        assertEquals(5L, minutes(interactive = true, save = true))
        assertEquals(1L, minutes(charging = true, offMinutes = 45))
        assertEquals(15L, minutes(idle = true))
    }

    @Test
    fun onlyOverdueChecksWakeOnResume() {
        assertEquals(false, livePollOverdue(0, 100_000, 60_000))
        assertEquals(false, livePollOverdue(1, 60_000, 60_000))
        assertEquals(true, livePollOverdue(1, 60_001, 60_000))
        assertEquals(false, livePollOverdue(1, 60_001, FULL_EVENTSUB_RECONCILE_INTERVAL_MS))
        assertEquals(true, livePollOverdue(1, 3_600_000, FULL_EVENTSUB_RECONCILE_INTERVAL_MS))
    }

    @Test
    fun onlineEventCarriesBroadcastIdentityWithoutASecondLookup() {
        val message = LiveNotificationEventSubProtocol.parse(
            """
            {
              "metadata": {"message_type":"notification","subscription_type":"stream.online","message_id":"delivery"},
              "payload": {"event":{"id":"123","broadcaster_user_id":"42","broadcaster_user_login":"mira",
                "broadcaster_user_name":"Mira","started_at":"2026-01-01T00:00:00Z"}}
            }
            """.trimIndent(),
        )
        val stream = requireNotNull(message?.streamOnlineEvent).toNotificationStream()
        assertEquals("123", stream.id)
        assertEquals("42", stream.channelId)
        assertEquals("Mira", stream.channelName)
        assertEquals("2026-01-01T00:00:00Z", stream.createdAt)
    }

    @Test
    fun onlyHealthyPartialCoverageSkipsAlreadyCoveredChannels() {
        val coverage = LiveEventSubCoverage(3, 1, true, false, setOf("42"))
        fun skipped(reason: String = "periodic_partial_coverage", now: Long = 2L,
                    state: LiveEventSubCoverage = coverage) = coveredChannelsToSkip(reason, state, 1L, now)
        assertEquals(setOf("42"), skipped())
        assertEquals(emptySet<String>(), skipped("eventsub_reconnect"))
        assertEquals(emptySet<String>(), skipped(state = coverage.copy(connected = false)))
        assertEquals(emptySet<String>(), skipped(state = coverage.copy(suspended = true)))
        assertEquals(emptySet<String>(), skipped(now = 1L + FULL_EVENTSUB_RECONCILE_INTERVAL_MS))
        assertEquals(LIVE_NOTIFICATION_WATCHDOG_INTERVAL_MS, offlineLiveNotificationRetryDelayMs(1, true))
        assertEquals(NETWORK_RETRY_INTERVAL_MS, offlineLiveNotificationRetryDelayMs(1, false))
    }

    @Test
    fun parsesReconnectUrlWithoutTreatingItAsASecondSubscription() {
        val message = LiveNotificationEventSubProtocol.parse(
            """
            {
              "metadata": {"message_type": "session_reconnect"},
              "payload": {"session": {"reconnect_url": "wss://example.test/reconnect"}}
            }
            """.trimIndent()
        )

        assertEquals("session_reconnect", message?.messageType)
        assertEquals("wss://example.test/reconnect", message?.reconnectUrl)
        assertNull(message?.subscriptionType)
    }

    @Test
    fun parsesSubscriptionRevocationDetails() {
        val message = LiveNotificationEventSubProtocol.parse(
            """
            {
              "metadata": {"message_type": "revocation", "message_id": "revocation-1"},
              "payload": {
                "subscription": {
                  "id": "subscription-1",
                  "type": "stream.online",
                  "status": "authorization_revoked",
                  "condition": {"broadcaster_user_id": "42"}
                }
              }
            }
            """.trimIndent()
        )

        assertEquals("revocation", message?.messageType)
        assertEquals("revocation-1", message?.messageId)
        assertEquals("subscription-1", message?.subscriptionId)
        assertEquals("stream.online", message?.subscriptionType)
        assertEquals("authorization_revoked", message?.subscriptionStatus)
        assertEquals("42", message?.subscriptionBroadcasterUserId)
    }
}
