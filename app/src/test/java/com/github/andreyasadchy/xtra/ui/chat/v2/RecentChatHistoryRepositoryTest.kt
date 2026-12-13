package com.github.andreyasadchy.xtra.ui.chat.v2

import com.github.andreyasadchy.xtra.RecordingLookup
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
import com.github.andreyasadchy.xtra.ui.chat.v2.session.recentChatMessages
import com.github.andreyasadchy.xtra.ui.chat.v2.session.toV2
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecentChatHistoryRepositoryTest {
    @Test fun staleRecordingLookupNeverWaitsForTheOldNetworkOrSession() = runBlocking {
        withTimeout(5_000) {
            for (networkChanged in listOf(true, false)) {
                val started = CompletableDeferred<Unit>()
                val stopped = CompletableDeferred<Unit>()
                val lookup = RecordingLookup("42", this, settings = { "old" to emptyMap() }) { _, _, _ ->
                    started.complete(Unit)
                    try { awaitCancellation() } finally { stopped.complete(Unit) }
                }
                started.await()
                val result = if (networkChanged) lookup.takeIfMatching("new", emptyMap())
                    else lookup.takeIfMatching("old", mapOf("session" to "new"))
                assertEquals(null, result)
                stopped.await()
            }
        }
    }

    @Test fun tailIsVisibleBeforeBackfillAndMatchesCursorHistory() = runBlocking {
        for (rate in listOf(1, 3, 17)) {
            val comments = List(600 * rate) { VideoMessagesResponse.Comment(id = "$it", contentOffsetSeconds = it / rate) }
            var requests = 0
            var previewSize = 0
            val result = loadRecentChatTail(0, 600, enough = { it.size >= 100 }, preview = {
                previewSize = it.size
                assertEquals(comments.takeLast(it.size), it)
                assertEquals(1, requests)
            }) { offset, cursor ->
                requests++
                val from = offset?.times(rate) ?: cursor!!.toInt()
                val until = minOf(from + 50, comments.size)
                RecentChatHistoryPage(comments.subList(from, until), until < comments.size, until.toString())
            }
            assertEquals(if (rate < 5) rate * 15 else 0, previewSize)
            assertEquals(comments.takeLast(100), result.takeLast(100))
            assertTrue(requests <= 5)
        }
    }

    @Test fun failedSeekResumesNormalHistoryAndNeverSplicesDisjointPages() = runBlocking {
        val old = VideoMessagesResponse.Comment(id = "old", contentOffsetSeconds = 1)
        val current = VideoMessagesResponse.Comment(id = "current", contentOffsetSeconds = 599)
        for (fail in listOf(true, false)) {
            val result = loadRecentChatTail(0, 600, enough = { false }) { offset, _ ->
                if (offset == 585 && fail) error("seek failed")
                RecentChatHistoryPage(listOf(if (offset == 585 || fail) current else old), false, null)
            }
            assertEquals(listOf(current), result)
        }
    }

    @Test fun delayedReplayBackfillsThroughAnExactAnchorOrKeepsTheVerifiedTail() = runBlocking {
        val comments = List(595) { VideoMessagesResponse.Comment(id = "$it", contentOffsetSeconds = it) }
        for (fail in listOf(true, false)) {
            var requests = 0
            val result = loadRecentChatTail(0, 600, enough = { it.size >= 100 }) { offset, cursor ->
                requests++
                if (fail && requests == 2) error("older page unavailable")
                val from = offset ?: cursor!!.toInt()
                val until = minOf(from + 60, comments.size)
                RecentChatHistoryPage(comments.subList(from, until), until < comments.size, until.toString())
            }
            assertEquals(comments.takeLast(if (fail) 10 else 100), result.takeLast(100))
            assertTrue(requests <= 6)
        }
    }

    @Test fun historyLimitAppliesAfterTimestampAndIdChecks() {
        val comments = List(150) { VideoMessagesResponse.Comment(id = "$it", contentOffsetSeconds = it) }.reversed() +
            VideoMessagesResponse.Comment(id = "119", contentOffsetSeconds = 119) +
            VideoMessagesResponse.Comment(id = "", contentOffsetSeconds = 120)
        val rows = comments.recentChatMessages("42", vodStartMs = 0, now = 120_000)
        assertEquals((21..120).map { it.toString() }, rows.map { it.id.value })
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
