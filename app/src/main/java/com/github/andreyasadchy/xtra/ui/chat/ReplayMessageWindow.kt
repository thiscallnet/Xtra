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
                val previous = messages
                val tail = mutation.messages.map(convert)
                val size = previous.size - mutation.trimCount + tail.size
                messages = buildList(size) {
                    addAll(previous.subList(mutation.trimCount, previous.size))
                    addAll(tail)
                }
                revision = mutation.revision
                stable = mutation.messages.all { it.timestamp != null }
                return Update(messages, previous, ChatTimelineDelta.Append(tail, mutation.trimCount, size))
            }
        }

        val current = snapshot()
        messages = current.messages.map(convert)
        revision = current.revision
        catalogRevision = catalog
        // Without a timestamp the parser reads the clock for time and possibly ID.
        // A missing ID alone is stable because the legacy object and timestamp are retained.
        stable = current.messages.all { it.timestamp != null }
        return Update(messages)
    }
}
