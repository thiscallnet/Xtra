package com.github.andreyasadchy.xtra.ui.multiview.chat

import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessage
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessageId
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessageKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class CombinedChatSnapshotTest {
    private fun row(index: Int): CombinedChatMessage {
        val channel = "channel-${index % 2}"
        val message = ChatMessage(
            ChatMessageId(index.toString()), channel, index.toLong(), null,
            emptyList(), emptyList(), kind = ChatMessageKind.CHAT,
        )
        return CombinedChatMessage(channel, channel, message, index.toLong(), 1L)
    }

    @Test fun fullTimelineReusesUnchangedRowsAndKeepsTheOldSnapshotStable() {
        val rows = List(500, ::row)
        val timeline = rows.associateWith { it }.toMutableMap()
        val first = timeline.snapshotRows(null) { 1L }
        first.forEachIndexed { index, item -> assertSame(rows[index], item) }
        val update = timeline.snapshotRows(null) { if (it == "channel-1") 2L else 1L }
        assertSame(first[0], update[0])
        assertEquals(2L, update[1].renderGeneration)
        assertEquals(1L, first[1].renderGeneration)
        val repeated = timeline.snapshotRows(null) { if (it == "channel-1") 2L else 1L }
        repeated.forEachIndexed { index, item -> assertSame(update[index], item) }
    }

    @Test fun filterKeepsOrderAndDoesNotInspectUnrelatedSessions() {
        val rows = List(5, ::row)
        val filtered = rows.associateWith { it }.toMutableMap().snapshotRows("channel-1") { assertEquals("channel-1", it); null }
        assertEquals(listOf(rows[1], rows[3]), filtered)
    }
}
