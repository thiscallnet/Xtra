package com.github.andreyasadchy.xtra.ui.chat.v2

import com.github.andreyasadchy.xtra.ui.chat.v2.domain.*
import com.github.andreyasadchy.xtra.ui.chat.v2.session.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ChatScrollbackTest {
    private fun message(i: Int) = ChatMessage(
        id = ChatMessageId("message-$i"),
        channelId = "room",
        timestampMs = i.toLong(),
        user = ChatUser((i % 37).toString(), "viewer${i % 37}", "Viewer${i % 37}", null),
        badges = listOf(ChatBadgeRef("subscriber", "3")),
        segments = listOf(
            ChatSegment.Text("A chat message $i"),
            ChatSegment.Emote(ChatAssetSpec(ChatAssetKey("emote"), 32, 32, 28), "Kappa", false),
        ),
        kind = ChatMessageKind.CHAT,
        twitchType = TwitchChatMessageType.UserIntro,
    )

    @Test
    fun noticeOnlyDeleteKeepsSeparateNoticeOnAppendPath() = runTest {
        val store = ChatTimelineStore(backgroundScope, maxSize = 600, scrollbackLimit = 1500)
        val input = List(900, ::message)
        store.apply(TimelineOperation.Append(input))
        val initial = store.versionedSnapshot()
        val notice = message(901).copy(
            kind = ChatMessageKind.SYSTEM, user = null, badges = emptyList(), segments = emptyList(),
            systemText = "Message deleted",
        )
        val event = ChatEvent.Message(notice)

        store.accept(ChatEvent.Delete(input.last().id, "delete", 900))
        store.accept(event)

        val update = store.versionedSnapshotAfter(initial.version)
        assertEquals(initial.version + 1, update.version)
        assertEquals(initial.version, update.baseVersion)
        assertEquals(ChatTimelineDelta.Append(listOf(notice), 1, 600), update.delta)
        assertTrue(update.messages.isEmpty())
        store.accept(event)
        assertEquals(input.takeLast(599) + notice, store.snapshot())
    }

    @Test
    fun standaloneNoticeDeletesPreserveArchiveVersionAndLateHistory() = runTest {
        val store = ChatTimelineStore(backgroundScope, maxSize = 200, scrollbackLimit = 600)
        val input = List(500, ::message)
        store.apply(TimelineOperation.Append(input))
        val initial = store.versionedSnapshot()
        val anchor = input[100].id
        val page = store.readWindow(anchor, 50).page!!
        val late = message(501)

        store.accept(ChatEvent.Delete(anchor, "archived", 502))
        store.accept(ChatEvent.Delete(late.id, "late", 503))
        assertEquals(initial, store.versionedSnapshot())
        assertEquals(initial.version, store.versions.first())
        assertEquals(page, store.readWindow(anchor, 50).page)

        val notice = message(504).copy(kind = ChatMessageKind.NOTICE)
        store.accept(ChatEvent.Notice(notice, "notice", 504))
        val update = store.versionedSnapshotAfter(initial.version)
        assertEquals(ChatTimelineDelta.Append(listOf(notice), 1, 200), update.delta)
        store.apply(TimelineOperation.Reconcile(listOf(late)))
        assertEquals(listOf(late, notice), store.snapshot().takeLast(2))
    }

    @Test
    fun hideAndStrikeStillPublishFullUpdatesWithoutSeparateNotices() = runTest {
        val store = ChatTimelineStore(backgroundScope)
        val input = List(2, ::message)
        store.apply(TimelineOperation.Append(input))
        val initial = store.versionedSnapshot()
        store.accept(ChatEvent.Delete(input[0].id, "hide", 2, ChatModerationDisplayMode.HIDE))
        val hidden = store.versionedSnapshotAfter(initial.version)
        assertEquals(ChatTimelineDelta.Full, hidden.delta)
        assertEquals(listOf(input[1]), hidden.messages)

        store.accept(ChatEvent.Delete(input[1].id, "strike", 3, ChatModerationDisplayMode.STRIKETHROUGH))
        val struck = store.versionedSnapshotAfter(hidden.version)
        assertEquals(ChatTimelineDelta.Full, struck.delta)
        assertEquals(ChatUserClearReason.MESSAGE_DELETED, struck.messages.single().moderation?.reason)
    }

    @Test
    fun boundedArchiveRoundTripsAcrossBlocksAndLiveTail() = runTest {
        val store = ChatTimelineStore(backgroundScope, maxSize = 600, scrollbackLimit = 1500)
        val input = List(2701, ::message)
        store.apply(TimelineOperation.Append(input))
        assertEquals(input.takeLast(600), store.snapshot())
        val first = store.readWindow(input[1270].id, 300).page!!
        assertFalse(first.hasOlder)
        assertEquals(input.subList(1201, 1801), first.messages)
        assertEquals(input.subList(1900, 2500), store.readWindow(input[2200].id, 300).page!!.messages)
        assertNull(store.readWindow(input.last().id, 300).page)
        store.apply(TimelineOperation.Reconcile(input.takeLast(990)))
        assertEquals(input.takeLast(600), store.snapshot())
        assertEquals(first, store.readWindow(input[1270].id, 300).page)
    }

    @Test
    fun hidingFirstVisibleMessageKeepsReaderInMiddleOfArchive() = runTest {
        val store = ChatTimelineStore(backgroundScope, maxSize = 600, scrollbackLimit = 6000)
        val input = List(6000, ::message)
        store.apply(TimelineOperation.Append(input))
        val anchor = input[3500].id
        val previous = store.readWindow(anchor, 300).page!!
        store.apply(TimelineOperation.Delete(anchor, 7000, ChatModerationDisplayMode.HIDE))
        val (replacement, page) = store.readWindow(anchor, 300, previous)
        assertEquals(input[3501].id, replacement)
        assertEquals(replacement, page!!.messages[300].id)
        assertEquals(input[3499], page.messages[299])
        assertFalse(page.messages.any { it.id == anchor })

        store.apply(TimelineOperation.Delete(replacement, 7001, ChatModerationDisplayMode.HIDE))
        val afterBoth = store.readWindow(anchor, 300, previous)
        assertEquals(input[3499].id, afterBoth.anchor)
        assertEquals(afterBoth.anchor, afterBoth.page!!.messages[300].id)
    }

    @Test
    fun moderationAndGenerationChangesReachCompressedMessages() = runTest {
        val store = ChatTimelineStore(backgroundScope, maxSize = 200, scrollbackLimit = 600)
        val input = List(750, ::message)
        store.apply(TimelineOperation.Append(input))
        store.apply(TimelineOperation.Delete(input[160].id, 800, ChatModerationDisplayMode.STRIKETHROUGH))
        store.apply(TimelineOperation.Delete(input[161].id, 800, ChatModerationDisplayMode.HIDE))
        store.apply(TimelineOperation.ClearUser(
            "1", null, 800, ChatModeration(ChatUserClearReason.BAN), ChatModerationDisplayMode.HIDE,
        ))
        val page = store.readWindow(input[180].id, 100).page!!.messages
        assertEquals(ChatUserClearReason.MESSAGE_DELETED, page.first { it.id == input[160].id }.moderation?.reason)
        assertFalse(page.any { it.id == input[161].id || it.user?.id == "1" })
        store.apply(TimelineOperation.Clear(900))
        assertNull(store.readWindow(input[180].id, 100).page)
        store.apply(TimelineOperation.Replace(input))
        store.apply(TimelineOperation.Replace(emptyList()))
        assertNull(store.readWindow(input[180].id, 100).page)
    }

    @Test
    fun lateAutoModEventsUpdateOriginalArchivedRowWithoutDuplicatingIt() = runTest {
        val store = ChatTimelineStore(backgroundScope, maxSize = 200, scrollbackLimit = 600)
        val held = message(5).copy(autoModStatus = ChatAutoModStatus.HELD)
        store.apply(TimelineOperation.UpsertAutoMod(held))
        store.apply(TimelineOperation.Append(List(500) { message(it + 6) }))
        store.apply(TimelineOperation.UpsertAutoMod(held.copy(autoModStatus = ChatAutoModStatus.APPROVED)))
        assertEquals(ChatAutoModStatus.APPROVED, store.readWindow(held.id, 0).page!!.messages.first().autoModStatus)
        assertFalse(store.snapshot().any { it.id == held.id })
    }

    @Test
    fun expiredHeadAndDeltaCursorAdvanceIndependently() = runTest {
        val store = ChatTimelineStore(backgroundScope, maxSize = 600, scrollbackLimit = 3000)
        repeat(3500) { i -> store.apply(TimelineOperation.Append(listOf(message(i)))) }
        val snapshot = store.versionedSnapshot()
        val oldest = store.readWindow(message(600).id, 300).page!!
        assertEquals(500L, oldest.firstPosition)
        assertEquals(500, store.discarded.toInt())
        repeat(25) { i -> store.apply(TimelineOperation.Append(listOf(message(3500 + i)))) }
        val update = store.versionedSnapshotAfter(snapshot.version)
        val delta = update.delta as ChatTimelineDelta.Append
        assertEquals(25, delta.evictedCount)
        assertEquals(25, delta.messages.size)
        assertEquals(525L, store.discarded)
        assertEquals(message(525), store.readWindow(message(600).id, 300).page!!.messages.first())
        assertEquals(ChatTimelineDelta.Full, store.versionedSnapshotAfter(1).delta)
        assertTrue(update.messages.isEmpty())
    }

    @Test
    fun compressedBlocksStayBoundedOverLongSessions() {
        val archive = ChatScrollback(29400)
        repeat(60000) { archive.append(message(it)) }
        assertEquals(29400, archive.size)
        val page = archive.page(message(31000).id, 500, emptyList(), 600)!!
        assertEquals(message(30600), page.messages.first())
        assertEquals(message(31199), page.messages.last())
        println("Compressed payload bytes for 29400 synthetic messages: ${archive.compressedBytes}")
        assertTrue(archive.compressedBytes in 1..4_000_000)
    }
}
