package com.github.andreyasadchy.xtra.repository

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class ExpiringSingleFlightCacheTest {
    @Test
    fun concurrentLoadsForOneChannelShareOneRequest() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val loads = AtomicInteger()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val cache = ExpiringSingleFlightCache<String, String>(100L, scope)

        val first = async {
            cache.get("channel") {
                loads.incrementAndGet()
                started.complete(Unit)
                release.await()
                "result"
            }
        }
        withTimeout(2_000L) { started.await() }
        val second = async {
            cache.get("channel") { error("duplicate request") }
        }

        release.complete(Unit)
        assertEquals("result", first.await())
        assertEquals("result", second.await())
        assertEquals(1, loads.get())
        scope.cancel()
    }

    @Test
    fun loadSemaphoreCapsConcurrentLoadsWhileTheyAreSuspended() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val cache = ExpiringSingleFlightCache<Int, Int>(
            ttlMillis = 100L,
            scope = scope,
            loadSemaphore = Semaphore(3),
        )
        val threeStarted = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val active = AtomicInteger()
        val maxActive = AtomicInteger()

        val requests = (0 until 10).map { key ->
            async {
                cache.get(key) {
                    val current = active.incrementAndGet()
                    maxActive.updateAndGet { maxOf(it, current) }
                    if (current == 3) threeStarted.complete(Unit)
                    try {
                        release.await()
                        key
                    } finally {
                        active.decrementAndGet()
                    }
                }
            }
        }

        withTimeout(2_000L) { threeStarted.await() }
        assertEquals(3, active.get())
        assertEquals(3, maxActive.get())
        release.complete(Unit)
        requests.forEachIndexed { key, request -> assertEquals(key, request.await()) }
        scope.cancel()
    }

    @Test
    fun clearCancelsAnInFlightLoadBeforeAReplacementFlightStarts() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val cache = ExpiringSingleFlightCache<String, String>(100L, scope)
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val request = async {
            cache.get("channel") {
                started.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    cancelled.complete(Unit)
                }
            }
        }

        withTimeout(2_000L) { started.await() }
        cache.clear()
        withTimeout(2_000L) {
            cancelled.await()
            request.cancelAndJoin()
        }
        assertTrue(request.isCancelled)
        assertEquals("replacement", cache.get("channel") { "replacement" })
        assertEquals("replacement", cache.get("channel") { error("stale value") })
        scope.cancel()
    }
}
