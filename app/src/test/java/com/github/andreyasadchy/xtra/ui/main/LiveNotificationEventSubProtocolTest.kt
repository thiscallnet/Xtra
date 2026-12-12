package com.github.andreyasadchy.xtra.ui.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveNotificationEventSubProtocolTest {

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
