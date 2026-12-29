package com.github.andreyasadchy.xtra.ui.saved.bookmarks

import android.graphics.Bitmap
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.db.AppDatabase
import com.github.andreyasadchy.xtra.model.helix.video.Video as HelixVideo
import com.github.andreyasadchy.xtra.model.ui.Bookmark
import com.github.andreyasadchy.xtra.model.ui.OfflineVideo
import com.github.andreyasadchy.xtra.model.ui.Video
import com.github.andreyasadchy.xtra.repository.BookmarksRepository
import com.github.andreyasadchy.xtra.repository.OfflineVideosRepository
import com.github.andreyasadchy.xtra.ui.main.MainViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class BookmarkRefreshStorageTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    @get:Rule val folder = TemporaryFolder(context.cacheDir)
    private val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
    private val dao = database.bookmarks()
    private val repository by lazy {
        BookmarksRepository(dao, database.bookmarkIgnoredUsers(), database.offlineVideos(), folder.root)
    }
    private val image = "https://example.invalid/preview.jpg"
    private val png by lazy {
        ByteArrayOutputStream().also {
            Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()
    }

    @After
    fun close() = database.close()

    @Test
    fun unchangedTypedBatchSkipsArtworkAndChangedTitlesReachAllStoredKeys() = runBlocking {
        val existing = folder.newFile().apply { writeBytes(png) }
        repeat(100) {
            dao.insert(Bookmark(videoId = it.toString(), title = "old", type = "ARCHIVE", thumbnail = existing.path))
        }
        val original = dao.getAll()
        val attempts = AtomicInteger()
        suspend fun refresh(title: String) = repository.refreshVideos(
            load = { ids ->
                assertEquals(100, ids.size)
                ids.map { HelixVideo(id = it, title = title, thumbnailURL = image) }
            },
            fetch = { _, _ -> attempts.incrementAndGet(); throw IOException("offline") },
        )
        assertTrue(refresh("old"))
        assertEquals(0, attempts.get())
        assertTrue(refresh("new"))
        assertEquals(100, attempts.get())
        val rows = dao.getAll()
        assertEquals(original.map { it.id }, rows.map { it.id })
        assertEquals(100, rows.count { it.title == "new" && it.type == "ARCHIVE" && it.thumbnail == existing.path })
        assertArrayEquals(png, existing.readBytes())
        assertFalse(repository.refreshVideos({ throw IOException("offline") }, { _, _ -> }))
        assertTrue(refresh("new"))
        assertEquals(100, attempts.get())
    }

    @Test
    fun missingArtworkUsesBoundedParallelTransfers() = runBlocking {
        repeat(12) { dao.insert(Bookmark(videoId = it.toString())) }
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val ready = CompletableDeferred<Unit>()
        withTimeout(10_000) {
            repository.refreshVideos(
                load = { ids -> ids.map { HelixVideo(id = it, thumbnailURL = image) } },
                fetch = { _, output ->
                    val count = active.incrementAndGet()
                    peak.updateAndGet { maxOf(it, count) }
                    if (count == 3) ready.complete(Unit)
                    ready.await()
                    output.write(png)
                    active.decrementAndGet()
                },
            )
        }
        assertEquals(3, peak.get())
        assertEquals(12, dao.getAll().count { it.thumbnail != null })
    }

    @Test
    fun manualRefreshTargetsSelectedDuplicateAndDoesNotLoseConcurrentRoles() = runBlocking {
        val prior = File(folder.newFolder("thumbnails"), "17").apply { writeBytes(png) }
        repeat(2) { dao.insert(Bookmark(videoId = "17", userId = "4", gameName = "game", thumbnail = prior.path)) }
        val (first, selected) = dao.getAll()
        val video = Video(id = "17", title = "updated", thumbnailURL = image, durationSeconds = 61)
        assertTrue(repository.refreshVideo(selected, video, manual = true) { _, output ->
            dao.updateRoles(selected.id, "4", "staff", "partner")
            output.write(png)
        })
        val result = requireNotNull(dao.getById(selected.id))
        assertEquals("updated", result.title)
        assertEquals("61", result.duration)
        assertEquals("game", result.gameName)
        assertEquals("staff", result.userType)
        assertEquals("partner", result.userBroadcasterType)
        assertNotEquals(prior.path, result.thumbnail)
        val fresh = File(requireNotNull(result.thumbnail))
        assertArrayEquals(png, fresh.readBytes())
        assertArrayEquals(png, prior.readBytes())
        assertEquals(null, dao.getById(first.id)?.title)
        repository.delete(selected)
        assertTrue(prior.exists())
        assertFalse(fresh.exists())
    }

    @Test
    fun downloadFromRefreshedBookmarkRetainsArtworkAfterRemoval() = runBlocking {
        val legacy = File(folder.newFolder("thumbnails"), "17").apply { writeText("old") }
        dao.insert(Bookmark(videoId = "17", thumbnail = legacy.path))
        val row = dao.getAll().single()
        assertTrue(repository.refreshVideo(row, Video(id = "17", thumbnailURL = image), manual = true) { _, output ->
            output.write(png)
        })
        val refreshed = dao.getAll().single()
        assertFalse(legacy.exists())
        val offline = OfflineVideosRepository(database.offlineVideos(), dao, folder.root)
        val logo = File(folder.newFolder("profile_pics"), "4").apply { writeBytes(png) }
        val client = lazy { okhttp3.OkHttpClient() }
        val model = MainViewModel(
            context, { error("GraphQL") }, { error("Helix") }, { error("player") }, { error("playback") },
            { offline }, { error("follows") }, lazyOf(null), lazy { error("executor") }, client,
        )
        val event = async(start = CoroutineStart.UNDISPATCHED) { model.startDownloadService.first() }
        model.downloadVideo(
            networkLibrary = null, filesDir = folder.root.path, id = refreshed.videoId, title = null,
            createdAt = null, type = null, channelId = "4", channelLogin = null, channelName = null,
            channelImage = logo.path, thumbnail = Video(thumbnailURL = refreshed.thumbnail).thumbnail,
            gameId = null, gameSlug = null, gameName = null, url = "https://example.invalid/video.m3u8",
            downloadPath = folder.root.path, quality = "720p", from = 0, to = 60_000, downloadChat = false,
            downloadChatEmotes = false, playlistToFile = false, wifiOnly = false,
        )
        val id = withTimeout(10_000) { event.await().first }
        val saved = requireNotNull(offline.getById(id))
        val artwork = File(requireNotNull(saved.thumbnail))
        assertEquals(logo.path, saved.channelLogo)
        assertNotEquals(refreshed.thumbnail, saved.thumbnail)
        assertArrayEquals(png, artwork.readBytes())
        repository.delete(refreshed)
        assertArrayEquals(png, artwork.readBytes())
        assertFalse(client.isInitialized())
        offline.delete(saved)
        assertFalse(artwork.exists())
    }

    @Test
    fun openDownloadDialogCanUseTheReplacementImageAndHistoryKeepsItsOwnReference() = runBlocking {
        val legacy = File(folder.newFolder("thumbnails"), "17").apply { writeBytes(png) }
        dao.insert(Bookmark(videoId = "17", thumbnail = legacy.path))
        val row = dao.getAll().single()
        assertTrue(repository.refreshVideo(row, Video(id = "17", thumbnailURL = image), manual = true) { _, output ->
            output.write(png)
        })
        assertFalse(legacy.exists())
        val offline = OfflineVideosRepository(database.offlineVideos(), dao, folder.root)
        val id = offline.saveVideoDownload(legacy.path, OfflineVideo(videoId = "17")).toInt()
        val saved = requireNotNull(offline.getById(id))
        val copy = File(requireNotNull(saved.thumbnail))
        assertArrayEquals(png, copy.readBytes())
        val fresh = dao.getAll().single()
        database.openHelper.writableDatabase.execSQL(
            "INSERT INTO video_history (id, position, updatedAt, thumbnailURL) VALUES (17, 45000, 1, ?)",
            arrayOf(requireNotNull(fresh.thumbnail)),
        )
        offline.delete(saved)
        assertFalse(copy.exists())
        repository.delete(fresh)
        val history = database.videoHistory().getContinueWatching(1).first().single()
        assertArrayEquals(png, File(requireNotNull(history.thumbnailURL)).readBytes())
    }

    @Test
    fun staleOrDeletedRowsCannotPublishArtwork() = runBlocking {
        dao.insert(Bookmark(videoId = "17", userId = "4"))
        val row = dao.getAll().single()
        val video = Video(id = "17", title = "late", thumbnailURL = image)
        assertFalse(repository.refreshVideo(row, video, manual = true) { _, output ->
            repository.updateChannel("4", "new", "New", "logo")
            output.write(png)
        })
        val edited = dao.getAll().single()
        assertEquals("New", edited.userName)
        assertEquals("logo", edited.userLogo)
        assertEquals(null, edited.title)
        assertFalse(repository.refreshVideo(edited, video, manual = true) { _, output ->
            dao.delete(edited)
            dao.insert(Bookmark(videoId = "17", title = "replacement"))
            output.write(png)
        })
        assertEquals("replacement", dao.getAll().single().title)
        assertTrue(File(folder.root, "thumbnails").listFiles()!!.isEmpty())
    }

    @Test
    fun missingImagesAreRepairedAndInvalidResponsesKeepTheGoodCopy() = runBlocking {
        dao.insert(Bookmark(videoId = "17", thumbnail = File(folder.root, "missing").path))
        val row = dao.getAll().single()
        val video = Video(id = "17", thumbnailURL = image)
        assertTrue(repository.refreshVideo(row, video, manual = false) { _, output -> output.write(png) })
        val repaired = dao.getAll().single()
        assertFalse(repository.refreshVideo(repaired, video, manual = true) { _, output -> output.write("bad".toByteArray()) })
        assertFalse(repository.refreshVideo(repaired, Video(id = "17"), manual = true) { _, _ -> throw AssertionError("placeholder") })
        val result = runCatching { repository.refreshVideo(repaired, video, manual = true) { _, _ -> throw CancellationException() } }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertArrayEquals(png, File(requireNotNull(dao.getAll().single().thumbnail)).readBytes())
    }
}
