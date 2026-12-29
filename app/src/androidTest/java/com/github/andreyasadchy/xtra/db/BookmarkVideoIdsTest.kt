package com.github.andreyasadchy.xtra.db

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.model.ui.Bookmark
import com.github.andreyasadchy.xtra.repository.BookmarksRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BookmarkVideoIdsTest {
    @Test
    fun projectedMembershipMatchesFullRowsIncludingNullAndDuplicateIds() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val dao = db.bookmarks()
            listOf("1", "2", "1", null).forEach { dao.insert(Bookmark(videoId = it)) }
            val rows = dao.getAll()
            val ids = BookmarksRepository(dao, db.bookmarkIgnoredUsers(), db.offlineVideos(), context.filesDir).videoIds().first()
            for (id in listOf("1", "2", "3", null)) {
                assertEquals(rows.any { it.videoId == id }, id in ids)
            }
        } finally {
            db.close()
        }
    }
}
