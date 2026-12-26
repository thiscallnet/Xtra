package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.model.chat.ChatMessage

/** The renderer supplies unique rows. Keep unread IDs across paging and remap their positions. */
internal class ThreadReplyCounts {
    private var unreadPositions = mutableMapOf<String, Int>()
    var total = 0
        private set
    val unread get() = unreadPositions.size

    fun replace(messages: List<ChatMessage>, root: String?, arrivals: Set<String>, following: Boolean) {
        val pending = mutableMapOf<String, Int>()
        total = 0
        messages.forEachIndexed { index, message ->
            val id = message.id ?: return@forEachIndexed
            if (id == root) return@forEachIndexed
            total++
            if (!following && (id in arrivals || id in unreadPositions)) pending[id] = index
        }
        unreadPositions = pending
    }

    fun readThrough(position: Int) {
        unreadPositions.values.removeAll { it <= position }
    }

    fun clearUnread() = unreadPositions.clear()
}
