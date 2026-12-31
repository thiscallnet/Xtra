package com.github.andreyasadchy.xtra.ui.chat.v2

import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogSnapshot
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.*
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatPiece
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatRowCompiler
import org.junit.Assert.*
import org.junit.Test

class CompactChatEventTest {
    private val compiler = ChatRowCompiler()
    private val catalog = ChatCatalogSnapshot(revision = 1)
    private val message = ChatMessage(
        id = ChatMessageId("event"), channelId = "room", timestampMs = 0,
        user = ChatUser("42", "reed", "Reed", null), badges = emptyList(),
        segments = listOf(ChatSegment.Text("GG team")), kind = ChatMessageKind.NOTICE,
        noticeType = "resub", subscription = ChatSubscription(tier = "1000", months = 6),
    )

    @Test fun communityGiftSpeechKeepsCountsAndUsesSingularOnlyForOne() {
        fun speech(count: Int?) = compiler.compile(message.copy(
            noticeType = "submysterygift",
            subscription = ChatSubscription(tier = "1000", giftCount = count, months = count),
        ), catalog).accessibilityText

        assertTrue(speech(1).contains("Reed gifted 1 Tier 1 subscription to the community."))
        assertTrue(speech(1).contains("for 1 month."))
        assertTrue(speech(2).contains("2 Tier 1 subscriptions to the community."))
        assertTrue(speech(2).contains("for 2 months."))
        assertTrue(speech(null).contains("gifted Tier 1 subscriptions"))
        assertTrue(speech(0).contains("gifted Tier 1 subscriptions"))
    }

    @Test fun resubKeepsOneInteractiveAuthorAndASeparateBody() {
        val row = compiler.compile(message, catalog)
        assertEquals("Reed", row.pieces.filterIsInstance<ChatPiece.Username>().single().value)
        val text = row.pieces.filterIsInstance<ChatPiece.Text>().joinToString("") { it.value }
        assertEquals(1, text.count { it == '\n' })
        assertTrue(text.substringBefore('\n').contains("6 months"))
        assertEquals("GG team", text.substringAfter('\n').trim())
    }

    @Test fun streakWithoutCommentKeepsItsCountAndPointsOnOneLogicalLine() {
        val row = compiler.compile(message.copy(
            noticeType = "watch_streak", subscription = null, watchStreakCount = 7,
            watchStreakPoints = 700, segments = emptyList(),
        ), catalog)
        val text = row.pieces.filterIsInstance<ChatPiece.Text>().joinToString("") { it.value }
        assertFalse(text.contains('\n'))
        assertTrue(text.contains("7-stream"))
        assertTrue(text.contains("+700"))
        assertEquals(2, row.pieces.filterIsInstance<ChatPiece.Icon>().size)
    }
}
