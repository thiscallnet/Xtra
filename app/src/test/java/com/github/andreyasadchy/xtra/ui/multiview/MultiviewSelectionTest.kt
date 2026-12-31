package com.github.andreyasadchy.xtra.ui.multiview

import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.ui.multiview.ui.MultiviewSelection
import com.github.andreyasadchy.xtra.ui.multiview.ui.MultiviewSelection.Result
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class MultiviewSelectionTest {
    private val first = Stream(channelId = "1", channelLogin = "one")
    private val second = Stream(channelId = "2", channelLogin = "two")

    @Test fun followedAndManualRowsShareSelectionAndRemoval() {
        val selection = MultiviewSelection(setOf("id:2", "login:two"), 2)
        assertEquals(Result.DUPLICATE, selection.add(second))
        assertEquals(Result.DUPLICATE, selection.add(Stream(channelLogin = "Two")))
        assertEquals(Result.UNAVAILABLE, selection.add(Stream()))
        assertEquals(Result.ADDED, selection.add(first))
        val alias = Stream(channelLogin = "ONE")
        assertTrue(selection.contains(alias))
        assertEquals(Result.DUPLICATE, selection.add(alias))
        assertEquals(Result.DUPLICATE, selection.add(Stream(channelId = "1")))
        assertTrue(selection.remove(alias))
        assertTrue(selection.streams.isEmpty())
        assertEquals(Result.ADDED, selection.add(alias))
    }

    @Test fun delayedLookupCannotOverfillTheLastSlot() = runTest {
        val selection = MultiviewSelection(emptySet(), 1)
        val response = CompletableDeferred<Stream>()
        val pending = async { selection.add(response.await()) }
        testScheduler.runCurrent()
        selection.add(first)
        response.complete(second)
        assertEquals(Result.FULL, pending.await())
        assertEquals(listOf(first), selection.streams.toList())
        assertTrue(selection.remove(first))
        assertFalse(selection.full)
    }

    @Test fun lookupDistinguishesUnavailableAndFailureAndPreservesCancellation() = runTest {
        assertSame(first, resolveMultiviewStream({ first }, { error("unused") }).getOrThrow())
        assertSame(second, resolveMultiviewStream({ error("gql") }, { second }).getOrThrow())
        assertNull(resolveMultiviewStream({ null }, { error("helix") }).getOrThrow())
        assertNull(resolveMultiviewStream({ error("gql") }, { null }).getOrThrow())
        assertTrue(resolveMultiviewStream({ error("gql") }, { error("helix") }).isFailure)
        for (primary in listOf(true, false)) {
            try {
                resolveMultiviewStream({ if (primary) throw CancellationException() else null }, {
                    assertFalse(primary)
                    throw CancellationException()
                })
                fail("Swallowed cancellation")
            } catch (_: CancellationException) {
                // Both providers must propagate cancellation.
            }
        }
    }
}
