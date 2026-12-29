package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import com.github.andreyasadchy.xtra.model.chat.VideoChatMessage
import com.github.andreyasadchy.xtra.repository.GraphQLRepository
import com.github.andreyasadchy.xtra.util.C
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class ChatReplayManagerTest {
    @Test
    fun quietChatAndShortRetriesStaySilent() = runTest {
        var visible = false
        val notice = ReplayRetryNotice(this) { visible = it }
        notice.bufferDrained()
        delay(10_000)
        assertEquals(false, visible)

        notice.failed(hasBufferedMessages = false)
        delay(1_999)
        assertEquals(false, visible)
        notice.reset()
        delay(10_000)
        assertEquals(false, visible)
    }

    @Test
    fun failedPrefetchWaitsForBufferToDrainAndRetriesDoNotRestartTheDelay() = runTest {
        val changes = mutableListOf<Boolean>()
        val notice = ReplayRetryNotice(this) { changes += it }
        notice.failed(hasBufferedMessages = true)
        delay(10_000)
        notice.bufferDrained()
        delay(1_000)
        notice.failed(hasBufferedMessages = false)
        assertEquals(emptyList<Boolean>(), changes)
        delay(1_001)
        assertEquals(listOf(true), changes)
        notice.failed(hasBufferedMessages = false)
        delay(5_000)
        notice.reset()
        assertEquals(listOf(true, false), changes)
    }

    @Test
    fun disjointWindowsKeepUnseenIdsAtEqualTimestampsAndWholeSecondOffsets() {
        for (timestamp in listOf("2026-10-07T00:00:42.500Z", null)) {
            fun message(id: String) = VideoChatMessage(
                id, 42, timestamp, null, null, null, null, null, null, null, null,
            )
            val window = ReplayWindow(42)
            window.append(listOf(message("a"), message("b")), requestedSecond = 42)
            val next = window.append(listOf(message("a"), message("c")), requestedSecond = 43)
            assertEquals(listOf("c"), next.map { it.id })
            val later = window.append(listOf(message("b"), message("d")), requestedSecond = 44)
            assertEquals(listOf("d"), later.map { it.id })
        }
    }

    @Test
    fun disjointWindowsDiscardOlderRowsButKeepLaterMessagesInTheSameSecond() {
        fun message(id: String, millis: Int) = VideoChatMessage(
            id, 42, "2026-10-07T00:00:42.${millis}Z", null, null, null, null, null, null, null, null,
        )
        val window = ReplayWindow(40)
        window.append(listOf(message("last", 500)), requestedSecond = 40)
        assertEquals(43, window.nextSecond)
        val fresh = window.append(listOf(message("old", 450), message("next", 650)), requestedSecond = 43)
        assertEquals(listOf("next"), fresh.map { it.id })
        assertEquals(44, window.nextSecond)
    }

    @Test
    fun frozenClockAtHighSpeedYieldsUntilDueAndStopsPollingOnCancellation() = runTest(timeout = 5.seconds) {
        val client = replayClient(CopyOnWriteArrayList()) {
            page("now", "next", "tie", more = false, offset = 0, remainingOffset = 1)
        }
        val json = Json { ignoreUnknownKeys = true }
        val repository = GraphQLRepository(lazy { null }, lazy { error("Unused transport") }, lazy { client }, json)
        val received = Channel<String?>(Channel.UNLIMITED)
        var position = 993L
        var reads = 0
        val manager = ChatReplayManager(C.OKHTTP, emptyMap(), repository, json, "fixture", null, 0L,
            {
                check(++reads < 100) { "Timer stopped yielding" }
                position
            }, { 8f }, this,
            object : ChatReplayManager.Listener {
                override suspend fun onChatMessage(message: ChatMessage) { received.send(message.id) }
            })
        try {
            manager.start()
            assertEquals("now", received.receive())
            delay(10)
            assertEquals(true, received.tryReceive().isFailure)
            position = 999L
            manager.updateSpeed(2f)
            delay(10)
            assertEquals(true, received.tryReceive().isFailure)
            position = 1_000L
            assertEquals("next", received.receive())
            assertEquals("tie", received.receive())
            position = 999L
            manager.updatePosition(position)
            assertEquals("now", received.receive())
            manager.stop()
            val stopped = reads
            delay(10)
            assertEquals(stopped, reads)
            assertEquals(true, received.tryReceive().isFailure)
        } finally {
            manager.stop()
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test
    fun pausedSkipDoesNotDrainSkippedPagesOrReleaseFutureComments() = runTest(timeout = 5.seconds) {
        val requests = CopyOnWriteArrayList<String>()
        val client = replayClient(requests) { key ->
            when (key) {
                "30608" -> page("before", *Array(25) { "skipped$it" }, offset = 30608, remainingOffset = 30609)
                "30618" -> page("paused", "future", more = false, offset = 30618, remainingOffset = 30619, skew = -5)
                else -> error("Unexpected request $key")
            }
        }
        val json = Json { ignoreUnknownKeys = true }
        val repository = GraphQLRepository(lazy { null }, lazy { error("Unused transport") }, lazy { client }, json)
        val received = Channel<String?>(Channel.UNLIMITED)
        var position = 30_608_000L
        val manager = ChatReplayManager(C.OKHTTP, emptyMap(), repository, json, "fixture",
            Instant.parse("2026-10-07T00:00:00Z").toEpochMilliseconds(), 0L,
            { position }, { 1f }, this, object : ChatReplayManager.Listener {
                override suspend fun onChatMessage(message: ChatMessage) { received.send(message.id) }
            })
        try {
            manager.start()
            assertEquals("before", received.receive())
            position += 10_000
            manager.updatePosition(position)
            assertEquals("paused", received.receive())
            assertEquals(listOf("30608", "30618"), requests)
            delay(1_100) // Advance the replay ticker while the player position stays fixed.
            assertEquals(true, received.tryReceive().isFailure)
            position += 1_000
            manager.updatePosition(position)
            assertEquals("future", received.receive())
        } finally {
            manager.stop()
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test
    fun rejectedCursorUsesOverlappingTimeWindowsUntilEnd() = runBlocking {
        val requests = CopyOnWriteArrayList<String>()
        val client = replayClient(requests) { key ->
            when (key) {
                "10" -> page("first", "boundary")
                "boundary" -> """{"errors":[{"message":"failed integrity check"}]}"""
                "11" -> page("first", "boundary")
                "12" -> page("boundary", "new", more = false)
                "0" -> page("first", more = false, offset = 0)
                else -> error("Unexpected request $key")
            }
        }
        val json = Json { ignoreUnknownKeys = true }
        val repository = GraphQLRepository(
            httpEngine = lazy { null },
            httpExecutor = lazy { error("Unused transport") },
            okHttpClient = lazy { client },
            json = json,
        )
        val received = Channel<String?>(Channel.UNLIMITED)
        var position = 10_000L
        val manager = ChatReplayManager(C.OKHTTP, emptyMap(), repository, json, "fixture", null, 0L,
            { position }, { 1f }, this, object : ChatReplayManager.Listener {
                override suspend fun onChatMessage(message: ChatMessage) { received.send(message.id) }
            })
        try {
            manager.start()
            val ids = withTimeout(5_000L) { List(3) { received.receive() } }
            assertEquals(listOf("first", "boundary", "new"), ids)
            assertEquals(listOf("10", "boundary", "boundary", "11", "12"), requests)
            // A backward seek starts a fresh window and must allow previously seen rows again.
            position = 0L
            manager.updatePosition(position)
            assertEquals("first", withTimeout(5_000L) { received.receive() })
            assertEquals("0", requests.last())
        } finally {
            manager.stop()
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test
    fun seekRestoresOnlyPastRowsAndReusesVisitedPage() = runBlocking {
        val requests = CopyOnWriteArrayList<String>()
        val client = replayClient(requests) { key ->
            when (key) {
                "0" -> page("start", more = false, offset = 0)
                "200" -> page("future", more = false, offset = 205)
                "350" -> page("current", more = false, offset = 350)
                "348" -> throw java.io.IOException("No history available")
                "80" -> page("past", "future", more = false, offset = 195, remainingOffset = 205)
                else -> error("Unexpected request $key")
            }
        }
        val json = Json { ignoreUnknownKeys = true }
        val repository = GraphQLRepository(lazy { null }, lazy { error("Unused transport") }, lazy { client }, json)
        val received = Channel<String?>(Channel.UNLIMITED)
        var position = 0L
        val manager = ChatReplayManager(C.OKHTTP, emptyMap(), repository, json, "fixture", null, 0L,
            { position }, { 1f }, this, object : ChatReplayManager.Listener {
                override suspend fun onChatMessage(message: ChatMessage) { received.send(message.id) }
            })
        try {
            manager.start()
            assertEquals("start", withTimeout(5_000) { received.receive() })
            for (target in listOf(100_000L, 200_000L)) {
                position = target
                manager.updatePosition(position)
            }
            assertEquals("past", withTimeout(5_000) { received.receive() })
            position = 0
            manager.updatePosition(position)
            assertEquals("start", withTimeout(5_000) { received.receive() })
            position = 200_000
            manager.updatePosition(position)
            assertEquals("past", withTimeout(5_000) { received.receive() })
            assertEquals(true, received.tryReceive().isFailure)
            assertEquals(listOf("0", "200", "80"), requests)
            position = 350_000
            manager.updatePosition(position)
            assertEquals("current", withTimeout(5_000) { received.receive() })
            assertEquals(listOf("348", "348"), requests.takeLast(2))
        } finally {
            manager.stop()
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test
    fun rewindEnrichesCachedStartupPageWithoutRefetchingDestination() = runBlocking {
        val requests = CopyOnWriteArrayList<String>()
        val client = replayClient(requests) { key ->
            when (key) {
                "350" -> page("landing", more = false, offset = 350)
                "348" -> page("earlier", "landing", more = false, offset = 349, remainingOffset = 350)
                "500" -> page("later", more = false, offset = 500)
                "498" -> page("later", more = false, offset = 500)
                else -> error("Unexpected request $key")
            }
        }
        val json = Json { ignoreUnknownKeys = true }
        val repository = GraphQLRepository(lazy { null }, lazy { error("Unused transport") }, lazy { client }, json)
        var position = 350_000L
        val received = Channel<String?>(Channel.UNLIMITED)
        val manager = ChatReplayManager(C.OKHTTP, emptyMap(), repository, json, "fixture", null, 0L,
            { position }, { 1f }, this, object : ChatReplayManager.Listener {
                override suspend fun onChatMessage(message: ChatMessage) { received.send(message.id) }
            })
        try {
            withTimeout(5_000) {
                manager.start()
                assertEquals("landing", received.receive())
                repeat(2) {
                    position = 500_000L
                    manager.updatePosition(position)
                    assertEquals("later", received.receive())
                    position = 350_000L
                    manager.updatePosition(position)
                    assertEquals("earlier", received.receive())
                    assertEquals("landing", received.receive())
                }
            }
            assertEquals(listOf("350", "500", "498", "348"), requests)
        } finally {
            manager.stop()
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test
    fun localIndexMatchesStableSortAndLinearSeeksAcrossMissingRowsAndTies() {
        val ordered = List<Long?>(240) { if (it % 5 == 0) null else it / 3L - 20 }
        val cases = listOf(
            emptyList(),
            listOf(null, Long.MAX_VALUE, null),
            ordered.filterNotNull() + listOf(null, Long.MAX_VALUE),
            ordered + listOf(Long.MAX_VALUE, 100L, null),
            ordered + listOf(null, Long.MIN_VALUE, 0L, Long.MAX_VALUE, -1L),
        )
        for (offsets in cases) {
            val times = offsets.map { it ?: Long.MAX_VALUE }
            val expected = times.indices.sortedBy { times[it] }
            var reads = 0
            val index = ReplayIndex(offsets.size) {
                reads++
                offsets[it]
            }
            val playable = times.filter { it != Long.MAX_VALUE }
            assertEquals(playable.size, index.size)
            assertEquals(expected, times.indices.map(index::row))
            assertEquals(times.sorted(), times.indices.map(index::time))
            for (position in (-25L..105L) + listOf(Long.MIN_VALUE, Long.MAX_VALUE)) {
                val due = playable.count { it <= position }
                assertEquals((due - REPLAY_CONTEXT_ROWS).coerceAtLeast(0), index.contextStart(position))
            }
            assertEquals("Seeks must reuse the parsed offsets", offsets.size, reads)
        }
    }

    @Test
    fun downloadedReplayRestoresBoundedHistoryAtTrimmedStartAndOnRewind() = runBlocking {
        val received = Channel<String?>(Channel.UNLIMITED)
        var position = 50_000L
        val manager = ChatReplayManagerLocal(null, { position }, { 1f }, this,
            object : ChatReplayManager.Listener {
                override suspend fun onReplayMessage(message: ChatMessage, positionMs: Long) {
                    assertEquals(message.id!!.toLong() * 1000 - 10_000L, positionMs)
                    received.send(message.id)
                }
            })
        try {
            manager.startLoad()
            manager.setMessages(emptyList(), (0..100).map {
                VideoChatMessage("$it", it, null, null, null, null, null, null, null, null, null)
            }, 10_000L)
            assertEquals((21..60).map { "$it" }, withTimeout(5_000) { List(40) { received.receive() } })
            position = 0
            manager.updatePosition(position)
            assertEquals((0..10).map { "$it" }, withTimeout(5_000) { List(11) { received.receive() } })
            assertEquals(true, received.tryReceive().isFailure)
        } finally {
            manager.stop()
        }
    }

    private fun replayClient(requests: MutableList<String>, respond: (String) -> String) = OkHttpClient.Builder().addInterceptor { chain ->
        val body = Buffer().also { chain.request().body!!.writeTo(it) }.readUtf8()
        val variables = Json.parseToJsonElement(body).jsonObject.getValue("variables").jsonObject
        val key = listOf("offset", "contentOffsetSeconds", "after", "cursor").firstNotNullOf {
            variables[it]?.jsonPrimitive?.contentOrNull
        }
        requests += key
        val response = respond(key)
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(response.toResponseBody("application/json".toMediaType())).build()
    }.build()

    private fun page(vararg ids: String, more: Boolean = true, offset: Int = 10, remainingOffset: Int = offset, skew: Int = 0): String {
        val edges = ids.withIndex().joinToString(",") { (index, id) ->
            val second = if (index == 0) offset else remainingOffset
            val created = Instant.fromEpochSeconds(Instant.parse("2026-10-07T00:00:00Z").epochSeconds + second + skew)
            """{"cursor":"$id","node":{"__typename":"VideoComment","id":"$id",
                "contentOffsetSeconds":$second,"createdAt":"$created","commenter":null,
                "message":{"__typename":"VideoCommentMessage","fragments":[],"userBadges":[],"userColor":null}}}"""
        }
        return """{"data":{"video":{"__typename":"Video","comments":{"__typename":"VideoCommentConnection",
            "edges":[$edges],"pageInfo":{"__typename":"PageInfo","hasNextPage":$more}}}}}"""
    }
}
