package com.github.andreyasadchy.xtra.util

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.Buffer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

class NetworkUtilsStreamingResponseBodyTest {
    @Test
    fun aResponseThatExceedsTheLimitIsRejectedBeforeWriting() {
        val body = NetworkUtils.StreamingResponseBody(4) {}
        body.write(ByteBuffer.wrap(byteArrayOf(1, 2, 3, 4)))

        val error = org.junit.Assert.assertThrows(IOException::class.java) {
            body.write(ByteBuffer.wrap(byteArrayOf(5)))
        }

        assertTrue(error.message.orEmpty().contains("4 byte limit"))
        body.cancel()
    }

    @Test
    fun upstreamFailureAfterHeadersWakesTheConsumerWithAnError() {
        val body = NetworkUtils.StreamingResponseBody(1024) {}
        body.cancel()

        org.junit.Assert.assertThrows(IOException::class.java) {
            body.source.read(Buffer(), 1)
        }
    }

    @Test
    fun aSlowConsumerBackpressuresTheProducerAndCancellationUnblocksIt() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val cancelled = AtomicBoolean(false)
        lateinit var body: NetworkUtils.StreamingResponseBody
        body = NetworkUtils.StreamingResponseBody(1024 * 1024) {
            cancelled.set(true)
            body.cancel()
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val writer = scope.launch {
            started.complete(Unit)
            body.write(ByteBuffer.wrap(ByteArray(512 * 1024)))
        }

        withTimeout(1_000) { started.await() }
        delay(50)
        assertFalse(writer.isCompleted)

        body.source.close()
        withTimeout(1_000) { writer.join() }
        assertTrue(cancelled.get())
        scope.cancel()
    }
}
