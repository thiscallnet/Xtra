package com.github.andreyasadchy.xtra.player.hls

import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class PlaylistRequestTest {
    @Test fun timeoutClosesStalledBodyBeforeFallback() {
        ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 5_000
            val headers = CountDownLatch(1)
            val client = OkHttpClient()
            val request = Request.Builder().url("http://127.0.0.1:${server.localPort}/master.m3u8").build()
            val fetch = PlaylistRequest { register ->
                client.newCall(request).also(register).execute().use {
                    headers.countDown()
                    it.body.string()
                }
            }
            val worker = thread(isDaemon = true) { fetch.run() }
            server.accept().use { socket ->
                socket.soTimeout = 2_000
                val input = socket.getInputStream().bufferedReader()
                while (!input.readLine().isNullOrEmpty()) Unit
                socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 100\r\n\r\n".toByteArray())
                assertTrue(headers.await(2, TimeUnit.SECONDS))
                assertNull(fetch.await())
                assertEquals(-1, input.read())
            }
            worker.join(2_000)
            assertTrue(!worker.isAlive)
        }
    }
}
