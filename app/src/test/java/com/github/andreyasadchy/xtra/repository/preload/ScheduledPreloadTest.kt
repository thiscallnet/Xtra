package com.github.andreyasadchy.xtra.repository.preload

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduledPreloadTest {
    private val jobs = ConcurrentHashMap<String, Job>()

    @Test
    fun immediateCompletionDoesNotBlockRescheduling() {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        var calls = 0
        repeat(2) {
            jobs.schedulePreload("stream", scope) {
                assertTrue(jobs.containsKey("stream"))
                calls++
            }
            assertTrue(jobs.isEmpty())
        }
        assertEquals(2, calls)
        scope.cancel()
    }

    @Test
    fun cancellationBeforeStartDoesNotLeaveAReservation() {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        scope.cancel()
        jobs.schedulePreload("stream", scope) { error("cancelled scope ran") }
        assertTrue(jobs.isEmpty())
    }

    @Test
    fun lateCompletionCannotEvictReplacementOrAllowDuplicateWork() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val finish = CompletableDeferred<Unit>()
        jobs.schedulePreload("stream", scope) {
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable) { finish.await() }
            }
        }
        val old = jobs.remove("stream")!!
        old.cancel()
        var starts = 0
        jobs.schedulePreload("stream", scope) {
            starts++
            awaitCancellation()
        }
        val replacement = jobs.getValue("stream")
        finish.complete(Unit)
        old.join()
        assertSame(replacement, jobs["stream"])
        jobs.schedulePreload("stream", scope) { starts++ }
        assertEquals(1, starts)
        scope.cancel()
        replacement.join()
        assertTrue(jobs.isEmpty())
    }
}
