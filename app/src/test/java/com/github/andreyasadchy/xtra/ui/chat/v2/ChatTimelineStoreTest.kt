package com.github.andreyasadchy.xtra.ui.chat.v2

import com.github.andreyasadchy.xtra.ui.chat.v2.domain.*
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatModerationDisplayMode.*
import com.github.andreyasadchy.xtra.ui.chat.v2.session.ChatTimelineStore
import com.github.andreyasadchy.xtra.ui.chat.v2.session.TimelineOperation
import com.github.andreyasadchy.xtra.ui.chat.v2.session.TimelineOperation.ClearUser
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

class ChatTimelineStoreTest {
    private fun message(index: Int, id: String?, login: String?, time: Long) = ChatMessage(
        id = ChatMessageId("message-$index"),
        channelId = "room",
        timestampMs = time,
        user = ChatUser(id, login, null, null),
        badges = emptyList(),
        segments = emptyList(),
        kind = ChatMessageKind.CHAT,
    )

    private fun clear(id: String?, login: String?, time: Long, mode: ChatModerationDisplayMode, seconds: Int = 1) =
        ClearUser(id, login, time, ChatModeration(ChatUserClearReason.TIMEOUT, seconds), mode)

    // Reference the original linear scans independently of the index and its key normalization.
    private fun scan(clears: List<ClearUser>, messages: List<ChatMessage>): List<ChatMessage> {
        val retained = clears.filter { it.displayMode != NOTICE && (it.userId != null || it.userLogin != null) }
            .takeLast(4096)
        return messages.mapNotNull { message ->
            val matches = retained.filter {
                message.timestampMs <= it.atMs &&
                    ((it.userId != null && it.userId == message.user?.id) ||
                        (it.userLogin != null && message.user?.login?.equals(it.userLogin, ignoreCase = true) == true))
            }
            when {
                matches.any { it.displayMode == HIDE } -> null
                message.moderation != null -> message
                else -> message.copy(moderation = matches.lastOrNull()?.moderation)
            }
        }
    }

    @Test
    fun lateHistoryMatchesLinearScanAcrossKeysAndTimeBoundaries() = runTest {
        val store = ChatTimelineStore(backgroundScope)
        val clears = listOf(
            clear("Id", "other", 100, STRIKETHROUGH, 1),
            clear("other", "VIEWER", 60, STRIKETHROUGH, 2),
            clear("Id", null, 50, HIDE),
            clear("Id", null, 55, STRIKETHROUGH, 3),
            clear(null, "viewer", 49, HIDE),
            clear(null, "\u0130", 70, STRIKETHROUGH, 4),
            clear(null, "\u03c2", 70, HIDE),
            clear(null, "Viewer", 200, NOTICE),
        )
        clears.forEach { store.apply(it) }
        val messages = listOf(
            message(0, "Id", "viewer", 50),
            message(1, "Id", "VIEWer", 51),
            message(2, "Id", "viewer", 60),
            message(3, "Id", "viewer", 61),
            message(4, "id", "unrelated", 45),
            message(5, null, "i", 70),
            message(6, null, "\u03c3", 70),
            message(7, "Id", "viewer", 52).copy(moderation = ChatModeration(ChatUserClearReason.BAN)),
            message(8, "Id", "viewer", 101),
            message(9, "other", "viewer", 49),
        )
        store.apply(TimelineOperation.Append(messages.take(5)))
        store.apply(TimelineOperation.Prepend(messages.drop(5)))
        assertEquals(scan(clears, messages.drop(5) + messages.take(5)), store.snapshot())
        store.apply(TimelineOperation.Replace(emptyList()))
        store.apply(TimelineOperation.Reconcile(messages))
        assertEquals(messages.sortedBy { it.timestampMs }, store.snapshot())
    }

    @Test
    fun disorderedReconciliationMatchesLinearScanWithRepeatedClears() = runTest {
        val random = Random(26)
        val store = ChatTimelineStore(backgroundScope)
        val clears = List(512) { i ->
            clear(
                if (i % 3 == 0) null else random.nextInt(80).toString(),
                if (i % 3 == 1) null else "User${random.nextInt(80)}",
                random.nextLong(100),
                if (i % 7 == 0) HIDE else STRIKETHROUGH,
                i + 1,
            )
        }
        clears.forEach { store.apply(it) }
        val messages = List(500) { i ->
            message(i, random.nextInt(120).toString(), "user${random.nextInt(120)}", random.nextLong(100))
        }
        store.apply(TimelineOperation.Append(messages.take(40)))
        store.apply(TimelineOperation.Reconcile(messages))
        assertEquals(scan(clears, messages).sortedBy { it.timestampMs }, store.snapshot())
    }

    @Test
    fun fifoEvictsOneDuplicateFromBothKeysAndKeepsClearsAcrossGlobalClear() = runTest {
        val store = ChatTimelineStore(backgroundScope)
        val duplicate = clear("id", "Login", 20, HIDE)
        val clears = mutableListOf(duplicate, duplicate)
        repeat(4094) { clears += clear("other-$it", null, 30, STRIKETHROUGH) }
        clears.forEach { store.apply(it) }
        repeat(2) { round ->
            val next = clear(null, "unrelated-$round", 40, HIDE)
            clears += next
            store.apply(next)
            store.apply(TimelineOperation.Clear(0))
            val messages = listOf(message(0, "id", null, 20), message(1, null, "LOGIN", 20))
            store.apply(TimelineOperation.Reconcile(messages))
            assertEquals(scan(clears, messages), store.snapshot())
        }
    }
}
