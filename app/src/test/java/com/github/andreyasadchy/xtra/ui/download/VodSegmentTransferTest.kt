package com.github.andreyasadchy.xtra.ui.download

import com.github.andreyasadchy.xtra.util.VodAvailability
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class VodSegmentTransferTest {
    @get:Rule val folder = TemporaryFolder()
    private val client = OkHttpClient()

    @Test fun concurrentResponsesReachDiskBeforeTheirBodiesComplete() = runBlocking {
        val cache = folder.newFolder()
        val destination = folder.newFolder()
        val count = 4
        val length = 8 * 1024 * 1024
        val release = CountDownLatch(1)
        ServerSocket(0, count, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 15000
            val transfer = VodSegmentTransfer(cache) { uri, output -> streamVodSegment(client, uri, output) }
            coroutineScope {
                val senders = List(count) {
                    async(Dispatchers.IO) {
                        server.accept().use { socket ->
                            socket.soTimeout = 15000
                            val reader = socket.getInputStream().bufferedReader()
                            while (!reader.readLine().isNullOrEmpty()) { /* drain headers */ }
                            val out = socket.getOutputStream()
                            out.write("HTTP/1.1 200 OK\r\nContent-Length: $length\r\nConnection: close\r\n\r\n".toByteArray())
                            val block = ByteArray(65536) { 42 }
                            out.write(block)
                            out.flush()
                            check(release.await(15, TimeUnit.SECONDS))
                            repeat(length / block.size - 1) { out.write(block) }
                        }
                    }
                }
                val downloads = List(count) { index ->
                    async(Dispatchers.IO) {
                        transfer.write("http://127.0.0.1:${server.localPort}/$index") {
                            File(destination, "$index").outputStream()
                        }
                    }
                }
                try {
                    withTimeout(10000) {
                        while (cache.listFiles().orEmpty().count { it.length() > 0 } < count) delay(20)
                    }
                    assertTrue(destination.listFiles().orEmpty().isEmpty())
                } finally {
                    release.countDown()
                }
                senders.awaitAll()
                assertEquals(List(count) { length.toLong() }, downloads.awaitAll())
                assertTrue(cache.listFiles().orEmpty().isEmpty())
            }
        }
    }

    @Test fun failedOrderedTransferCleansPendingFilesAndNeverPublishesTheError() = runBlocking {
        val cache = folder.newFolder()
        val output = folder.newFile()
        output.writeText("prefix")
        val transport = client.newBuilder().addInterceptor { chain ->
            val code = if (chain.request().url.encodedPath == "/denied") 403 else 200
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(code).message("fixture").body("payload".toResponseBody()).build()
        }.build()
        val transfer = VodSegmentTransfer(cache) { uri, stream ->
            streamVodSegment(transport, "https://example.invalid/$uri", stream)
        }
        val error = runCatching {
            transfer.appendOrdered(listOf("denied", "next"), { output.outputStream() }) { error("Unexpected commit") }
        }.exceptionOrNull()
        assertEquals(VodAvailability.RESTRICTED, (error as VodSourceFailure).reason)
        assertEquals("prefix", output.readText())
        assertTrue(cache.listFiles().orEmpty().isEmpty())
    }
}
