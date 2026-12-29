package com.github.andreyasadchy.xtra.ui.common

import android.content.ContextWrapper
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.db.AppDatabase
import com.github.andreyasadchy.xtra.model.ui.Video
import com.github.andreyasadchy.xtra.repository.BookmarksRepository
import com.github.andreyasadchy.xtra.repository.VideoBookmarks
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class VideoActionsTest {
    private val video = Video(
        id = "17", channelLogin = "login", channelName = "Name", gameId = "42",
        gameSlug = "slug", gameName = "Game", title = "Title", createdAt = "2026-01-01",
        thumbnailURL = "https://example.invalid/{width}x{height}", durationSeconds = 73,
        type = "archive", animatedPreviewURL = "https://example.invalid/preview",
    )

    @Test
    fun downloadDialogKeepsVideoAndChannelMetadata() {
        val args = video.downloadDialog().requireArguments()
        assertEquals("video", args.getString("type"))
        assertEquals("17", args.getString("videoId"))
        assertEquals("Name", args.getString("channelName"))
        assertEquals("login", args.getString("channelLogin"))
        assertEquals("42", args.getString("gameId"))
        assertEquals("slug", args.getString("gameSlug"))
        assertEquals("Game", args.getString("gameName"))
        assertEquals("Title", args.getString("title"))
        assertEquals("2026-01-01", args.getString("createdAt"))
        assertEquals("https://example.invalid/1280x720", args.getString("thumbnail"))
        assertEquals(73, args.getInt("durationSeconds"))
        assertEquals("archive", args.getString("videoType"))
        assertEquals(video.animatedPreviewURL, args.getString("animatedPreviewUrl"))
        val channel = Video(channelId = "8", channelImageURL = "https://example.invalid/avatar-70x70.png")
        val missing = channel.downloadDialog().requireArguments()
        assertEquals("8", missing.getString("channelId"))
        assertEquals(channel.channelImage, missing.getString("channelImage"))
        assertEquals(-1, missing.getInt("durationSeconds"))
    }

    @Test
    fun bookmarkToggleSavesAndRemovesMetadataAndArtwork() = checkToggle(200)

    @Test
    fun missingArtworkDoesNotPreventBookmarking() = checkToggle(404)

    private fun checkToggle(status: Int) = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as XtraApp
        val directory = File(app.cacheDir, UUID.randomUUID().toString()).apply { check(mkdir()) }
        val context = object : ContextWrapper(app) {
            override fun getFilesDir() = directory
        }
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(status).message("fixture").body("thumbnail".toResponseBody()).build()
            }.build()
            val repository = BookmarksRepository(db.bookmarks(), db.bookmarkIgnoredUsers(), db.offlineVideos(), directory)
            val bookmarks = VideoBookmarks(
                context, repository, app.xtraModule.graphQLRepository, app.xtraModule.helixRepository,
                lazyOf(null), lazy { error("Unexpected engine request") }, lazyOf(client),
            )
            coroutineScope { bookmarks.toggle(this, video) }
            val row = db.bookmarks().getAll().single()
            assertEquals(setOf("17"), bookmarks.videoIds().first())
            assertEquals(video.title, row.title)
            assertEquals(video.channelName, row.userName)
            assertEquals(video.gameSlug, row.gameSlug)
            assertEquals(video.animatedPreviewURL, row.animatedPreviewURL)
            assertEquals("73", row.duration)
            val file = File(directory, "thumbnails/17")
            assertEquals(file.path, row.thumbnail)
            if (status == 200) assertEquals("thumbnail", file.readText()) else assertFalse(file.exists())
            coroutineScope { bookmarks.toggle(this, video) }
            assertTrue(bookmarks.videoIds().first().isEmpty())
            assertFalse(file.exists())
        } finally {
            db.close()
            directory.deleteRecursively()
        }
    }
}
