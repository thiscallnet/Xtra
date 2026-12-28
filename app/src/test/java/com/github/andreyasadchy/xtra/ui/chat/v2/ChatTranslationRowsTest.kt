package com.github.andreyasadchy.xtra.ui.chat.v2

import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessageId
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatPiece
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatRowUiModel
import com.github.andreyasadchy.xtra.ui.chat.v2.ui.ChatTranslationPositions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ChatTranslationRowsTest {
    @Test
    fun duplicatePositionsFollowEvictionsAndReinsertions() {
        val window = ArrayDeque(List(600) { ChatMessageId((it % 491).toString()) })
        val positions = ChatTranslationPositions(window)
        repeat(1500) { step ->
            val id = (step % 503).toString()
            val hits = mutableListOf<Int>()
            positions.forEachPosition(setOf(id, "missing"), hits::add)
            assertEquals(window.indices.filter { window[it].value == id }, hits)
            positions.evict(window.removeFirst())
            val next = ChatMessageId(((step * 3) % 503).toString())
            positions.add(next)
            window.addLast(next)
        }
    }

    @Test
    fun suffixPreservesFrozenBodyAndModerationRange() {
        val body = ChatPiece.Text("\nordinary text")
        val row = ChatRowUiModel(
            id = ChatMessageId("line"), channelId = "room", timestampText = null,
            pieces = listOf(body), background = 0, accessibilityText = "text",
            moderationPieceRange = 0..0, reply = null, source = null, isAction = false,
            translationColor = 123,
        )
        val translated = row.withTranslation("first", true)
        assertSame(translated, translated.withTranslation("first", true))
        val retry = translated.withTranslation("second", true)
        assertSame(body, retry.pieces.first())
        assertEquals(0..0, retry.moderationPieceRange)
        assertEquals(listOf(body, ChatPiece.Text("\nsecond", color = 123, italic = true)), retry.pieces)
        assertEquals(row, retry.withTranslation(null, true))
    }
}
