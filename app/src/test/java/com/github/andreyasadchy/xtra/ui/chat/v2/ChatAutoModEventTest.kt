package com.github.andreyasadchy.xtra.ui.chat.v2

import com.github.andreyasadchy.xtra.model.chat.ChatMessage as LegacyChatMessage
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAutoModStatus
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatEvent
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessageKind
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatSessionKey
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatEventKind
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatPiece
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatRowCompiler
import com.github.andreyasadchy.xtra.ui.chat.v2.session.ChatEventProcessor
import com.github.andreyasadchy.xtra.ui.chat.v2.session.ChatTimelineStore
import com.github.andreyasadchy.xtra.ui.chat.v2.transport.TwitchChatEventParser
import com.github.andreyasadchy.xtra.util.chat.ChatUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatAutoModEventTest {
    @Test
    fun nearbyHoldForAnotherMessageSurvivesEarlierDecisionAndMatchesItsOwnEvent() = runTest {
        val store = ChatTimelineStore(backgroundScope)
        val first = checkNotNull(TwitchChatEventParser.fromEventSubAutoModHold(autoModEvent(), TIMESTAMP))
        store.accept(first)
        val notice = TwitchChatEventParser.fromLegacyNotice(
            LegacyChatMessage(
                type = LegacyChatMessage.NOTICE_MESSAGE, id = "local", msgId = "automod_held",
                systemMsg = "Held for review", timestamp = first.message.timestampMs + 1_000,
            ),
            "channel",
            autoModSubmission = "A different submission",
        )
        assertFalse(Json.encodeToString(notice.message).contains("A different submission"))
        assertFalse(ChatRowCompiler().compile(notice.message).accessibilityText.contains("A different submission"))
        store.accept(notice)
        assertEquals(2, store.snapshot().size)
        store.accept(checkNotNull(TwitchChatEventParser.fromEventSubAutoModUpdate(autoModEvent("denied"), TIMESTAMP)))
        assertEquals(listOf("message-id", "local"), store.snapshot().map { it.id.value })
        val second = checkNotNull(TwitchChatEventParser.fromEventSubAutoModHold(
            autoModEvent(text = "A different submission").put("message_id", "second"), TIMESTAMP,
        ))
        store.accept(second)
        assertEquals(listOf("message-id", "second"), store.snapshot().map { it.id.value })
        store.accept(notice)
        assertEquals(2, store.snapshot().size)
    }

    @Test
    fun holdNoticesAndEventSubShareTheSameHeadingWithoutReclassifyingOtherRejections() {
        val compiler = ChatRowCompiler()
        val held = checkNotNull(TwitchChatEventParser.fromEventSubAutoModHold(autoModEvent(), TIMESTAMP)).message
        val notice = held.copy(
            kind = ChatMessageKind.NOTICE, autoModStatus = null, noticeType = "automod_held",
            segments = emptyList(), user = null, rawText = null, systemText = "Held for review",
        )
        fun ircNotice(code: String) = (TwitchChatEventParser.fromIrc(
            ChatUtils.parseIRCMessage("@msg-id=$code :tmi.twitch.tv NOTICE #channel :Server-provided wording"),
            "channel",
        ) as ChatEvent.Notice).message
        val expected = checkNotNull(compiler.compile(held).eventPresentation)
        for (message in listOf(notice, ircNotice("msg_rejected"))) {
            val event = checkNotNull(compiler.compile(message).eventPresentation)
            assertEquals(ChatEventKind.MODERATION, event.kind)
            assertEquals(expected.titlePieces, event.titlePieces)
            assertEquals(expected.icon, event.icon)
            assertTrue(event.bodyPieces.isEmpty())
            assertTrue(event.accessibilityText.contains("Not sent yet"))
        }
        val rejected = checkNotNull(compiler.compile(ircNotice("msg_rejected_mandatory")).eventPresentation)
        assertEquals(ChatEventKind.NOTICE, rejected.kind)
        assertNull(rejected.leadingEdgeColor)
    }

    @Test
    fun decisionsHaveDistinctIconsAndAccessibleLabelsAndKeepTheOriginalMessage() {
        val compiler = ChatRowCompiler()
        val held = checkNotNull(TwitchChatEventParser.fromEventSubAutoModHold(autoModEvent(), TIMESTAMP))
        val decisions = listOf("approved", "denied", "invalid").map {
            checkNotNull(TwitchChatEventParser.fromEventSubAutoModUpdate(autoModEvent(status = it), TIMESTAMP))
        }
        val events = (listOf(held) + decisions).map { checkNotNull(compiler.compile(it.message).eventPresentation) }
        assertEquals(4, events.map { (it.icon as ChatPiece.Icon).drawableRes }.distinct().size)
        val labels = listOf("Held for review", "Approved", "Denied", "status unknown")
        events.zip(labels).forEach { (event, label) ->
            assertTrue(event.accessibilityText.contains("AutoMod"))
            assertTrue(event.accessibilityText.contains(label))
            assertTrue(event.accessibilityText.contains("This is my message"))
            assertEquals(events.first().bodyPieces, event.bodyPieces)
        }
    }

    @Test
    fun publicMessageAfterApprovalReplacesHeldBodyAndKeepsApprovalState() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val store = ChatTimelineStore(scope)
        val processor = ChatEventProcessor(scope, store)
        val key = ChatSessionKey("channel", 2)
        try {
            processor.activate(key)
            val held = checkNotNull(TwitchChatEventParser.fromEventSubAutoModHold(autoModEvent(), TIMESTAMP))
            val approved = checkNotNull(
                TwitchChatEventParser.fromEventSubAutoModUpdate(
                    autoModEvent(status = "approved", text = "This is my message!"),
                    TIMESTAMP,
                ),
            )
            processor.submit(key, held)
            processor.submit(key, approved)

            val publicMessage = (TwitchChatEventParser.fromEventSub(
                JSONObject(
                    """
                    {
                      "broadcaster_user_id":"channel",
                      "chatter_user_id":"user-id",
                      "chatter_user_login":"viewer",
                      "chatter_user_name":"Viewer",
                      "message_id":"message-id",
                      "message":{"text":"This is my message!","fragments":[{"type":"text","text":"This is my message!"}]},
                      "message_type":"text"
                    }
                    """.trimIndent(),
                ),
                TIMESTAMP,
            ))
            processor.submit(key, publicMessage)

            val messages = store.snapshot()
            assertEquals(1, messages.size)
            assertEquals(ChatAutoModStatus.APPROVED, messages.single().autoModStatus)
            assertEquals("This is my message!", messages.single().rawText)
            assertEquals(ChatMessageKind.CHAT, messages.single().kind)
        } finally {
            scope.cancel()
        }
    }

    private fun autoModEvent(
        status: String? = null,
        text: String = "This is my message",
    ): JSONObject = JSONObject(
        buildString {
            append(
                """
                {
                  "broadcaster_user_id":"channel",
                  "user_id":"user-id",
                  "user_login":"viewer",
                  "user_name":"Viewer",
                  "message_id":"message-id",
                  "message":{"text":"$text","fragments":[{"type":"text","text":"$text"}]}
                """.trimIndent(),
            )
            if (status != null) append(",\"status\":\"$status\"")
            append("}")
        },
    )

    private companion object {
        const val TIMESTAMP = "2026-12-03T12:00:00Z"
        val AUTO_MOD_SUBSCRIPTIONS = setOf(
            "channel.chat.user_message_hold",
            "channel.chat.user_message_update",
        )
    }
}
