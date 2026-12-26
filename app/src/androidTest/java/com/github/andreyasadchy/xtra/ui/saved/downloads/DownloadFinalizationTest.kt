package com.github.andreyasadchy.xtra.ui.saved.downloads

import androidx.core.content.FileProvider
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.db.AppDatabase
import com.github.andreyasadchy.xtra.model.ui.OfflineVideo
import com.github.andreyasadchy.xtra.repository.OfflineVideosRepository
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DownloadFinalizationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    @get:Rule val folder = TemporaryFolder(File(context.cacheDir, "live-clips").apply { mkdirs() })
    private val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
    private val repository = OfflineVideosRepository(database.offlineVideos(), database.bookmarks(), context.filesDir)
    private val model = DownloadsViewModel(context, repository)

    @After
    fun closeDatabase() = database.close()

    private suspend fun save(video: OfflineVideo): OfflineVideo {
        video.id = repository.save(video).toInt()
        return video
    }

    private suspend fun playlist(directory: File, vararg segments: String): OfflineVideo {
        val file = File(directory, "123.m3u8")
        file.writeText(buildString {
            appendLine("#EXTM3U")
            appendLine("#EXT-X-MAP:URI=\"init.mp4\"")
            segments.forEach {
                appendLine("#EXTINF:5,")
                appendLine(it)
            }
            appendLine("#EXT-X-ENDLIST")
        })
        File(directory, "init.mp4").writeText("INIT")
        return save(OfflineVideo(
            url = file.path, thumbnail = file.path, videoId = "v", downloadDate = 123,
            status = OfflineVideo.STATUS_DOWNLOADED, progress = 42, maxProgress = 42,
        ))
    }

    @Test
    fun conversionPreservesOrderRepeatedSegmentsAndOtherOwners() = runBlocking {
        val dir = folder.newFolder("v")
        val item = playlist(dir, "a.ts", "b.ts", "a.ts")
        val collision = folder.newFile("v123.ts").apply { writeText("another download") }
        val unrelated = File(dir, "notes").apply { writeText("keep") }
        File(dir, "a.ts").writeText("A")
        File(dir, "b.ts").writeText("B")
        File(dir, "other.m3u8").writeText("#EXTM3U\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:5,\nb.ts\n")

        model.convertToFile(item).join()
        val row = requireNotNull(repository.getById(item.id))
        assertEquals(OfflineVideo.STATUS_DOWNLOADED, row.status)
        assertEquals("INITABA", File(requireNotNull(row.url)).readText())
        assertEquals(row.url, row.thumbnail)
        assertEquals(3, row.maxProgress)
        assertEquals("another download", collision.readText())
        assertFalse(File(requireNotNull(item.url)).exists())
        assertFalse(File(dir, "a.ts").exists())
        assertEquals("B", File(dir, "b.ts").readText())
        assertEquals("INIT", File(dir, "init.mp4").readText())
        assertEquals("keep", unrelated.readText())
    }

    @Test
    fun failedCopyAndRejectedDatabaseCommitPreserveOriginalForRetry() = runBlocking {
        val dir = folder.newFolder("v")
        val item = playlist(dir, "a.ts", "b.ts")
        File(dir, "a.ts").writeText("A")
        val unrelated = File(dir, "notes").apply { writeText("keep") }
        suspend fun assertFailedConversion() {
            model.convertToFile(item).join()
            assertTrue(model.conversionFailed.value)
            model.acknowledgeConversionFailure()
            val row = requireNotNull(repository.getById(item.id))
            assertEquals(item.url, row.url)
            assertEquals(OfflineVideo.STATUS_DOWNLOADED, row.status)
            assertEquals(42, row.progress)
            assertEquals(42, row.maxProgress)
            assertTrue(File(requireNotNull(row.url)).isFile)
            assertEquals("A", File(dir, "a.ts").readText())
            assertEquals("INIT", File(dir, "init.mp4").readText())
            assertEquals(listOf(dir), folder.root.listFiles()!!.toList())
        }

        assertFailedConversion()
        File(dir, "b.ts").createNewFile()
        assertFailedConversion()
        File(dir, "b.ts").writeText("B")
        val db = database.openHelper.writableDatabase
        db.execSQL("""
            CREATE TRIGGER reject_conversion BEFORE UPDATE OF url ON videos
            WHEN NEW.url != OLD.url BEGIN SELECT RAISE(ABORT, 'rejected'); END
        """.trimIndent())
        assertFailedConversion()
        db.execSQL("DROP TRIGGER reject_conversion")
        db.execSQL("""
            CREATE TRIGGER watch_during_conversion AFTER UPDATE OF status ON videos
            WHEN NEW.status = ${OfflineVideo.STATUS_CONVERTING} BEGIN UPDATE videos SET last_watch_position = 456 WHERE id = NEW.id; END
        """.trimIndent())
        model.convertToFile(item).join()
        val row = requireNotNull(repository.getById(item.id))
        assertEquals("INITAB", File(requireNotNull(row.url)).readText())
        assertEquals(456L, row.lastWatchPosition)
        assertEquals("keep", unrelated.readText())
    }

    @Test
    fun anotherDownloadOfTheSamePlaylistKeepsAllInputs() = runBlocking {
        val dir = folder.newFolder("v")
        val item = playlist(dir, "a.ts")
        File(dir, "a.ts").writeText("A")
        save(OfflineVideo(url = item.url, status = OfflineVideo.STATUS_DOWNLOADED))

        model.convertToFile(item).join()
        assertEquals("INITA", File(requireNotNull(repository.getById(item.id)?.url)).readText())
        assertTrue(File(requireNotNull(item.url)).isFile)
        assertEquals("INIT", File(dir, "init.mp4").readText())
        assertEquals("A", File(dir, "a.ts").readText())
    }

    @Test
    fun finishLocalAndDocumentChatAtTheSavedByteOffset() = runBlocking {
        for (shared in listOf(false, true)) {
            for (started in listOf(false, true)) {
                val chat = folder.newFile()
                val prefix = "{\"title\":\"caf\u00e9\"" + if (started) ",\"comments\":[1" else ""
                chat.writeText(prefix + "unfinished tail")
                val url = if (shared) {
                    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", chat).toString()
                } else chat.path
                val item = save(OfflineVideo(
                    live = true, chatUrl = url, liveCommentsArrayStarted = started, chatBytes = prefix.toByteArray().size.toLong(),
                ))
                model.finishDownload(item).join()
                assertEquals(OfflineVideo.STATUS_DOWNLOADED, repository.getById(item.id)?.status)
                assertEquals(prefix + if (started) "]}" else "}", chat.readText())
            }
        }
    }

    @Test
    fun invalidCheckpointsNeverEraseOrPadTheLog() = runBlocking {
        for (offset in listOf(0L, 500L)) {
            val chat = folder.newFile().apply { writeText("partial") }
            val item = save(OfflineVideo(live = true, chatUrl = chat.path, chatBytes = offset))
            model.finishDownload(item).join()
            assertEquals("partial", chat.readText())
            assertEquals(OfflineVideo.STATUS_FAILED, repository.getById(item.id)?.status)
        }
    }
}
