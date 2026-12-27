package com.github.andreyasadchy.xtra.ui.whispers

import com.github.andreyasadchy.xtra.model.twitchinbox.TwitchUserSummary
import com.github.andreyasadchy.xtra.model.twitchinbox.WhisperThread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import java.time.Instant

class WhisperRowsTest {
    private fun thread(id: String) =
        WhisperThread(id, TwitchUserSummary("peer$id", id, id, null), null, 0, false, null)

    @Test
    fun selectionAndFilteringKeepSubmittedSnapshotsIndependent() {
        val items = mutableListOf(thread("a"), thread("b"))
        val first = WhisperRows.Empty.updated(items, "peera")
        assertSame(first, first.updated(items.toList(), "peera"))
        val second = first.updated(items, "peerb")
        items.removeAt(0)
        val filtered = second.updated(items, "peerb")
        assertEquals(listOf(true, false), first.rows.map { it.selected })
        assertEquals(listOf(false, true), second.rows.map { it.selected })
        assertEquals(listOf(true), filtered.rows.map { it.selected })
        assertNull(filtered.currentItem("a"))
        assertEquals(thread("a"), first.currentItem("a"))
    }

    @Test
    fun clicksUseLatestUnreadStateAndForgetRemovedThreads() {
        val before = WhisperRows.Empty.updated(listOf(thread("a")), null)
        val unread = thread("a").copy(isUnread = true, unreadCount = 5, updatedAt = Instant.EPOCH)
        val latest = before.updated(listOf(unread), null)
        assertSame(unread, latest.currentItem("a"))
        assertNull(latest.updated(emptyList(), null).currentItem("a"))
    }
}
