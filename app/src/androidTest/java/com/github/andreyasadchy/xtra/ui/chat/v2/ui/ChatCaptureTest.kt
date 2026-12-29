package com.github.andreyasadchy.xtra.ui.chat.v2.ui

import com.github.andreyasadchy.xtra.util.chat.ChatReadWebSocket
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatCaptureTest {
    @Test
    fun socketFailuresInvalidateEvenAnEmptyLocalQueue() = runBlocking {
        suspend fun interrupted(reason: String, event: suspend ChatReadWebSocket.Listener.(CompletableJob) -> Unit) {
            val rows = ChatCapture.LiveRows()
            val job = Job()
            rows.reader.start { job }
            rows.reader.onConnect()
            rows.reader.event(job)
            val error = runCatching { rows.reader.finish() }.exceptionOrNull()
            assertTrue(error is IllegalStateException && error.message.orEmpty().contains(reason))
            assertEquals(0, rows.overflow)
            assertTrue(job.isCompleted)
        }
        interrupted("disconnects=1") { onDisconnect("WebSocket event queue overflow", null) }
        interrupted("connections=2") { onConnect() }
        interrupted("terminated=true") { it.complete() }
        interrupted("terminated=true") { it.cancel() }
    }

    @Test
    fun intentionalStopWaitsForFinalReaderCallbacks() = runBlocking {
        suspend fun stop(disconnect: Boolean): Result<String> {
            val rows = ChatCapture.LiveRows()
            rows.reader.start { listener ->
                launch(start = CoroutineStart.UNDISPATCHED) {
                    listener.onConnect()
                    try {
                        awaitCancellation()
                    } finally {
                        withContext(NonCancellable) {
                            yield()
                            rows.offer("pending")
                            if (disconnect) listener.onDisconnect("connection interrupted", null)
                        }
                    }
                }
            }
            return runCatching { rows.reader.finish() }.also { assertEquals(1, rows.queued) }
        }
        assertTrue(stop(false).getOrThrow().contains("terminated=false"))
        assertTrue(stop(true).exceptionOrNull() is IllegalStateException)
    }

    @Test
    fun liveBurstsRespectHistoryCapacityAndExposeOverflow() {
        val rows = ChatCapture.LiveRows()
        assertTrue(rows.drain().isEmpty())
        repeat(257) { rows.offer(it.toString()) }
        assertEquals(1, rows.overflow)
        repeat(4) { batch ->
            assertEquals(List(64) { (batch * 64 + it).toString() }, rows.drain())
        }
        assertTrue(rows.drain().isEmpty())
        rows.offer("next")
        assertEquals(listOf("next"), rows.drain())
        assertEquals(1, rows.overflow)
    }
}
