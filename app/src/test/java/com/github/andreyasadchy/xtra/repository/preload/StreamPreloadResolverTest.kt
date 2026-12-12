package com.github.andreyasadchy.xtra.repository.preload

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamPreloadResolverTest {

    @Test
    fun playbackJoinsAnInFlightResolveWithoutStartingAnotherRequest() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val resolver = resolver(scope, activeStreams = setOf("stream"))

        val preload = scope.async {
            resolver.preload("Creator", "stream", "config") {
                calls.incrementAndGet()
                started.complete(Unit)
                release.await()
                "url"
            }
        }
        started.await()

        resolver.promoteForPlayback("creator", "config")
        val playback = scope.async(start = CoroutineStart.UNDISPATCHED) { resolver.joinForPlayback("creator", "config") }
        release.complete(Unit)

        assertEquals("url", preload.await())
        assertEquals("url", playback.await())
        assertEquals(1, calls.get())
        scope.cancel()
    }

    @Test
    fun promotedFlightSurvivesBrowsingLifecycleCancellation() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val resolver = resolver(scope, activeStreams = setOf("stream"))

        val preload = scope.async {
            resolver.preload("creator", "stream", "config") {
                calls.incrementAndGet()
                started.complete(Unit)
                release.await()
                "url"
            }
        }
        started.await()
        assertTrue(resolver.promoteForPlayback("creator", "config"))

        cancelBrowsingFlights(resolver, configurationFingerprint = "config")
        val playback = scope.async(start = CoroutineStart.UNDISPATCHED) {
            resolver.joinForPlayback("creator", "config")
        }
        release.complete(Unit)

        assertEquals("url", preload.await())
        assertEquals("url", playback.await())
        assertEquals(1, calls.get())
        scope.cancel()
    }

    @Test
    fun promotedQueuedFlightBypassesPreloadGatesAfterPlaybackTakesOver() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val releaseSelected = CompletableDeferred<Unit>()
        val activeStreams = mutableSetOf("first", "selected")
        var canStart = true
        val calls = AtomicInteger()
        val resolver = resolver(
            scope = scope,
            activeStreams = activeStreams,
            maxConcurrency = 1,
            canStart = { canStart },
        )

        val first = scope.async(start = CoroutineStart.UNDISPATCHED) {
            resolver.preload("first", "first", "config") {
                calls.incrementAndGet()
                firstStarted.complete(Unit)
                releaseFirst.await()
                "first-url"
            }
        }
        firstStarted.await()
        assertTrue(resolver.promoteForPlayback("first", "config"))
        val selected = scope.async(start = CoroutineStart.UNDISPATCHED) {
            resolver.preload("selected", "selected", "config") {
                calls.incrementAndGet()
                releaseSelected.await()
                "selected-url"
            }
        }
        withTimeout(1_000L) {
            while (!resolver.hasFlight("selected", "config")) kotlinx.coroutines.delay(1)
        }

        assertTrue(resolver.promoteForPlayback("selected", "config"))
        activeStreams.remove("selected")
        canStart = false
        resolver.cancelObsolete("config", activeLogins = setOf("first"))
        resolver.cancelAll(keepLogins = setOf("selected"), configurationFingerprint = "config")
        val playback = scope.async(start = CoroutineStart.UNDISPATCHED) { resolver.joinForPlayback("selected", "config") }
        assertTrue(runCatching { first.await() }.isFailure)
        releaseSelected.complete(Unit)
        assertEquals("selected-url", selected.await())
        assertEquals("selected-url", playback.await())
        assertEquals(2, calls.get())
        scope.cancel()
    }

    @Test
    fun cancellingTheLastOwnerStopsAnActiveResolve() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val resolver = resolver(scope, activeStreams = setOf("stream"))

        val preload = scope.async {
            resolver.preload("creator", "stream", "config") {
                started.complete(Unit)
                try {
                    CompletableDeferred<Unit>().await()
                } finally {
                    cancelled.complete(Unit)
                }
                "never"
            }
        }
        started.await()
        resolver.cancelObsolete("config", emptySet())

        withTimeout(1_000L) { cancelled.await() }
        assertTrue(runCatching { preload.await() }.isFailure)
        scope.cancel()
    }

    @Test
    fun playbackDoesNotJoinAFlightFromAnOldConfiguration() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val resolver = resolver(scope, activeStreams = setOf("stream"))
        val oldFlight = scope.async {
            resolver.preload("creator", "stream", "old-config") {
                started.complete(Unit)
                try {
                    CompletableDeferred<Unit>().await()
                } finally {
                    cancelled.complete(Unit)
                }
                "old-url"
            }
        }
        started.await()

        resolver.cancelObsolete("new-config", activeLogins = setOf("stream"))

        assertNull(resolver.join("creator", "new-config"))
        withTimeout(1_000L) { cancelled.await() }
        assertTrue(runCatching { oldFlight.await() }.isFailure)
        scope.cancel()
    }

    private fun resolver(
        scope: CoroutineScope,
        activeStreams: Set<String>,
        maxConcurrency: Int = 2,
        failureBackoffMs: Long = 5_000L,
        canStart: () -> Boolean = { true },
    ) = StreamPreloadResolver(
        scope = scope,
        maxConcurrency = maxConcurrency,
        failureBackoffMs = failureBackoffMs,
        elapsedRealtimeMs = { 0L },
        canStart = canStart,
        isEligible = { it in activeStreams },
    )
}
