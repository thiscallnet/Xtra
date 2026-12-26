package com.github.andreyasadchy.xtra.model.gql.chat

import com.github.andreyasadchy.xtra.model.gql.Error
import com.github.andreyasadchy.xtra.model.helix.chat.SendChatMessageResult
import kotlinx.serialization.Serializable

@Serializable
internal class SendChatMessageResponse(
    val data: Data? = null,
    val errors: List<Error>? = null,
) {
    @Serializable
    class Data(val sendChatMessage: Payload? = null)

    @Serializable
    class Payload(val dropReason: String?, val message: Message? = null)

    @Serializable
    class Message(val id: String? = null)

    fun result(): SendChatMessageResult {
        val payload = data?.sendChatMessage
        // The persisted mutation returns a scalar dropReason even on HTTP 200 without errors.
        // Successful slash commands need not produce a public message ID.
        val sent = errors.isNullOrEmpty() && payload != null && payload.dropReason == null
        return SendChatMessageResult(
            isSent = sent,
            messageId = payload?.message?.id?.takeIf { sent && it.isNotBlank() },
            dropReasonCode = payload?.dropReason,
            errorMessage = errors?.firstNotNullOfOrNull { it.message?.takeIf(String::isNotBlank) },
        )
    }
}
