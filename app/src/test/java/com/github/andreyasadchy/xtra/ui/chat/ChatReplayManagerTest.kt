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
    fun pausedSkipDoesNotDrainSkippedPagesOrReleaseFutureComments() = runBlocking {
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
            assertEquals("before", withTimeout(5_000) { received.receive() })
            position += 10_000
            manager.updatePosition(position)
            assertEquals("paused", withTimeout(5_000) { received.receive() })
            assertEquals(listOf("30608", "30618"), requests)
            delay(1_100) // Let the replay ticker wake while the player remains paused.
            assertEquals(true, received.tryReceive().isFailure)
            position += 1_000
            manager.updatePosition(position)
            assertEquals("future", withTimeout(5_000) { received.receive() })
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

    private fun replayClient(requests: MutableList<String>, respond: (String) -> String) = OkHttpClient.Builder().addInterceptor { chain ->
        val body = Buffer().also { chain.request().body!!.writeTo(it) }.readUtf8()
        val variables = Json.parseToJsonElement(body).jsonObject.getValue("variables").jsonObject
        val key = (variables["offset"] ?: variables["after"] ?: variables.getValue("cursor")).jsonPrimitive.content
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
