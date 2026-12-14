package com.github.andreyasadchy.xtra.repository.datasource

import com.github.andreyasadchy.xtra.util.C
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class StreamFeedPageLoaderTest {

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun localAndAccountRequestsOverlapAndOptionalFailureKeepsTheAccountPage() = runTest {
        val page = StreamFeedPage(emptyList(), StreamFeedCursor(C.HELIX, "next"))
        val (local, remote) = loadFollowedSources(
            signedIn = true,
            local = {
                delay(300L)
                throw IOException()
            },
            remote = {
                delay(400L)
                page
            },
        )
        assertEquals(0, local.size)
        assertSame(page, remote)
        assertEquals(400L, testScheduler.currentTime)
    }

    @Test
    fun requiredSourceFailuresAndCancellationNeverBecomeEmptySuccess() = runTest {
        val failure = IOException()
        val cancellation = CancellationException()
        val account = runCatching { loadFollowedSources(true, { emptyList() }, { throw failure }) }
        val local = runCatching { loadFollowedSources(false, { throw failure }, { error("Signed out") }) }
        val cancelled = runCatching {
            loadFollowedSources(true, { throw cancellation }, { StreamFeedPage(emptyList(), null) })
        }
        assertTrue(account.exceptionOrNull() is IOException)
        assertTrue(local.exceptionOrNull() is IOException)
        assertTrue(cancelled.exceptionOrNull() is CancellationException)
    }

    @Test
    fun `next cursor rejects repeated cursor`() {
        assertNull(
            nextStreamFeedCursor(
                api = C.GQL,
                currentCursor = "same",
                candidate = "same",
                hasNextPage = true,
            )
        )
    }
}
