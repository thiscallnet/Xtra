package com.github.andreyasadchy.xtra.ui.chat.v2

import android.graphics.drawable.ColorDrawable
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.ChatAssetLoadException
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.ChatAssetLoader
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.ChatAssetRepository
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.ChatAssetState
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.ChatImageHandle
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetKey
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetDimensions
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetDimensionsResolver
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatAssetRepositoryTest {
    @Test
    fun compactLayersPreserveGeometryAndLargeViewAssets() {
        val layer = ChatAssetSpec(ChatAssetKey("full"), 128, 64, 28, compactUrl = "small")
        val original = layer.copy(overlays = listOf(layer))
        val small = original.scaledTo(90)
        assertEquals(ChatAssetKey("small"), small.key)
        assertEquals(small.key, small.overlays.single().key)
        assertEquals(180, small.compositionWidth)
        assertEquals(ChatAssetKey("full"), original.scaledTo(128).key)
        assertEquals(original.key, layer.copy(compactUrl = null).scaledTo(28).key)
    }

    @Test
    fun badgesAndPreviewsCanFinishWhileAnimationsAreBlocked() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val blocked = CompletableDeferred<Unit>()
        val animation = ChatAssetKey("animation")
        val badge = ChatAssetKey("https://static-cdn.jtvnw.net/badges/v1/test/3")
        val preview = ChatAssetKey("https://cdn.7tv.app/emote/test/1x_static.webp")
        try {
            val repository = ChatAssetRepository(scope, ChatAssetLoader {
                if (it == animation) blocked.await()
                ChatImageHandle { ColorDrawable(1) }
            }, maxConcurrentLoads = 1, nowMs = { 0L })
            listOf(animation, badge, preview).forEach { repository.observe(it) {} }
            assertTrue(repository.peek(animation) is ChatAssetState.Loading)
            assertTrue(repository.peek(badge) is ChatAssetState.Ready)
            assertTrue(repository.peek(preview) is ChatAssetState.Ready)
        } finally {
            blocked.complete(Unit)
            scope.cancel()
        }
    }

    @Test
    fun decodedDimensionsArePublishedToTheSharedResolver() = runBlocking {
        ChatAssetDimensionsResolver.clearForTests()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val key = ChatAssetKey("https://static-cdn.jtvnw.net/emoticons/v2/native/default/dark/3.0")
            repositoryWithDimensions(scope, key)
            withTimeout(2_000) {
                while (ChatAssetDimensionsResolver.peek(key) == null) delay(1)
            }
            assertEquals(ChatAssetDimensions(112, 56), ChatAssetDimensionsResolver.peek(key))
        } finally {
            scope.cancel()
            ChatAssetDimensionsResolver.clearForTests()
        }
    }

    @Test
    fun observingCachedReadyStateRepublishesIntrinsicDimensions() = runBlocking {
        ChatAssetDimensionsResolver.clearForTests()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val key = ChatAssetKey("https://static-cdn.jtvnw.net/emoticons/v2/cached/default/dark/3.0")
            val handle = object : ChatImageHandle {
                override fun newDrawable() = ColorDrawable(1)
                override fun intrinsicDimensions() = ChatAssetDimensions(112, 56)
            }
            val repository = ChatAssetRepository(scope, ChatAssetLoader { handle })
            repository.observe(key) {}
            withTimeout(2_000) {
                while (repository.peek(key) !is ChatAssetState.Ready) delay(1)
            }

            ChatAssetDimensionsResolver.clearForTests()
            repository.observe(key) {}

            assertEquals(ChatAssetDimensions(112, 56), ChatAssetDimensionsResolver.peek(key))
        } finally {
            scope.cancel()
            ChatAssetDimensionsResolver.clearForTests()
        }
    }

    private fun repositoryWithDimensions(scope: CoroutineScope, key: ChatAssetKey) =
        ChatAssetRepository(scope, ChatAssetLoader {
            object : ChatImageHandle {
                override fun newDrawable() = ColorDrawable(1)
                override fun intrinsicDimensions() = ChatAssetDimensions(112, 56)
            }
        }).also { repository -> repository.observe(key) {} }

    @Test
    fun retriesUseFailureCompletionAndAutomaticBackoff() = runBlocking {
        var now = 0L
        var attempts = 0
        val waits = mutableListOf<Long>()
        val scope = CoroutineScope(Dispatchers.Default)
        val repository = ChatAssetRepository(
            scope,
            ChatAssetLoader {
                attempts++
                now += 30_000L
                if (attempts < 3) null else ChatImageHandle { ColorDrawable(1) }
            },
            nowMs = { now },
            wait = { delayMs -> waits += delayMs; now += delayMs },
        )
        repository.observe(ChatAssetKey("retry")) {}
        withTimeout(2_000) { while (repository.peek(ChatAssetKey("retry")) !is ChatAssetState.Ready) delay(1) }
        assertEquals(3, attempts)
        assertEquals(listOf(1_000L, 3_000L), waits)
        scope.cancel()
    }

    @Test
    fun loaderLocalCancellationRetriesWhenRepositoryIsActive() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val key = ChatAssetKey("cancel")
        var attempts = 0
        var now = 0L
        val repository = ChatAssetRepository(scope, ChatAssetLoader {
            if (++attempts == 1) throw CancellationException("loader timeout")
            ChatImageHandle { ColorDrawable(1) }
        }, nowMs = { now }, wait = { now += it })
        repository.observe(key) {}
        withTimeout(2_000) { while (repository.peek(key) !is ChatAssetState.Ready) delay(1) }
        assertEquals(2, attempts)
        scope.cancel()
    }

    @Test
    fun permanentErrorsAreNegativeCachedUntilInvalidated() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default)
        val key = ChatAssetKey("missing")
        var attempts = 0
        val repository = ChatAssetRepository(scope, ChatAssetLoader {
            if (++attempts == 1) throw ChatAssetLoadException(404)
            ChatImageHandle { ColorDrawable(1) }
        }, nowMs = { 0L })
        repository.observe(key) {}
        withTimeout(2_000) { while (repository.peek(key) !is ChatAssetState.Failed) delay(1) }
        val failed = repository.peek(key) as ChatAssetState.Failed
        repository.invalidate(setOf(key))
        withTimeout(2_000) { while (repository.peek(key) !is ChatAssetState.Ready) delay(1) }
        assertEquals(2, attempts)
        assertTrue(failed.permanentUntilMs != null)
        scope.cancel()
    }

    @Test
    fun observedEntriesKeepTheirListenersWhenStateCacheOverflows() = runBlocking {
        val attempts = ConcurrentHashMap<ChatAssetKey, Int>()
        val callbacks = ConcurrentHashMap<ChatAssetKey, Int>()
        val scope = CoroutineScope(Dispatchers.Default)
        val repository = ChatAssetRepository(
            scope,
            ChatAssetLoader { key ->
                val attempt = attempts.merge(key, 1, Int::plus) ?: 1
                if (attempt == 1) null else ChatImageHandle { ColorDrawable(1) }
            },
            maxEntries = 2,
            nowMs = { 0L },
            wait = { throw CancellationException("stop retry worker") },
        )
        val keys = (0..4).map { ChatAssetKey("observed-$it") }
        keys.forEach { key -> repository.observe(key) { callbacks.merge(key, 1, Int::plus) } }
        withTimeout(2_000) { while (keys.any { repository.peek(it) !is ChatAssetState.Failed }) delay(1) }
        repository.invalidate(keys.toSet())
        withTimeout(2_000) { while (keys.any { (callbacks[it] ?: 0) < 2 }) delay(1) }
        assertTrue(keys.all { (callbacks[it] ?: 0) >= 2 })
        scope.cancel()
    }

    @Test
    fun inactiveReadyStatesAreBoundedAndDuplicateLoadsAreSuppressed() = runBlocking {
        val attempts = ConcurrentHashMap<ChatAssetKey, Int>()
        val scope = CoroutineScope(Dispatchers.Default)
        val repository = ChatAssetRepository(
            scope,
            ChatAssetLoader { key ->
                attempts.merge(key, 1, Int::plus)
                ChatImageHandle { ColorDrawable(1) }
            },
            maxEntries = 2,
            nowMs = { 0L },
        )
        val keys = (0..4).map { ChatAssetKey("ready-$it") }
        keys.forEach { key ->
            val listener: () -> Unit = {}
            repository.observe(key, listener)
            repository.observe(key, listener)
            withTimeout(1_000) { while (repository.peek(key) !is ChatAssetState.Ready) delay(1) }
            repository.removeObserver(key, listener)
        }
        assertTrue(repository.cachedStateCount() <= 2)
        assertTrue(attempts.values.all { it == 1 })
        scope.cancel()
    }

    @Test
    fun unobservedQueuedLoadDoesNotDelayNewlyObservedAsset() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val first = ChatAssetKey("first")
        val second = ChatAssetKey("second")
        val third = ChatAssetKey("third")
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val secondStarted = CompletableDeferred<Unit>()
        val thirdStarted = CompletableDeferred<Unit>()
        val repository = ChatAssetRepository(
            scope,
            ChatAssetLoader { key ->
                when (key) {
                    first -> {
                        firstStarted.complete(Unit)
                        releaseFirst.await()
                    }
                    second -> secondStarted.complete(Unit)
                    third -> thirdStarted.complete(Unit)
                }
                ChatImageHandle { ColorDrawable(1) }
            },
            maxConcurrentLoads = 1,
            nowMs = { 0L },
        )
        val firstListener: () -> Unit = {}
        val secondListener: () -> Unit = {}
        repository.observe(first, firstListener)
        withTimeout(2_000) { firstStarted.await() }

        repository.observe(second, secondListener)
        assertTrue(repository.peek(second) is ChatAssetState.Loading)
        repository.removeObserver(second, secondListener)
        repository.observe(third) {}

        releaseFirst.complete(Unit)
        withTimeout(2_000) { thirdStarted.await() }
        assertTrue(!secondStarted.isCompleted)
        scope.cancel()
    }

    @Test
    fun activeLoadSurvivesObserverChurn() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val key = ChatAssetKey("active")
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var attempts = 0
            var callbacks = 0
            val repository = ChatAssetRepository(scope, ChatAssetLoader {
                attempts++
                started.complete(Unit)
                release.await()
                ChatImageHandle { ColorDrawable(1) }
            })
            val firstListener: () -> Unit = {}
            val secondListener: () -> Unit = { callbacks++ }

            repository.observe(key, firstListener)
            withTimeout(2_000) { started.await() }
            repository.removeObserver(key, firstListener)
            repository.observe(key, secondListener)

            release.complete(Unit)
            withTimeout(2_000) {
                while (repository.peek(key) !is ChatAssetState.Ready) delay(1)
            }

            assertEquals(1, attempts)
            assertTrue(callbacks > 0)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun readyStateCanReloadWhenCoilHasEvictedTheDecodedImage() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val key = ChatAssetKey("evicted")
            var attempts = 0
            val repository = ChatAssetRepository(scope, ChatAssetLoader {
                if (++attempts == 1) ChatImageHandle { null } else ChatImageHandle { ColorDrawable(1) }
            })
            val listener: () -> Unit = {}
            repository.observe(key, listener)
            withTimeout(2_000) { while (repository.peek(key) !is ChatAssetState.Ready) delay(1) }

            repository.retryIfDrawableUnavailable(key)
            withTimeout(2_000) {
                while (repository.peek(key) !is ChatAssetState.Ready) delay(1)
            }
            assertTrue(repository.peek(key) is ChatAssetState.Ready)
            assertEquals(2, attempts)
            repository.removeObserver(key, listener)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun nonShareableDecodedHandleIsReleasedWithItsLastObserver() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val key = ChatAssetKey("animated")
            val decodedHandle = object : ChatImageHandle {
                override fun newDrawable() = ColorDrawable(1)
                override fun holdsDecodedImage() = true
            }
            val repository = ChatAssetRepository(scope, ChatAssetLoader { decodedHandle })
            val listener: () -> Unit = {}
            repository.observe(key, listener)
            withTimeout(2_000) { while (repository.peek(key) !is ChatAssetState.Ready) delay(1) }
            repository.removeObserver(key, listener)

            assertEquals(ChatAssetState.Missing, repository.peek(key))
        } finally {
            scope.cancel()
        }
    }
}
