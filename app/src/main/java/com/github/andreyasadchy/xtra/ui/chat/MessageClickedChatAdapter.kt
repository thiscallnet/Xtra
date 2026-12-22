package com.github.andreyasadchy.xtra.ui.chat

import android.graphics.Color
import android.view.ViewGroup
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.RecyclerView
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.ChatAssetRepository
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatEmoteInteraction
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatGifInteraction
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatPiece
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatRowBackground
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatRowUiModel
import com.github.andreyasadchy.xtra.ui.chat.v2.ui.ChatMessageTextView
import com.google.android.material.color.MaterialColors

internal fun isChatPopupMessageSelected(
    message: ChatMessage,
    selectedMessageId: String?,
    selectedMessage: ChatMessage?,
): Boolean = selectedMessageId?.takeIf { it.isNotBlank() }?.let { message.id == it } ?: (message === selectedMessage)

internal fun ChatMessage.matchesCardOwner(ownerId: String?, ownerLogin: String?): Boolean =
    if (!ownerId.isNullOrBlank() && !userId.isNullOrBlank()) {
        userId == ownerId
    } else {
        !ownerLogin.isNullOrBlank() && ownerLogin.equals(userLogin, ignoreCase = true)
    }

internal fun ChatRowUiModel.forUserCard(message: ChatMessage, ownerId: String?, ownerLogin: String?): ChatRowUiModel {
    val author = if (eventPresentation == null && message.matchesCardOwner(ownerId, ownerLogin)) {
        pieces.indexOfFirst { it is ChatPiece.Username && it.separator == ": " }
    } else -1
    // Keep indices stable for moderation spans and retain the authors of replies and events.
    fun List<ChatPiece>.withoutBadges() = map { if (it is ChatPiece.Badge) ChatPiece.Text("") else it }
    val event = eventPresentation?.let {
        it.copy(
            titlePieces = it.titlePieces.withoutBadges(),
            metadataPieces = it.metadataPieces.withoutBadges(),
            bodyPieces = it.bodyPieces.withoutBadges(),
        )
    }
    val content = pieces.mapIndexed { index, piece ->
        if (index == author || piece is ChatPiece.Badge) ChatPiece.Text("") else piece
    }
    return copy(
        pieces = content,
        eventPresentation = event,
        background = if (backgroundStyle == ChatRowBackground.NORMAL) Color.TRANSPARENT else background,
    )
}

/** Message popout adapter backed exclusively by compiled Chat v2 rows. */
class MessageClickedChatAdapter(
    sourceMessages: List<ChatMessage>,
    private val messageTextSize: Float,
    private val animateGifs: Boolean,
    private val onReplyClick: (ChatMessage) -> Unit,
    private var v2Rows: List<ChatRowUiModel>,
    private val v2Assets: ChatAssetRepository,
    private val v2EmoteClick: ((ChatEmoteInteraction) -> Unit)?,
    private val v2GifClick: ((ChatGifInteraction) -> Unit)?,
    selectedMessage: ChatMessage?,
) : RecyclerView.Adapter<MessageClickedChatAdapter.ViewHolder>() {

    var selectedMessage: ChatMessage? = selectedMessage
        private set
    private val selectedMessageId get() = selectedMessage?.id?.takeIf { it.isNotBlank() }
    private var retainedNotice = selectedMessage?.takeIf { it.type == ChatMessage.SYSTEM_MESSAGE }

    val type = selectedMessage?.type
    val userId = selectedMessage?.userId
    val userLogin = selectedMessage?.userLogin
    val messages = synchronized(sourceMessages) {
        val filtered = if (type == ChatMessage.USER_MESSAGE) {
            sourceMessages.filter {
                (!userId.isNullOrBlank() && (it.userId == userId || it.replyParent?.userId == userId)) ||
                    (!userLogin.isNullOrBlank() && (it.userLogin == userLogin || it.replyParent?.userLogin == userLogin))
            }
        } else {
            sourceMessages.filter { it.type == type }
        }
        (filtered.ifEmpty { selectedMessage?.let(::listOf).orEmpty() }).toMutableList()
    }

    var messageClickListener: ((ChatMessage?, ChatMessage?) -> Unit)? = null

    internal fun replyRow(id: String) = v2Rows.firstOrNull { it.id.value == id }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder = ViewHolder(
        ChatMessageTextView(parent.context, v2Assets).apply {
            val accent = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary)
            interactionSelectionColor = ColorUtils.setAlphaComponent(accent, 44)
            setMessageTextSizeSp(messageTextSize)
            setAnimateGifs(animateGifs)
            setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.chat_history_selection, 0)
            layoutParams = RecyclerView.LayoutParams(-1, -2).apply {
                val gap = (parent.resources.displayMetrics.density * 3f + 0.5f).toInt()
                setMargins(0, gap, 0, gap)
            }
        },
    )

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val chatMessage = synchronized(messages) { messages.getOrNull(position) } ?: return
        val row = chatMessage.id?.let(::replyRow)
            ?: v2Rows.getOrNull(position)
            ?: error("Missing Chat v2 row for message ${chatMessage.id}")
        holder.textView.setInteractionCallbacks(
            onMessageLongClick = null,
            onEmoteClick = v2EmoteClick,
            onGifClick = v2GifClick,
        )
        holder.textView.setReplyClickCallback { onReplyClick(chatMessage) }
        holder.textView.setMessageClickCallback {
            // Ordinary history-row taps only change selection; preview taps open the reply thread.
            val previous = selectedMessage
            selectedMessage = chatMessage.takeUnless(::isSelected)
            if (selectedMessage?.type == ChatMessage.SYSTEM_MESSAGE) retainedNotice = selectedMessage
            holder.textView.isSelected = selectedMessage != null
            setChatInteractionSelection(holder.textView, selectedMessage != null)
            messageClickListener?.invoke(selectedMessage, previous)
        }
        setChatInteractionSelection(holder.textView, isSelected(chatMessage))
        holder.textView.isSelected = isSelected(chatMessage)
        holder.textView.bind(if (type == ChatMessage.USER_MESSAGE) row.forUserCard(chatMessage, userId, userLogin) else row)
    }

    override fun getItemCount(): Int = synchronized(messages) { messages.size }

    fun updateV2Messages(sourceMessages: List<ChatMessage>, rows: List<ChatRowUiModel>) {
        val filteredMessages = sourceMessages.filterTo(ArrayList(), ::belongsToSelectedUser)
        val ids = filteredMessages.mapTo(HashSet()) { it.id }
        val nextRows = rows.filterTo(ArrayList()) { it.id.value in ids }
        // Keep the notice available for re-selection after it leaves the live timeline.
        val notice = retainedNotice
        if (notice != null && notice.id !in ids) {
            v2Rows.firstOrNull { it.id.value == notice.id }?.let { row ->
                filteredMessages.add(0, notice)
                nextRows.add(0, row)
            }
        }
        synchronized(messages) {
            messages.clear()
            messages.addAll(filteredMessages)
        }
        selectedMessage = selectedMessageId?.let { id -> filteredMessages.firstOrNull { it.id == id } }
            ?: selectedMessage
        v2Rows = nextRows
        notifyDataSetChanged()
    }

    private fun belongsToSelectedUser(message: ChatMessage): Boolean {
        if (type != ChatMessage.USER_MESSAGE) return message.type == type
        if (!userId.isNullOrBlank() && (message.userId == userId || message.replyParent?.userId == userId)) return true
        return !userLogin.isNullOrBlank() &&
            (message.userLogin.equals(userLogin, true) || message.replyParent?.userLogin.equals(userLogin, true))
    }

    private fun isSelected(message: ChatMessage): Boolean =
        isChatPopupMessageSelected(message, selectedMessageId, selectedMessage)

    inner class ViewHolder(val textView: ChatMessageTextView) : RecyclerView.ViewHolder(textView)
}
