package com.github.andreyasadchy.xtra.repository

import com.github.andreyasadchy.xtra.model.gql.chat.SendChatMessageResponse
import com.github.andreyasadchy.xtra.ui.chat.ChatSendResult
import com.github.andreyasadchy.xtra.ui.chat.toChatSendResult
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatSendResultTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun gql(body: String) = json.decodeFromString<SendChatMessageResponse>(body).result().toChatSendResult()

    @Test
    fun bothApiTransportsReportAutoModHoldsWithoutAnEventSubNotification() {
        assertEquals(
            ChatSendResult.AutoModHeld,
            gql("""{"data":{"sendChatMessage":{"dropReason":"AUTOMOD_HELD","message":null}}}"""),
        )
        val helix = parseSendChatMessageResult(
            json, 200, """{"data":[{"message_id":"","is_sent":false,"drop_reason":{"code":"automod_held"}}]}""",
        )
        assertEquals(ChatSendResult.AutoModHeld, helix.toChatSendResult())
    }

    @Test
    fun gqlPreservesMessageIdsAndAcceptsCommandsWithoutAnId() {
        assertEquals(
            ChatSendResult.Success("123"),
            gql("""{"data":{"sendChatMessage":{"dropReason":null,"message":{"id":"123","__typename":"Message"}}}}"""),
        )
        assertEquals(ChatSendResult.Success(), gql("""{"data":{"sendChatMessage":{"dropReason":null,"message":null}}}"""))
    }

    @Test
    fun gqlRejectionsAndMissingPayloadsDoNotClearTheDraftAsSuccessfulSends() {
        assertTrue(gql("""{"data":{"sendChatMessage":{"dropReason":"MESSAGE_REJECTED"}}}""") is ChatSendResult.Failure)
        assertTrue(gql("""{"data":{"sendChatMessage":null}}""") is ChatSendResult.Failure)
        assertEquals(
            ChatSendResult.Failure("Slow down"),
            gql("""{"errors":[{"message":"Slow down"}],"data":{"sendChatMessage":{"dropReason":null}}}"""),
        )
    }
}
