package com.github.andreyasadchy.xtra.ui.player

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class VodPlaylistRequestsTest {
    @Test fun lateSuccessOrErrorCannotReplaceNewerResult() = runBlocking {
        for (error in listOf(false, true)) {
            val requests = VodPlaylistRequests()
            val old = requests.begin(5) { true }
            val release = CompletableDeferred<Unit>()
            val pending = launch(start = CoroutineStart.UNDISPATCHED) {
                requests.load(old) {
                    release.await()
                    if (error) error("expired")
                    "old" to listOf("old quality")
                }
            }
            val current = requests.begin(10, null)
            requests.load(current) { "new" to emptyList() }
            release.complete(Unit)
            pending.join()
            assertSame(current, requests.result.value!!.request)
            assertFalse(requests.accepts(old))
        }
    }

    @Test fun observerRechecksFailedItemEvenAfterResultIsBuffered() = runBlocking {
        for (error in listOf(false, true)) {
            val requests = VodPlaylistRequests()
            var generation = 1
            val request = requests.begin(15) { generation == 1 }
            requests.load(request) {
                if (error) error("expired")
                "url" to emptyList()
            }
            val response = requests.result.value!!
            assertTrue(requests.accepts(response.request))
            generation++
            assertFalse(requests.accepts(response.request))
            requests.detach()
            assertNull(requests.result.value)
        }
    }
}
