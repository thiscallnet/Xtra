package com.github.andreyasadchy.xtra.repository

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import java.io.IOException

class LiveNotificationBatchTest {
    @Test
    fun isolatedFailureKeepsOtherBatchesAndStillFailsThePoll() = runBlocking {
        val processed = mutableListOf<String>()
        val failure = IOException("offline")
        val result = runCatching {
            collectLiveNotificationBatches(listOf(listOf("a"), listOf("b"), listOf("c"))) { ids ->
                if ("b" in ids) throw failure
                processed.addAll(ids)
                ids
            }
        }
        assertSame(failure, result.exceptionOrNull())
        assertEquals(listOf("a", "c"), processed)
    }

    @Test
    fun cancellationAndMissingAuthenticationStopFurtherRequests() = runBlocking {
        for (error in listOf(CancellationException(), MissingAuthenticationException("test"))) {
            var attempts = 0
            val result = runCatching {
                collectLiveNotificationBatches<String>(listOf(listOf("a"), listOf("b"))) {
                    attempts++
                    throw error
                }
            }
            assertSame(error, result.exceptionOrNull())
            assertEquals(1, attempts)
        }
    }
}
