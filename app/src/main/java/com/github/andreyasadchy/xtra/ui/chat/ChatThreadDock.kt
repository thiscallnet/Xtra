package com.github.andreyasadchy.xtra.ui.chat

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.OrientationHelper
import androidx.recyclerview.widget.RecyclerView
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.FragmentChatBinding
import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatRowUiModel

internal class ChatThreadDock(
    private val chat: FragmentChatBinding,
    private val changed: () -> Unit,
    private val reply: (ChatMessage) -> Unit,
) {
    private val panel = chat.threadDock
    private val density = panel.root.resources.displayMetrics.density
    private val buttonMargin = (chat.btnDown.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin
    private val threadLayout = LinearLayoutManager(panel.root.context)
    private val threadAxis = OrientationHelper.createVerticalHelper(threadLayout)
    private val counts = ThreadReplyCounts()
    private var expanded = false
    private var canReply = false
    val isOpen get() = panel.root.isVisible
    val focused get() = isOpen && expanded
    val adapter get() = panel.threadList.adapter as? ReplyClickedChatAdapter

    init {
        panel.threadList.layoutManager = threadLayout
        panel.threadTitle.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) updateTitle()
        }
        panel.threadList.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) = markVisibleRepliesRead()
        })
        panel.threadList.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> markVisibleRepliesRead() }
        panel.threadNewReplies.setOnClickListener {
            val source = adapter ?: return@setOnClickListener
            counts.clearUnread()
            updateIndicator()
            panel.threadList.scrollToPosition(source.itemCount - 1)
        }
        panel.threadList.itemAnimator = null
        panel.threadClose.setOnClickListener { close() }
        panel.threadExpand.setOnClickListener { expand(!expanded) }
        panel.threadReply.setOnClickListener {
            adapter?.selectedMessage?.let { message ->
                reply(message)
                close()
            }
        }
        bindHandle()
        chat.chatViewportFrame.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (isOpen) resize()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun bindHandle() {
        var down = 0f
        panel.threadTitle.setOnClickListener { expand(!expanded) }
        panel.threadTitle.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    down = event.rawY
                    view.parent.requestDisallowInterceptTouchEvent(true)
                }
                MotionEvent.ACTION_UP -> when {
                    event.rawY - down > 32 * density -> back()
                    down - event.rawY > 32 * density -> expand(true)
                    else -> view.performClick()
                }
            }
            true
        }
    }

    fun show(source: ReplyClickedChatAdapter, focus: Boolean, messaging: Boolean) {
        canReply = messaging
        panel.threadList.adapter = source
        counts.replace(source.messages, source.threadParentId, emptySet(), following = true)
        updateTitle()
        updateIndicator()
        source.messageClickListener = { _, previous ->
            source.messages.indexOfFirst { it.id == previous?.id }.takeIf { it >= 0 }?.let { source.notifyItemChanged(it) }
            updateReply(source)
        }
        updateReply(source)
        panel.root.isVisible = true
        expand(focus)
        source.messages.indexOfFirst { it.id == source.selectedMessage?.id }
            .takeIf { it >= 0 }?.let { panel.threadList.scrollToPosition(it) }
    }

    fun update(messages: List<ChatMessage>, rows: List<ChatRowUiModel>, arrivals: Set<String>) {
        val source = adapter ?: return
        val list = panel.threadList
        val first = threadLayout.findFirstVisibleItemPosition()
        val following = first != RecyclerView.NO_POSITION && !list.canScrollVertically(1) &&
            list.scrollState == RecyclerView.SCROLL_STATE_IDLE
        val anchorId = source.messages.getOrNull(first)?.id
        val offset = threadLayout.findViewByPosition(first)?.let { threadAxis.getDecoratedStart(it) - list.paddingTop }
        source.updateV2Messages(messages, rows)
        if (source.itemCount == 0) return close()
        counts.replace(source.messages, source.threadParentId, arrivals, following)
        updateTitle()
        updateIndicator()
        updateReply(source)
        if (following) {
            list.scrollToPosition(source.itemCount - 1)
        } else if (anchorId != null && offset != null) {
            // A page change or moderation can move the row being read.
            val position = source.messages.indexOfFirst { it.id == anchorId }
            if (position >= 0 && position != first) threadLayout.scrollToPositionWithOffset(position, offset)
        }
    }

    private fun updateTitle() = with(panel.threadTitle) {
        val replies = resources.getQuantityString(R.plurals.chat_thread_replies, counts.total, counts.total)
        val full = resources.getString(R.string.chat_thread) + " · " + replies
        val available = width - paddingLeft - paddingRight
        val label = when {
            available <= 0 || paint.measureText(full) <= available -> full
            paint.measureText(replies) <= available -> replies
            else -> counts.total.toString()
        }
        if (text != label) text = label
        contentDescription = full
    }

    private fun updateIndicator() = with(panel.threadNewReplies) {
        isVisible = counts.unread > 0
        if (isVisible) {
            text = resources.getQuantityString(R.plurals.chat_thread_new_replies, counts.unread, counts.unread)
        }
    }

    private fun markVisibleRepliesRead() {
        val list = panel.threadList
        if (counts.unread == 0 || list.hasPendingAdapterUpdates() || list.childCount == 0) return
        val previous = counts.unread
        if (!list.canScrollVertically(1)) {
            counts.clearUnread()
        } else {
            // A floating button can cover the last row, so count through the last unobscured reply.
            var last = threadLayout.findLastVisibleItemPosition()
            while (last >= 0 && (threadLayout.findViewByPosition(last)?.bottom ?: 0) > panel.threadNewReplies.top) last--
            counts.readThrough(last)
        }
        if (counts.unread != previous) updateIndicator()
    }

    private fun updateReply(source: ReplyClickedChatAdapter) {
        val selected = source.selectedMessage
        panel.threadReply.isVisible = canReply && selected != null && !selected.id.isNullOrBlank() &&
            (!selected.userId.isNullOrBlank() || !selected.userLogin.isNullOrBlank()) &&
            source.messages.any { it.id == selected.id }
    }

    private fun expand(value: Boolean) {
        expanded = value
        panel.threadExpand.rotation = if (value) 180f else 0f
        panel.threadExpand.contentDescription = panel.root.context.getString(
            if (value) R.string.player_exit_fullscreen else R.string.player_enter_fullscreen
        )
        resize()
        changed()
    }

    private fun resize() {
        val height = chat.chatViewportFrame.height
        val dock = (height / 2).coerceAtLeast((128 * density).toInt()).coerceAtMost(height)
        val inset = if (isOpen) dock else 0
        val target = if (expanded) height else dock
        if (panel.root.layoutParams.height != target) panel.root.updateLayoutParams { this.height = target }
        if ((chat.recyclerView.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin != inset) {
            val layout = chat.recyclerView.layoutManager as? LinearLayoutManager
            val first = layout?.findFirstVisibleItemPosition()
            if (layout != null && first != null && first >= 0 && chat.recyclerView.canScrollVertically(1)) {
                layout.findViewByPosition(first)?.let {
                    layout.scrollToPositionWithOffset(first, it.top - chat.recyclerView.paddingTop)
                }
            }
            chat.recyclerView.updateLayoutParams<ViewGroup.MarginLayoutParams> { bottomMargin = inset }
            chat.btnDown.updateLayoutParams<ViewGroup.MarginLayoutParams> { bottomMargin = buttonMargin + inset }
        }
        chat.recyclerView.importantForAccessibility = if (focused) View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    }

    fun back() {
        if (expanded) expand(false) else close()
    }

    fun close() {
        if (!isOpen) return
        panel.root.isVisible = false
        panel.threadList.adapter = null
        counts.clearUnread()
        updateIndicator()
        expand(false)
    }
}
