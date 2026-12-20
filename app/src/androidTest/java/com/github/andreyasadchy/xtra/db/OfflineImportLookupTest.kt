package com.github.andreyasadchy.xtra.db

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.model.ui.OfflineVideo
import com.github.andreyasadchy.xtra.repository.OfflineVideosRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OfflineImportLookupTest {
    @Test
    fun prefetchSpansBatchesAndMissingFilesAreRechecked() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val repository = OfflineVideosRepository(database.offlineVideos(), database.bookmarks(), context.filesDir)
            val urls = List(1001) { "content://test/$it.mp4" }
            repository.save(OfflineVideo(url = urls.first()))
            repository.save(OfflineVideo(url = urls.last()))
            repository.save(OfflineVideo(url = null))
            val saved = repository.prefetchExistingUrls(urls + urls.first())
            assertEquals(setOf(urls.first(), urls.last()), saved)
            assertFalse(repository.hasUrl(urls[500]))
            repository.save(OfflineVideo(url = urls[500]))
            assertTrue(repository.hasUrl(urls[500]))
        } finally {
            database.close()
        }
    }
}
