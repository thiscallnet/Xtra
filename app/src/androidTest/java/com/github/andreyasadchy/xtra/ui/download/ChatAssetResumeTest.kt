package com.github.andreyasadchy.xtra.ui.download

import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.model.chat.TwitchEmote
import com.github.andreyasadchy.xtra.ui.saved.downloads.DownloadTestProvider
import com.github.andreyasadchy.xtra.util.C
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.FutureTask
import kotlin.concurrent.thread

class ChatAssetResumeTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    @get:Rule val folder = TemporaryFolder(context.cacheDir)

    @Test
    fun localResume() {
        val file = folder.newFile()
        exercise(file, { FileOutputStream(file, true) }, { DownloadIo.resizeLocalFile(file.path, it) })
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun documentResume() {
        val file = folder.newFile()
        val provider = DownloadTestProvider(folder.root)
        val resolver = provider.wrap(context).contentResolver
        val uri = provider.uri(file)
        exercise(file, { requireNotNull(resolver.openOutputStream(uri, "wa")) }) { size ->
            requireNotNull(resolver.openFileDescriptor(uri, "rw")).use {
                FileOutputStream(it.fileDescriptor).use { output -> output.channel.truncate(size) }
            }
        }
    }

    private fun exercise(file: File, open: () -> OutputStream, truncate: (Long) -> Unit) = runBlocking {
        val prefix = """{"comments":["salut"]"""
        file.writeText(prefix)
        val checkpoint = file.length()
        suspend fun append(output: () -> OutputStream) = appendChatAssets(
            listOf(TwitchEmote("1", url1x = "a"), TwitchEmote("2", url1x = "b")),
            emptyList(), emptyList(), emptyList(), "1",
            fetch = { it.toByteArray() }, open = output,
        )
        var opens = 0
        val failure = runCatching {
            append {
                if (++opens == 2) throw IOException("interrupted")
                open()
            }
        }
        assertEquals("interrupted", failure.exceptionOrNull()?.message)
        val first = ""","twitchEmotes":[{"data":"YQ","id":"1"}"""
        assertEquals(prefix + first, file.readText())
        truncate(checkpoint)
        assertEquals(prefix, file.readText())
        val bytes = append(open)
        assertEquals(checkpoint + bytes, file.length())
        open().use { it.writeChatText("}") }
        assertEquals(prefix + first + """,{"data":"Yg","id":"2"}]}""", file.readText())
    }

    @Test
    fun okHttpBytes() = fetch(null)

    @Test
    @SdkSuppress(minSdkVersion = 34)
    fun platformEngineBytes() = fetch(C.HTTP_ENGINE)

    private fun fetch(library: String?) = runBlocking(Dispatchers.IO) {
        val module = (context.applicationContext as XtraApp).xtraModule
        val payload = byteArrayOf(0, 1, 127, -1)
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val response = FutureTask<Unit> {
                try {
                    server.accept().use { socket ->
                        socket.soTimeout = 5000
                        val reader = socket.getInputStream().bufferedReader()
                        while (!reader.readLine().isNullOrEmpty()) Unit
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 200 OK\r\nContent-Length: 4\r\nConnection: close\r\n\r\n".toByteArray())
                            write(payload)
                            flush()
                        }
                    }
                } catch (e: IOException) {
                    if (!server.isClosed) throw e
                }
            }
            val responder = thread(isDaemon = true) { response.run() }
            try {
                val url = "http://127.0.0.1:${server.localPort}/asset"
                val client = lazy {
                    check(library == null) { "Unexpected fallback to OkHttp" }
                    module.okHttpClient.value
                }
                val bytes = withTimeout(10_000) { module.fetchChatAsset(url, library, client, 5000L) }
                assertArrayEquals(payload, bytes)
                assertEquals(library == null, client.isInitialized())
            } finally {
                server.close()
                responder.join(6000)
                assertTrue(!responder.isAlive)
                response.get()
            }
        }
    }
}
