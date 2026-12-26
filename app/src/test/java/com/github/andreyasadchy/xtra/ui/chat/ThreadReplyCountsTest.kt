package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import org.junit.Assert.assertEquals
import org.junit.Test

class ThreadReplyCountsTest {
    private val counts = ThreadReplyCounts()
    private fun rows(vararg ids: String) = ids.map { ChatMessage(id = it) }

    @Test fun countExcludesTheRootOnlyWhenPresent() {
        counts.replace(rows("a", "b"), "root", emptySet(), false)
        assertEquals(2, counts.total)
        counts.replace(rows("root", "a", "b"), "root", setOf("root"), false)
        assertEquals(2, counts.total)
        assertEquals(0, counts.unread)
        counts.replace(rows("root"), "root", emptySet(), false)
        assertEquals(0, counts.total)
    }

    @Test fun backfillAndDeletionRemapUnreadRowsWithoutGeneratingArrivals() {
        counts.replace(rows("a", "b", "c"), "root", setOf("b", "c", "another-thread"), false)
        assertEquals(2, counts.unread)
        counts.replace(rows("root", "a", "b", "c"), "root", emptySet(), false)
        counts.readThrough(1)
        assertEquals(2, counts.unread)
        counts.readThrough(2)
        assertEquals(1, counts.unread)
        counts.replace(rows("root", "a", "b"), "root", emptySet(), false)
        assertEquals(0, counts.unread)
    }

    @Test fun jumpAndFollowingDoNotCarryUnreadRepliesForward() {
        counts.replace(rows("a", "b"), "root", setOf("b"), false)
        counts.clearUnread()
        counts.replace(rows("a", "b", "c"), "root", setOf("c"), true)
        assertEquals(3, counts.total)
        assertEquals(0, counts.unread)
        counts.replace(rows("a", "b", "c"), "root", emptySet(), false)
        assertEquals(0, counts.unread)
    }
}
