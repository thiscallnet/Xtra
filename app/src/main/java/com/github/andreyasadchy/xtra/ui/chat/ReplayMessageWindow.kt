package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import com.github.andreyasadchy.xtra.ui.chat.ChatViewModel.ChatMutation
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessage as RenderMessage
import com.github.andreyasadchy.xtra.ui.chat.v2.session.ChatTimelineDelta

/** Owned by one STARTED collector. Published windows must remain immutable for renderer recovery. */
internal class ReplayMessageWindow(
    private val snapshot: () -> ChatViewModel.ChatSnapshot,
    private val convert: (ChatMessage) -> RenderMessage,
) {
    class Update(
        val messages: List<RenderMessage>,
        private val base: List<RenderMessage>? = null,
        val delta: ChatTimelineDelta = ChatTimelineDelta.Full,
    ) {
        // The renderer may have skipped a publication or replaced its external window.
        fun deltaFor(previous: List<RenderMessage>?): ChatTimelineDelta =
            if (previous === base) delta else ChatTimelineDelta.Full
    }

    private var revision = -1L
    private var catalogRevision: Long? = null
    private var messages = emptyList<RenderMessage>()
    private var stable = false

    fun update(mutation: ChatMutation?, catalog: Long, latestRevision: Long): Update? {
        if (catalogRevision == catalog && mutation != null) {
            // A snapshot can already include events still queued in the channel.
            if (mutation.revision <= revision && latestRevision == revision) return null
            if (mutation is ChatMutation.Append && mutation.revision == revision + 1 &&
                mutation.revision == latestRevision && mutation.trimCount in 0..messages.size && stable
            ) {
                return append(mutation.messages, mutation.trimCount, mutation.revision)
            }
        }

        val current = snapshot()
        // The channel may be behind the snapshot. Only reuse the prefix when
        // every revision since our last publication appended one retained row.
        val count = current.revision - revision
        if (stable && catalogRevision == catalog && mutation is ChatMutation.Append &&
            count in 2L..current.consecutiveAppends.toLong()
        ) {
            val retained = current.messages.size - count.toInt()
            if (retained in 1..messages.size) {
                val tail = current.messages.subList(retained, current.messages.size)
                if (tail.all { it.timestamp != null }) {
                    return append(tail, messages.size - retained, current.revision)
                }
            }
        }
        messages = current.messages.map(convert)
        revision = current.revision
        catalogRevision = catalog
        // Without a timestamp the parser reads the clock for time and possibly ID.
        // A missing ID alone is stable because the legacy object and timestamp are retained.
        stable = current.messages.all { it.timestamp != null }
        return Update(messages)
    }

    private fun append(rows: List<ChatMessage>, trim: Int, nextRevision: Long): Update {
        val previous = messages
        val tail = rows.map(convert)
        val size = previous.size - trim + tail.size
        messages = buildList(size) {
            addAll(previous.subList(trim, previous.size))
            addAll(tail)
        }
        revision = nextRevision
        stable = rows.all { it.timestamp != null }
        return Update(messages, previous, ChatTimelineDelta.Append(tail, trim, size))
    }
}
