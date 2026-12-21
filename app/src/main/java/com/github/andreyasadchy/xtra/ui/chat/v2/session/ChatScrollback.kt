package com.github.andreyasadchy.xtra.ui.chat.v2.session

import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessage
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessageId
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatModeration
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatModerationDisplayMode
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatUserClearReason
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream

internal data class ScrollbackPage(
    val messages: List<ChatMessage>,
    val hasOlder: Boolean,
    val firstPosition: Long,
)

/**
 * Owned by the timeline writer. Only the unfinished block and the live tail retain message
 * graphs. Blocks never leave this session, so no database, cleanup job or format migration
 * is needed. The compact indexes let most moderation events skip decompression entirely.
 */
internal class ChatScrollback(private val capacity: Int) {
    private class Block(messages: List<ChatMessage>) {
        val ids = messages.map { it.id }
        val users = messages.flatMap { listOfNotNull(it.user?.id, it.user?.login?.lowercase()) }
            .map { it.hashCode() }.toIntArray()
        val bytes: ByteArray

        init {
            val buffer = ByteArrayOutputStream()
            val deflater = Deflater(Deflater.BEST_SPEED)
            try {
                DeflaterOutputStream(buffer, deflater).use {
                    it.write(Json.encodeToString(messages).encodeToByteArray())
                }
            } finally {
                deflater.end()
            }
            bytes = buffer.toByteArray()
        }

        fun decode(): List<ChatMessage> = InflaterInputStream(bytes.inputStream()).use {
            Json.decodeFromString(it.readBytes().decodeToString())
        }
    }

    private val blocks = ArrayDeque<Block>()
    private val pending = ArrayList<ChatMessage>()
    private val ids = HashSet<ChatMessageId>()
    private var skipped = 0
    @Volatile var discarded = 0L
        private set
    val size get() = ids.size
    internal val compressedBytes get() = blocks.sumOf { it.bytes.size }

    fun clear() {
        blocks.clear()
        pending.clear()
        ids.clear()
        skipped = 0
        discarded = 0
    }

    operator fun contains(id: ChatMessageId) = id in ids

    fun append(message: ChatMessage) {
        if (capacity <= 0 || !ids.add(message.id)) return
        pending.add(message)
        if (pending.size == BLOCK_SIZE) {
            blocks.addLast(Block(pending))
            pending.clear()
        }
        while (size > capacity) {
            discarded++
            val first = blocks.firstOrNull()
            if (first == null) {
                ids.remove(pending.removeAt(0).id)
            } else {
                ids.remove(first.ids[skipped++])
                if (skipped == first.ids.size) {
                    blocks.removeFirst()
                    skipped = 0
                }
            }
        }
    }

    fun update(id: ChatMessageId, transform: (ChatMessage) -> ChatMessage) {
        if (id !in ids) return
        val recent = pending.indexOfFirst { it.id == id }
        if (recent >= 0) {
            pending[recent] = transform(pending[recent])
            return
        }
        for (i in blocks.indices) {
            val position = blocks[i].ids.indexOf(id)
            if (position < 0 || (i == 0 && position < skipped)) continue
            val messages = blocks[i].decode().toMutableList()
            val replacement = transform(messages[position])
            if (replacement != messages[position]) {
                messages[position] = replacement
                blocks[i] = Block(messages)
            }
            return
        }
    }

    fun delete(id: ChatMessageId, mode: ChatModerationDisplayMode) {
        if (id !in ids) return
        moderate(mode, ChatModeration(ChatUserClearReason.MESSAGE_DELETED), { id in it.ids }) { it.id == id }
    }

    fun clearUser(action: TimelineOperation.ClearUser) {
        val id = action.userId?.hashCode()
        val login = action.userLogin?.lowercase()?.hashCode()
        moderate(action.displayMode, action.moderation, { block -> block.users.any { it == id || it == login } }) {
            it.timestampMs <= action.atMs && ((action.userId != null && it.user?.id == action.userId) ||
                (action.userLogin != null && it.user?.login.equals(action.userLogin, ignoreCase = true)))
        }
    }

    private fun moderate(
        mode: ChatModerationDisplayMode,
        moderation: ChatModeration,
        candidate: (Block) -> Boolean,
        matches: (ChatMessage) -> Boolean,
    ) {
        if (mode == ChatModerationDisplayMode.NOTICE || size == 0) return
        fun update(message: ChatMessage): ChatMessage? = when {
            !matches(message) -> message
            mode == ChatModerationDisplayMode.HIDE -> {
                ids.remove(message.id)
                null
            }
            message.moderation != null -> message
            else -> message.copy(moderation = moderation)
        }
        for (i in blocks.indices.reversed()) {
            val block = blocks[i]
            if (!candidate(block)) continue
            val retained = block.decode().drop(if (i == 0) skipped else 0)
            val updated = retained.mapNotNull(::update)
            if (retained == updated) continue
            if (i == 0) skipped = 0
            if (updated.isEmpty()) blocks.removeAt(i) else blocks[i] = Block(updated)
        }
        val updated = pending.mapNotNull(::update)
        pending.clear()
        pending.addAll(updated)
    }

    // Return null when the normal live window already covers the requested range.
    fun page(anchor: ChatMessageId, before: Int, tail: List<ChatMessage>, limit: Int): ScrollbackPage? {
        if (size == 0) return null
        val inTail = tail.indexOfFirst { it.id == anchor }
        var index = if (inTail >= 0) size + inTail else -1
        if (index < 0 && anchor in ids) {
            var offset = -skipped
            for (block in blocks) {
                val position = block.ids.indexOf(anchor)
                if (position >= 0 && offset + position >= 0) {
                    index = offset + position
                    break
                }
                offset += block.ids.size
            }
            if (index < 0) index = offset + pending.indexOfFirst { it.id == anchor }
        }
        val start = (index - before.coerceIn(0, limit)).coerceAtLeast(0)
        if (start >= size) return null
        val result = ArrayList<ChatMessage>(limit)
        var skip = start + skipped
        fun add(source: List<ChatMessage>) {
            val count = minOf(source.size - skip, limit - result.size)
            if (count > 0) result.addAll(source.subList(skip, skip + count))
            skip = (skip - source.size).coerceAtLeast(0)
        }
        for (block in blocks) {
            if (result.size == limit) break
            if (skip >= block.ids.size) skip -= block.ids.size else add(block.decode())
        }
        add(pending)
        add(tail)
        return ScrollbackPage(result, start > 0, discarded + start)
    }

    private companion object {
        const val BLOCK_SIZE = 128
    }
}
