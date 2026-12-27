package com.github.andreyasadchy.xtra.ui.chat.v2.catalog

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class CatalogSingleFlightTest {
    @get:Rule val folder = TemporaryFolder()

    private fun interface Cache {
        suspend fun get(key: String, force: Boolean, loader: suspend () -> String): String
    }

    private fun bothCaches(test: suspend CoroutineScope.(Cache) -> Unit) = runBlocking {
        val memory = ExpiringSingleFlightCache<String>()
        val persistent = persistent(folder.newFolder())
        withTimeout(5_000) {
            test(Cache(memory::get))
            test(Cache(persistent::get))
        }
    }

    private fun persistent(directory: File) =
        PersistentStringSingleFlightCache<String>(directory, 60_000) { "$it.json" }

    @Test
    fun activeForcedWaitersShareOneRetryAfterOwnerCancellation() = bothCaches { cache ->
        cache.get("key", true) { "old" }
        val owner = async(start = CoroutineStart.UNDISPATCHED) {
            cache.get("key", true) { awaitCancellation() }
        }
        val release = CompletableDeferred<Unit>()
        var calls = 0
        val waiters = List(4) {
            async(start = CoroutineStart.UNDISPATCHED) {
                cache.get("key", true) {
                    calls++
                    release.await()
                    "new"
                }
            }
        }
        owner.cancelAndJoin()
        assertEquals("other", cache.get("other", true) { "other" })
        release.complete(Unit)
        waiters.forEach { assertEquals("new", it.await()) }
        assertEquals(1, calls)
        assertEquals("new", cache.get("key", false) { error("miss") })
    }

    @Test
    fun cancellingWaiterLeavesOwnerAndOtherWaitersAlone() = bothCaches { cache ->
        val result = CompletableDeferred<String>()
        val owner = async(start = CoroutineStart.UNDISPATCHED) {
            cache.get("key", true) { result.await() }
        }
        val waiter = async(start = CoroutineStart.UNDISPATCHED) {
            cache.get("key", true) { error("duplicate") }
        }
        waiter.cancelAndJoin()
        val next = async(start = CoroutineStart.UNDISPATCHED) {
            cache.get("key", true) { error("duplicate") }
        }
        result.complete("ok")
        assertEquals("ok", owner.await())
        assertEquals("ok", next.await())
    }

    @Test
    fun cancelledAndFailedRefreshKeepGoodValueAndAllowRetry() = bothCaches { cache ->
        cache.get("key", true) { "good" }
        val cancelled = async(start = CoroutineStart.UNDISPATCHED) {
            cache.get("key", true) { awaitCancellation() }
        }
        cancelled.cancelAndJoin()
        assertEquals("good", cache.get("key", false) { error("miss") })
        val release = CompletableDeferred<Unit>()
        val owner = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching { cache.get("key", true) { release.await(); throw IOException("offline") } }
        }
        val waiter = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching { cache.get("key", true) { error("duplicate") } }
        }
        release.complete(Unit)
        assertTrue(owner.await().exceptionOrNull() is IOException)
        assertTrue(waiter.await().exceptionOrNull() is IOException)
        assertEquals("good", cache.get("key", false) { error("miss") })
        assertEquals("new", cache.get("key", true) { "new" })
    }

    @Test
    fun ordinaryReadsUseFreshBadgesButAwaitProviderRefresh() = runBlocking {
        val memory = ExpiringSingleFlightCache<String>()
        val disk = persistent(folder.newFolder())
        memory.get("key", true) { "old" }
        disk.get("key", true) { "old" }
        withTimeout(5_000) {
            val badgeOwner = async(start = CoroutineStart.UNDISPATCHED) {
                memory.get<String>("key", true) { awaitCancellation() }
            }
            val providerOwner = async(start = CoroutineStart.UNDISPATCHED) {
                disk.get("key", true) { awaitCancellation() }
            }
            assertEquals("old", memory.get<String>("key") { error("miss") })
            val reader = async(start = CoroutineStart.UNDISPATCHED) {
                disk.get("key") { error("miss") }
            }
            assertTrue(reader.isActive)
            providerOwner.cancelAndJoin()
            assertEquals("old", reader.await())
            badgeOwner.cancelAndJoin()
        }
    }

    @Test
    fun cancellationDuringDiskWriteCannotRemoveNewerRefresh() = runBlocking {
        val writing = CompletableDeferred<Unit>()
        val resumeWrite = CountDownLatch(1)
        val cache = PersistentStringSingleFlightCache<String>(folder.newFolder(), 60_000) {
            writing.complete(Unit)
            resumeWrite.await(5, TimeUnit.SECONDS)
            "$it.json"
        }
        withTimeout(5_000) {
            val first = async { cache.get("key", true) { "old" } }
            val release = CompletableDeferred<Unit>()
            val refresh = try {
                writing.await()
                async(start = CoroutineStart.UNDISPATCHED) {
                    cache.get("key", true) { release.await(); "new" }
                }
            } finally {
                first.cancel()
                resumeWrite.countDown()
            }
            first.join()
            val waiter = async(start = CoroutineStart.UNDISPATCHED) {
                cache.get("key", true) { error("lost newer refresh") }
            }
            release.complete(Unit)
            assertEquals("new", refresh.await())
            assertEquals("new", waiter.await())
        }
    }

    @Test
    fun diskHitAndForcedBypassSurviveReopening() = runBlocking {
        val directory = folder.newFolder()
        persistent(directory).get("key", true) { "old" }
        val cache = persistent(directory)
        assertEquals("old", cache.get("key") { error("miss") })
        assertEquals("new", cache.get("key", true) { "new" })
        assertEquals("new", persistent(directory).get("key") { error("miss") })
    }

    @Test
    fun failedDiskWriteStillPublishesInMemory() = runBlocking {
        val cache = persistent(folder.newFile())
        assertEquals("ok", cache.get("key") { "ok" })
        assertEquals("ok", cache.get("key") { error("miss") })
        assertEquals("new", cache.get("key", true) { "new" })
    }
}
