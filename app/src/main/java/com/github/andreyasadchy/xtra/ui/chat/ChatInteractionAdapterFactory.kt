package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.ChatAssetRepository
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatEmoteInteraction
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatGifInteraction
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessage as V2ChatMessage
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatUser
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatRowUiModel

// IRC notices can carry a ChatUser with no identity. A display name alone cannot open a profile.
internal val V2ChatMessage.profileAuthor: ChatUser?
    get() = user?.takeIf { !it.id.isNullOrBlank() || !it.login.isNullOrBlank() }

internal fun messageDialogHistory(
    messages: List<V2ChatMessage>,
    selected: V2ChatMessage,
    matchesAuthor: (V2ChatMessage, String?, String?) -> Boolean = ::matchesChatAuthor,
): List<V2ChatMessage> {
    val author = selected.profileAuthor
    val history = messages.filter { message ->
        if (author == null) message.profileAuthor == null
        else matchesAuthor(message, author.id, author.login)
    }
    // The timeline can evict the tapped message before the dialog creates its adapter.
    return if (history.none { it.id == selected.id }) history + selected else history
}

// Replies belong to their author, even when they mention the profile owner.
internal fun matchesChatAuthor(message: V2ChatMessage, id: String?, login: String?): Boolean =
    if (!id.isNullOrBlank()) message.user?.id == id
    else !login.isNullOrBlank() && login.equals(message.user?.login, ignoreCase = true)

/** Creates the v2-backed adapters used inside message and reply dialogs. */
internal class ChatInteractionAdapterFactory(
    private val configuration: ChatInteractionAdapterConfiguration,
    private val defaultMessages: List<ChatMessage> = emptyList(),
    private val onOpenReplyThread: (ChatMessage) -> Unit = {},
) {
    private var selectedReplyMessage: ChatMessage? = null

    fun selectReplyThread(message: ChatMessage) {
        selectedReplyMessage = message
    }

    fun createMessageClickedChatAdapter(
        sourceMessages: List<ChatMessage>,
        selectedMessageOverride: ChatMessage? = null,
        v2Rows: List<ChatRowUiModel>,
        v2Assets: ChatAssetRepository,
        v2EmoteClick: ((ChatEmoteInteraction) -> Unit)? = null,
        v2GifClick: ((ChatGifInteraction) -> Unit)? = null,
    ): MessageClickedChatAdapter = MessageClickedChatAdapter(
        sourceMessages = sourceMessages,
        messageTextSize = configuration.messageTextSize,
        animateGifs = configuration.animateGifs,
        onReplyClick = { message ->
            selectedReplyMessage = message
            onOpenReplyThread(message)
        },
        selectedMessage = selectedMessageOverride,
        v2Rows = v2Rows,
        v2Assets = v2Assets,
        v2EmoteClick = v2EmoteClick,
        v2GifClick = v2GifClick,
    )

    fun createReplyClickedChatAdapter(
        sourceMessages: List<ChatMessage> = defaultMessages,
        selectedMessageOverride: ChatMessage? = selectedReplyMessage,
        v2Rows: List<ChatRowUiModel>,
        v2Assets: ChatAssetRepository,
        v2EmoteClick: ((ChatEmoteInteraction) -> Unit)? = null,
        v2GifClick: ((ChatGifInteraction) -> Unit)? = null,
    ): ReplyClickedChatAdapter = ReplyClickedChatAdapter(
        sourceMessages = sourceMessages,
        messageTextSize = configuration.messageTextSize,
        animateGifs = configuration.animateGifs,
        selectedMessage = selectedMessageOverride,
        v2Rows = v2Rows,
        v2Assets = v2Assets,
        v2EmoteClick = v2EmoteClick,
        v2GifClick = v2GifClick,
    )
}
