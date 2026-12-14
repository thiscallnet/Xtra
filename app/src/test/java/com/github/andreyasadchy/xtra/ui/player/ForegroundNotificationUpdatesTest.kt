package com.github.andreyasadchy.xtra.ui.player

import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.SettableFuture
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.ExecutionException

class ForegroundNotificationUpdatesTest {
    private val tasks = ArrayDeque<Runnable>()
    private val updates = ForegroundNotificationUpdates { tasks.addLast(it) }

    @Test fun onePublicationReadsLatestStateAndWaitsForMedia3() {
        val completion = SettableFuture.create<Void?>()
        var state = 0
        val published = mutableListOf<Int>()
        val requests = List(4) {
            state++
            updates.schedule { published += state; completion }
        }
        requests.first().cancel(false)
        tasks.single().run()
        assertEquals(listOf(4), published)
        assertFalse(requests.last().isDone)
        completion.set(null)
        assertTrue(requests.drop(1).all { it.isDone && !it.isCancelled })
    }

    @Test fun foregroundTransitionSupersedesQueuedUpdateAndPropagatesFailure() {
        val previous = updates.schedule { error("stale publication") }
        val failure = IllegalArgumentException()
        updates.publishNow { Futures.immediateFailedFuture(failure) }
        val fresh = updates.schedule { Futures.immediateVoidFuture() }
        tasks.removeFirst().run()
        assertFalse(fresh.isDone)
        assertTrue(previous.isDone)
        assertSame(failure, assertThrows(ExecutionException::class.java) { previous.get() }.cause)
        updates.clear()
        tasks.single().run()
        assertTrue(fresh.isDone)
    }
}
