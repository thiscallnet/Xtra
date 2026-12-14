package com.github.andreyasadchy.xtra.ui.chat.v2

import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatEvent
import com.github.andreyasadchy.xtra.ui.chat.v2.transport.TwitchChatEventParser
import com.github.andreyasadchy.xtra.ui.chat.v2.transport.ViewerChatNotices
import com.github.andreyasadchy.xtra.ui.chat.v2.transport.ViewerChatRestriction
import com.github.andreyasadchy.xtra.ui.chat.v2.transport.parseViewerChatRestriction
import com.github.andreyasadchy.xtra.util.chat.ChatUtils
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test
import kotlin.time.Instant
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatSessionKey
import com.github.andreyasadchy.xtra.ui.chat.v2.transport.TwitchChatTransport
import com.github.andreyasadchy.xtra.ui.chat.v2.transport.TwitchChatTransportConfig
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList

class ViewerChatRestrictionTest {
    private fun status(fields: String, viewer: String = "42", channel: String = "123") =
        parseViewerChatRestriction(
            Json.parseToJsonElement(
                """{"data":{"currentUser":{"id":"42"},"user":{"id":"123","self":{"banStatus":{$fields}}}}}""",
            ).jsonObject,
            channel, viewer, Instant.parse("2026-12-14T12:00:00Z"),
        )

    @Test fun activeTimeoutUsesRemainingTimeAndBanRequiresExplicitNull() {
        assertEquals(ViewerChatRestriction.Timeout(1800), status(""""expiresAt":"2026-12-14T12:30:00Z""""))
        assertEquals(ViewerChatRestriction.Banned, status(""""expiresAt":null"""))
        assertNull(status(""""expiresAt":"2026-12-14T11:59:59Z""""))
        assertNull(status(""""expiresAt":"invalid""""))
        assertNull(status(""))
        assertNull(status(""""expiresAt":null""", viewer = "other"))
        assertNull(status(""""expiresAt":null""", channel = "other"))
    }

    @Test fun liveNoticesArePersonalAndEventSubClearAloneDoesNotImplyABan() = runTest {
        var requests = 0
        val notices = ViewerChatNotices("42", { requests++; null }, { it.toString() })
        fun clear(tags: String) = TwitchChatEventParser.fromIrc(
            ChatUtils.parseIRCMessage("@$tags :tmi.twitch.tv CLEARCHAT #channel :viewer"), "123",
        ) as ChatEvent.ClearUser
        assertNull(notices.notice(clear("target-user-id=7")))
        assertEquals("Timeout(seconds=1800)", notices.notice(clear("target-user-id=42;ban-duration=1800")))
        assertEquals("Banned", notices.notice(clear("target-user-id=42")))
        assertEquals(0, requests)
        assertNull(notices.notice(ChatEvent.ClearUser("42", "event", 123)))
        assertEquals(1, requests)
    }

    @Test fun existingRestrictionIsShownOnJoinAndConfirmedAfterEventSubClear() = runTest {
        val notices = ViewerChatNotices("42", { ViewerChatRestriction.Timeout(1800) }, {
            if (it is ViewerChatRestriction.Timeout) "remaining ${it.seconds}" else "ban"
        })
        assertEquals("remaining 1800", notices.notice())
        assertEquals("remaining 1800", notices.notice(ChatEvent.ClearUser("42", "event", 123)))
    }

    @Test fun reconnectCanReplaceTimeoutWithBanInSameGeneration() = runTest {
        var status: ViewerChatRestriction = ViewerChatRestriction.Timeout(60)
        val transport = TwitchChatTransport(
            TwitchChatTransportConfig("123", "channel", false, showClearChat = false,
                viewerNotices = ViewerChatNotices("42", { status }, { it.toString() })),
            trustManager = lazy { error("no network") },
        )
        val session = ChatSessionKey("123", 1)
        val first = requireNotNull(transport.viewerSystemMessage(session, null)).message
        status = ViewerChatRestriction.Banned
        val second = requireNotNull(transport.viewerSystemMessage(session, null)).message
        assertNotEquals(first.id, second.id)
        assertEquals("Banned", second.systemText)
        assertEquals(0, transport.viewerTimeoutSeconds.first())
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun timeoutSurvivesUnavailableLookupAndExpiresWithoutReconnecting() = runTest {
        var status: ViewerChatRestriction? = ViewerChatRestriction.Timeout(2)
        val notices = ViewerChatNotices("42", { status }, { it.toString() }, { testScheduler.currentTime })
        notices.notice()
        status = null
        notices.notice()
        assertEquals(listOf(2, 1, 0), notices.timeoutSeconds.take(3).toList())
        status = ViewerChatRestriction.Timeout(120)
        notices.notice()
        status = ViewerChatRestriction.Unrestricted
        assertNull(notices.notice())
        assertEquals(0, notices.timeoutSeconds.first())
    }

    @Test fun earlyLiftCanBeCheckedWithoutReconnectingAndCannotClearANewerTimeout() = runTest {
        var status: ViewerChatRestriction? = ViewerChatRestriction.Timeout(1800)
        val pending = kotlinx.coroutines.CompletableDeferred<ViewerChatRestriction>()
        var wait = false
        val notices = ViewerChatNotices("42", { if (wait) pending.await() else status }, { it.toString() }, { 0L })
        notices.notice()
        status = null
        notices.recheckTimeout()
        assertEquals(1800, notices.timeoutSeconds.first())
        wait = true
        val check = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { notices.recheckTimeout() }
        wait = false
        status = ViewerChatRestriction.Timeout(90)
        notices.notice()
        pending.complete(ViewerChatRestriction.Unrestricted)
        check.await()
        notices.onUnban("other")
        assertEquals(90, notices.timeoutSeconds.first())
        status = ViewerChatRestriction.Unrestricted
        notices.recheckTimeout()
        assertEquals(0, notices.timeoutSeconds.first())
        status = ViewerChatRestriction.Timeout(30)
        notices.notice()
        notices.onUnban("42")
        assertEquals(0, notices.timeoutSeconds.first())
    }

    @Test fun lookupFailureDoesNotDisconnectChat() = runTest {
        val notices = ViewerChatNotices("42", { error("offline") }, { it.toString() })
        assertNull(notices.notice())
    }
}
