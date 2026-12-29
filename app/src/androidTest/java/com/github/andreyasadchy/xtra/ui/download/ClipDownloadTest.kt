package com.github.andreyasadchy.xtra.ui.download

import android.annotation.SuppressLint
import androidx.room.Room
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.db.AppDatabase
import com.github.andreyasadchy.xtra.model.ui.DownloadProgress
import com.github.andreyasadchy.xtra.model.ui.OfflineVideo
import com.github.andreyasadchy.xtra.repository.OfflineVideosRepository
import com.github.andreyasadchy.xtra.ui.saved.downloads.DownloadTestProvider
import com.github.andreyasadchy.xtra.util.C
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class ClipDownloadTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val module = (context.applicationContext as XtraApp).xtraModule
    @get:Rule val folder = TemporaryFolder(context.cacheDir)

    private val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
    private val repository = OfflineVideosRepository(database.offlineVideos(), database.bookmarks(), context.filesDir)
    private val checkpoints = DownloadCheckpoints()

    @After
    fun closeDatabase() = database.close()

    private suspend fun OfflineVideo.register() = apply {
        status = OfflineVideo.STATUS_DOWNLOADING
        id = repository.save(this).toInt()
    }

    @Test
    fun deletedRowCannotPublish() = runBlocking {
        val video = OfflineVideo(clipId = "clip", downloadPath = folder.root.path).register()
        val progress = DownloadProgress(video.id)
        val result = runCatching {
            checkpoints.saveClip(repository, context.contentResolver, video, progress) {
                it.write(1)
                repository.delete(video)
                1L
            }
        }
        assertTrue(result.exceptionOrNull() is IllegalStateException)
        assertEquals(0, progress.progress)
        assertEquals(null, repository.getById(video.id))
        assertTrue(folder.root.listFiles()!!.isEmpty())
    }

    @Test
    fun localCopies() = copies(null)

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun documentCopies() = copies(DownloadTestProvider(folder.root))

    @SuppressLint("NewApi")
    private fun copies(provider: DownloadTestProvider?) = runBlocking(Dispatchers.IO) {
        val resolver = (provider?.wrap(context) ?: context).contentResolver
        val original = folder.newFile("clip720.mp4").apply { writeText("prior") }
        val url = provider?.uri(original)?.toString() ?: original.path
        fun row() = OfflineVideo(
            url = url, clipId = "clip", quality = "720", downloadPath = provider?.tree?.toString() ?: folder.root.path,
        )
        for (error in listOf(IOException("disk full"), CancellationException("paused"))) {
            val video = row().register()
            val progress = DownloadProgress(1)
            val result = runCatching {
                checkpoints.saveClip(repository, resolver, video, progress) {
                    it.write(1)
                    throw error
                }
            }
            assertEquals(error, result.exceptionOrNull())
            assertEquals(url, video.url)
            assertEquals(0, progress.progress)
            assertEquals(listOf(original), folder.root.listFiles()!!.toList())
        }
        val urls = (1..2).map { id ->
            async {
                val video = row().register()
                val progress = DownloadProgress(id)
                checkpoints.saveClip(repository, resolver, video, progress) {
                    it.write(id)
                    1L
                }
                assertEquals(1L, progress.bytes)
                assertEquals(progress.maxProgress, progress.progress)
                val saved = requireNotNull(repository.getById(video.id))
                assertEquals(video.url, saved.url)
                assertEquals(saved.maxProgress, saved.progress)
                assertEquals(1L, saved.bytes)
                assertNotEquals(url, video.url)
                video.url
            }
        }.awaitAll()
        assertNotEquals(urls.first(), urls.last())
        assertEquals(listOf(1, 2), folder.root.listFiles()!!.filter { it != original }.map { it.readBytes().single().toInt() }.sorted())
        assertEquals("prior", original.readText())
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun providerRefusalKeepsPreviousCopy() = runBlocking {
        val provider = DownloadTestProvider(folder.root)
        val resolver = provider.wrap(context).contentResolver
        val original = folder.newFile("clip.mp4").apply { writeText("prior") }
        val url = provider.uri(original).toString()
        val video = OfflineVideo(url = url, clipId = "clip", downloadPath = provider.tree.toString())
        val progress = DownloadProgress(1)
        provider.denyCreation = true
        val result = runCatching { checkpoints.saveClip(repository, resolver, video, progress) { error("No transfer expected") } }
        assertTrue(result.isFailure)
        assertEquals(0, progress.progress)
        assertEquals(url, video.url)
        assertEquals(listOf(original), folder.root.listFiles()!!.toList())
        assertEquals("prior", original.readText())
    }

    @Test
    fun okHttp() = responses(null)

    @Test
    @SdkSuppress(minSdkVersion = 34)
    fun platformEngine() = responses(C.HTTP_ENGINE)

    @SuppressLint("NewApi")
    private fun responses(library: String?) = runBlocking(Dispatchers.IO) {
        if (library != null) check(module.httpEngine.value != null)
        val timeouts = AtomicReference<List<Int>>()
        val client = lazy {
            module.okHttpClient.value.forVideoDownloads().newBuilder()
                .addInterceptor { chain ->
                    timeouts.set(listOf(chain.connectTimeoutMillis(), chain.readTimeoutMillis(), chain.writeTimeoutMillis()))
                    chain.proceed(chain.request())
                }
                .build()
        }
        val prior = folder.newFile("clip.mp4").apply { writeText("prior") }
        suspend fun request(status: Int, body: String, length: Int = body.length, closeFailure: Boolean = false) {
            val video = OfflineVideo(clipId = "clip", downloadPath = folder.root.path).register()
            val progress = DownloadProgress(1)
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
                val responder = thread(isDaemon = true) {
                    try {
                        server.accept().use { socket ->
                            socket.soTimeout = 5000
                            val reader = socket.getInputStream().bufferedReader()
                            while (!reader.readLine().isNullOrEmpty()) Unit
                            socket.getOutputStream().write(
                                "HTTP/1.1 $status Test\r\nContent-Length: $length\r\nConnection: close\r\n\r\n$body".toByteArray(),
                            )
                        }
                    } catch (e: IOException) {
                        if (!server.isClosed) throw e
                    }
                }
                try {
                    val result = runCatching {
                        withTimeout(10_000) {
                            checkpoints.saveClip(repository, context.contentResolver, video, progress) { output ->
                                val sink = if (closeFailure) object : ByteArrayOutputStream() {
                                    override fun close() = throw IOException("close failed")
                                } else output
                                module.streamClip("http://127.0.0.1:${server.localPort}/clip", library, client, sink, 5000L)
                            }
                        }
                    }
                    if (status == 200 && body.isNotEmpty() && body.length == length && !closeFailure) {
                        result.getOrThrow()
                        assertEquals(body, File(requireNotNull(video.url)).readText())
                        assertEquals(length.toLong(), progress.bytes)
                    } else {
                        val error = result.exceptionOrNull()
                        assertTrue(error.toString(), error is IOException)
                        if (closeFailure) assertEquals("close failed", error?.message)
                        assertEquals(null, video.url)
                        assertEquals(0, progress.progress)
                        assertEquals(listOf(prior), folder.root.listFiles()!!.toList())
                    }
                    assertEquals("prior", prior.readText())
                } finally {
                    server.close()
                    responder.join(6000)
                    assertTrue(!responder.isAlive)
                }
            }
        }
        request(403, "denied")
        request(206, "part")
        request(200, "")
        request(200, "short", 10)
        if (library != null) request(200, "clip", closeFailure = true)
        request(200, "clip")
        assertEquals(library == null, client.isInitialized())
        if (library == null) assertEquals(listOf(300_000, 300_000, 300_000), timeouts.get())
    }
}
