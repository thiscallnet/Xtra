package com.github.andreyasadchy.xtra.ui.chat.v2

import com.github.andreyasadchy.xtra.model.gql.video.VideoMessagesResponse
import com.github.andreyasadchy.xtra.model.gql.video.nextCursor
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessage
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessageId
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessageKind
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatSegment
import com.github.andreyasadchy.xtra.ui.chat.v2.session.LiveChatSessionSpec
import com.github.andreyasadchy.xtra.ui.chat.v2.session.RecentChatHistoryPage
import com.github.andreyasadchy.xtra.ui.chat.v2.session.RecentChatHistoryRepository
import com.github.andreyasadchy.xtra.ui.chat.v2.session.RecentChatHistorySource
import com.github.andreyasadchy.xtra.ui.chat.v2.session.paginateRecentChatPages
import com.github.andreyasadchy.xtra.ui.chat.v2.session.loadRecentChatTail
import com.github.andreyasadchy.xtra.ui.chat.v2.session.toV2
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecentChatHistoryRepositoryTest {
    @Test fun busyRoomSkipsOldPagesButResumesOriginalCursorForAShortTail() = runBlocking {
        val first = List(50) { VideoMessagesResponse.Comment(id = "$it", contentOffsetSeconds = it) }
        for (size in listOf(100, 99, 0)) {
            val calls = mutableListOf<Pair<Int?, String?>>()
            val tail = List(size) { VideoMessagesResponse.Comment(id = "tail$it", contentOffsetSeconds = 500 + it) }
            val result = loadRecentChatTail(0, 600, enough = { it.size >= 100 }) { offset, cursor ->
                calls += offset to cursor
                if (offset == 0) RecentChatHistoryPage(first, true, "next")
                else if (size == 0 && cursor == null) error("seek failed")
                else RecentChatHistoryPage(tail, false, null)
            }
            assertEquals(if (size == 100) tail else first + tail, result)
            assertEquals(if (size == 100) 2 else 3, calls.size)
            if (size != 100) assertEquals(null to "next", calls.last())
        }
    }

    private val spec = LiveChatSessionSpec("42", "channel", streamId = "stream")
    private val message = ChatMessage(
        id = ChatMessageId("message"), channelId = "42", timestampMs = 1,
        user = null, badges = emptyList(), segments = listOf(ChatSegment.Text("hello")),
        kind = ChatMessageKind.CHAT,
    )

    @Test fun twitchTimeoutFallsBackToRobotty() = runBlocking {
        val result = RecentChatHistoryRepository(
            twitch = RecentChatHistorySource { delay(50); listOf(message) },
            robotty = RecentChatHistorySource { listOf(message) },
            log = {},
            twitchTimeoutMs = 1,
            robottyTimeoutMs = 100,
        ).load(spec)
        assertEquals(listOf(message), result)
    }

    @Test fun gqlFragmentsKeepTheirEmotePositions() {
        val comment = VideoMessagesResponse.Comment(
            id = "gql-message",
            createdAt = "2026-09-03T10:00:00Z",
            message = VideoMessagesResponse.Message(
                fragments = listOf(
                    VideoMessagesResponse.Fragment(text = "hello "),
                    VideoMessagesResponse.Fragment(text = "Kappa", emote = VideoMessagesResponse.Emote("25")),
                    VideoMessagesResponse.Fragment(text = " world"),
                ),
            ),
        )
        val normalized = comment.toV2("42")!!
        assertEquals("hello Kappa world", normalized.rawText)
        assertEquals(3, normalized.segments.size)
        assertEquals("hello ", (normalized.segments[0] as ChatSegment.Text).text)
        assertEquals("Kappa", (normalized.segments[1] as ChatSegment.Emote).fallbackText)
        assertEquals(" world", (normalized.segments[2] as ChatSegment.Text).text)
    }

    @Test fun paginationExhaustionIsIncompleteAndFallsBackToRobotty() = runBlocking {
        var robottyCalled = false
        val result = RecentChatHistoryRepository(
            twitch = RecentChatHistorySource {
                val pagination = paginateRecentChatPages(
                    initialOffsetSeconds = 100,
                    maxPages = 2,
                    load = { _, cursor ->
                        RecentChatHistoryPage(
                            items = listOf(cursor ?: "page-1"),
                            hasNextPage = true,
                            nextCursor = "next-${cursor ?: "page-1"}",
                        )
                    },
                    isAtLiveEdge = { false },
                )
                assertTrue(!pagination.reachedLiveEdge)
                emptyList()
            },
            robotty = RecentChatHistorySource { robottyCalled = true; listOf(message) },
            log = {},
        ).load(spec)

        assertTrue(robottyCalled)
        assertEquals(listOf(message), result)
    }
}
