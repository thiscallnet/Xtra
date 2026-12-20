package com.github.andreyasadchy.xtra.db

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.model.ui.OfflineVideo
import com.github.andreyasadchy.xtra.repository.OfflineVideosRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OfflineImportLookupTest {
    @Test
    fun importChecksSeeRemovalsAndInsertionsDuringTheSameSelection() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val repository = OfflineVideosRepository(database.offlineVideos(), database.bookmarks(), context.filesDir)
            val later = OfflineVideo(url = "content://test/later.mp4")
            later.id = repository.save(later).toInt()
            val urls = listOf("content://test/first.mp4", requireNotNull(later.url))
            assertTrue(repository.hasUrl(urls.last()))

            // The later item leaves Saved while the first file is processed.
            repository.save(OfflineVideo(url = urls.first()))
            repository.delete(later)
            assertFalse(repository.hasUrl(urls.last()))
            assertTrue(repository.hasUrl(urls.first()))
        } finally {
            database.close()
        }
    }
}
