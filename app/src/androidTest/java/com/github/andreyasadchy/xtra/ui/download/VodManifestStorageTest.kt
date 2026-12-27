package com.github.andreyasadchy.xtra.ui.download

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.db.AppDatabase
import com.github.andreyasadchy.xtra.model.ui.DownloadProgress
import com.github.andreyasadchy.xtra.model.ui.OfflineVideo
import com.github.andreyasadchy.xtra.repository.OfflineVideosRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class VodManifestStorageTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val original = """#EXTM3U
        |#EXT-X-MAP:URI="init.mp4"
        |#EXTINF:10,
        |0.m4s
        |#EXTINF:10,
        |1.m4s
        |#EXT-X-ENDLIST
    """.trimMargin()

    @Test fun playlistRejectsChangedManifest() = exercise(false)
    @Test fun exportRejectsChangedManifest() = exercise(true)

    @Test fun newPlaylistCommitsBothSegments() = exercise(false, complete = true)
    @Test fun newExportCommitsBothSegments() = exercise(true, complete = true)

    private fun exercise(export: Boolean, complete: Boolean = false) = runBlocking {
        val bound = CompletableDeferred<VideoDownloadService>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                bound.complete((binder as VideoDownloadService.ServiceBinder).getService())
            }
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        val dir = Files.createTempDirectory(context.cacheDir.toPath(), "vod-test").toFile()
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val intent = Intent(context, VideoDownloadService::class.java)
        assertTrue(context.bindService(intent, connection, Context.BIND_AUTO_CREATE))
        try {
            val service = withTimeout(10000) { bound.await() }
            val url = "https://example.invalid/v/720p/index.m3u8"
            val video = OfflineVideo(downloadPath = dir.path, fromTime = 0, toTime = 20000,
                downloadDate = 1234, playlistToFile = export, sourceUrl = url, videoId = "42", quality = "720p")
            assertTrue(!video.hasUnverifiedVodPartial())
            val dao = database.offlineVideos()
            val repository = OfflineVideosRepository(dao, database.bookmarks(), dir)
            val id = repository.save(video).toInt()
            video.id = id
            val progress = DownloadProgress(id)
            if (complete) {
                withTimeout(10000) {
                    service.storeVodManifest(video, progress, url, null, original, repository) { media, output ->
                        output.write(media.substringAfterLast('/').toByteArray())
                    }
                }
                assertEquals(2, progress.maxProgress)
                assertEquals(2, progress.progress)
                assertTrue(!video.hasUnverifiedVodPartial())
                val target = File(requireNotNull(video.url))
                if (export) {
                    assertEquals("init.mp40.m4s1.m4s", target.readText())
                } else {
                    for (name in listOf("init.mp4", "0.m4s", "1.m4s")) {
                        assertTrue(target.readText().contains(name))
                        assertEquals(name, File(target.parentFile, name).readText())
                    }
                }
                return@runBlocking
            }
            val interrupted = runCatching {
                service.storeVodManifest(video, progress, url, null, original, repository) { media, output ->
                    if (!media.endsWith("init.mp4")) checkVodResponse(403)
                    output.write("init".toByteArray())
                }
            }.exceptionOrNull()
            assertTrue(interrupted.toString(), interrupted is VodSourceFailure)
            val output = File(requireNotNull(video.url))
            assertTrue(output.length() > 0)
            // Simulate process recreation after one committed media fragment.
            if (export) output.appendText("prefix") else File(output.parentFile, "0.m4s").writeText("prefix")
            video.progress = 1
            if (export) video.bytes = output.length()
            val checkpoint = requireNotNull(repository.getById(id))
            assertEquals(video.vodManifestHash, checkpoint.vodManifestHash)
            assertEquals(video.url, checkpoint.url)
            checkpoint.progress = video.progress
            checkpoint.bytes = video.bytes
            repository.update(checkpoint)
            fun snapshot() = dir.walkTopDown().filter { it.isFile }.associate { it.name to it.readText() }
            val before = snapshot()
            for (changed in listOf(
                original.replace("1.m4s", "other.m4s"),
                original.replace("0.m4s", "other.m4s"),
                original.replace("init.mp4", "other.mp4"),
                original.replaceFirst(":10,", ":9,").replace(":10,", ":11,"),
            )) {
                val restored = requireNotNull(dao.getById(id))
                val failure = runCatching {
                    service.storeVodManifest(restored, DownloadProgress(id, 1, 2, restored.bytes),
                        "$url?fresh", null, changed, repository) { _, _ -> error("Fetched changed media") }
                }.exceptionOrNull()
                assertTrue(failure is IOException)
                assertEquals("VOD manifest changed", failure?.message)
                assertEquals(before, snapshot())
                assertEquals(1, restored.progress)
            }
        } finally {
            context.unbindService(connection)
            database.close()
            dir.deleteRecursively()
        }
    }
}
