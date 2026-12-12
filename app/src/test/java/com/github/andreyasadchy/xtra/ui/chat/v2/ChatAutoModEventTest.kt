package com.github.andreyasadchy.xtra.ui.chat.v2

import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAutoModStatus
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessageKind
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatSessionKey
import com.github.andreyasadchy.xtra.ui.chat.v2.session.ChatEventProcessor
import com.github.andreyasadchy.xtra.ui.chat.v2.session.ChatTimelineStore
import com.github.andreyasadchy.xtra.ui.chat.v2.transport.TwitchChatEventParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatAutoModEventTest {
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
