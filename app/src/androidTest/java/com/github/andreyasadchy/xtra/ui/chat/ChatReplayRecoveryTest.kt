package com.github.andreyasadchy.xtra.ui.chat

import android.util.Log
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.MutableCreationExtras
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import com.github.andreyasadchy.xtra.repository.GraphQLRepository
import com.github.andreyasadchy.xtra.ui.chat.v2.transport.TwitchChatEventParser
import com.github.andreyasadchy.xtra.util.C
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** Runs the real HTTP repository/parser with intercepted local responses and no credentials. */
@RunWith(AndroidJUnit4::class)
class ChatReplayRecoveryTest {
    @Test
    fun nearDeadlineLetsTheMainThreadAdvanceTheClock() = runBlocking {
        val body = """{"data":{"video":{"__typename":"Video","comments":{"__typename":"VideoCommentConnection",
            "edges":[{"cursor":"end","node":{"__typename":"VideoComment","id":"due",
            "contentOffsetSeconds":1,"createdAt":"2026-10-07T00:00:01Z","commenter":null,
            "message":{"__typename":"VideoCommentMessage","fragments":[],"userBadges":[],"userColor":null}}}],
            "pageInfo":{"__typename":"PageInfo","hasNextPage":false}}}}}"""
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val json = Json { ignoreUnknownKeys = true }
        val repository = GraphQLRepository(lazy { null }, lazy { error("unused") }, lazy { client }, json)
        try {
            withContext(Dispatchers.Main) {
                val delivered = CompletableDeferred<String?>()
                var position = 999L
                var reads = 0
                val manager = ChatReplayManager(C.OKHTTP, emptyMap(), repository, json, "fixture", null, 0L,
                    {
                        // First read starts the request. Queue the clock tick on the first timer read.
                        if (++reads == 2) launch(Dispatchers.Main) { position = 1_000L }
                        if (reads == 10_000) position = 1_000L // Bound even a non-suspending regression.
                        position
                    }, { 2f }, this, object : ChatReplayManager.Listener {
                        override suspend fun onChatMessage(message: ChatMessage) { delivered.complete(message.id) }
                    })
                try {
                    manager.start()
                    assertEquals("due", withTimeout(5_000) { delivered.await() })
                    Log.i("ReplayScheduling", "positionReads=$reads")
                    assertEquals(3, reads)
                } finally {
                    manager.stop()
                }
            }
        } finally {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test
    fun queuedBurstReusesStableRows() = runBlocking {
        withContext(Dispatchers.Main) {
            val store = ViewModelStore()
            val extras = MutableCreationExtras().apply {
                set(APPLICATION_KEY, ApplicationProvider.getApplicationContext<XtraApp>())
            }
            val model = ViewModelProvider(store, ChatViewModel.ChatViewModelFactory, extras)[ChatViewModel::class.java]
            fun row(id: Int) = ChatMessage(id = "$id", timestamp = 42L, message = "replay $id")
            fun convert(row: ChatMessage) = TwitchChatEventParser.fromLegacyMessage(row, "fixture")
            try {
                repeat(600) { model.onMessage(row(it)) }
                var conversions = 0
                val window = ReplayMessageWindow(model::chatSnapshot) {
                    conversions++
                    convert(it)
                }
                val ready = CompletableDeferred<Unit>()
                val burst = CompletableDeferred<ReplayMessageWindow.Update>()
                val collector = launch {
                    val events: Flow<ChatViewModel.ChatMutation?> = model.chatMutations
                    combine(events.onStart { emit(null) }, model.replayCatalogRevision) { event, catalog ->
                        window.update(event, catalog, model.currentChatRevision())
                    }.collect { update ->
                        if (update != null) {
                            if (!ready.isCompleted) ready.complete(Unit) else burst.complete(update)
                        }
                    }
                }
                try {
                    withTimeout(5_000) { ready.await() }
                    conversions = 0
                    repeat(10) { model.onMessage(row(600 + it)) }
                    val result = withTimeout(5_000) { burst.await() }
                    assertEquals(model.chatSnapshot().messages.map(::convert), result.messages)
                    Log.i("ReplayScheduling", "burst=10 retained=${result.messages.size} conversions=$conversions")
                    assertEquals(10, conversions)
                } finally {
                    collector.cancelAndJoin()
                }
            } finally {
                store.clear()
            }
        }
    }

    @Test
    fun failedPrimaryAndFallbackRecoverThenAdvancePastAnEmptyPage() = runBlocking {
        val requests = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = requests.incrementAndGet()
            if (request <= 2) throw IOException("Injected offline response")
            val edges = if (request == 3) {
                """[{"cursor":"next-page","node":null}]"""
            } else {
                """[{"cursor":"last-page","node":{"__typename":"VideoComment","id":"message-1",
                    "contentOffsetSeconds":0,"createdAt":"2026-10-07T00:00:00Z","commenter":null,
                    "message":{"__typename":"VideoCommentMessage","fragments":[{"__typename":"VideoCommentMessageFragment","text":"Recovered replay message","emote":null}],
                    "userBadges":[],"userColor":null}}}]"""
            }
            val body = """{"data":{"video":{"__typename":"Video","comments":{"__typename":"VideoCommentConnection",
                "edges":$edges,"pageInfo":{"__typename":"PageInfo","hasNextPage":${request == 3}}}}}}"""
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val json = Json { ignoreUnknownKeys = true }
        val repository = GraphQLRepository(
            httpEngine = lazy { null },
            httpExecutor = lazy { error("Unused transport") },
            okHttpClient = lazy { client },
            json = json,
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val received = CompletableDeferred<ChatMessage>()
        val manager = ChatReplayManager(C.OKHTTP, emptyMap(), repository, json, "local-fixture", null, 0L,
            { 0L }, { 1f }, scope, object : ChatReplayManager.Listener {
                override suspend fun onChatMessage(message: ChatMessage) { received.complete(message) }
            })
        try {
            withContext(Dispatchers.Main) { manager.start() }
            assertEquals("Recovered replay message", withTimeout(5_000L) { received.await() }.message)
            assertEquals(4, requests.get())
        } finally {
            withContext(Dispatchers.Main) { manager.stop() }
            scope.cancel()
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }
}
