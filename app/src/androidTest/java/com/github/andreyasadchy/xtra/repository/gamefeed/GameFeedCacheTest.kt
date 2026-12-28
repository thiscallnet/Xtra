package com.github.andreyasadchy.xtra.repository.gamefeed

import androidx.paging.PagingSource
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.db.AppDatabase
import com.github.andreyasadchy.xtra.model.ui.Game
import com.github.andreyasadchy.xtra.repository.datasource.GameFeedCursor
import com.github.andreyasadchy.xtra.repository.datasource.GameFeedPage
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GameFeedCacheTest {

    private lateinit var database: AppDatabase

    @Before
    fun createDatabase() {
        database = Room.inMemoryDatabaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext,
            AppDatabase::class.java,
        ).build()
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun appendPromotesStaleCategoriesAndPrunesOnlyAtTheRequestedEnd() = runBlocking {
        val key = GameFeedKey.top(null)
        val cache = GameFeedCache(database)
        val dao = database.gameFeedDao()
        val cursor = GameFeedCursor("gql", "next")
        cache.replaceAfterRefresh(key, GameFeedPage(games("a", "b", "c"), cursor), 1L, false, true)
        cache.replaceAfterRefresh(key, GameFeedPage(games("a"), cursor), 2L, true, false)
        val cold = GameFeedCache(database)
        cold.appendPage(key, GameFeedPage(games("d", "b", "d", "a"), cursor), 3L, false)
        val rows = dao.itemsForFeed(key.value)
        assertEquals(listOf("a", "d", "b", "c"), rows.map { it.gameId })
        assertEquals(listOf(0, 1, 2, 3), rows.map { it.position })
        assertEquals(rows.take(3), dao.activeItems(key.value))
        assertEquals(2L, dao.state(key.value)?.staleTailRetainedAt)
        cold.appendPage(key, GameFeedPage(emptyList(), null), 4L, true)
        assertEquals(rows.take(3), dao.itemsForFeed(key.value))
        assertEquals(null, dao.state(key.value)?.staleTailRetainedAt)
    }

    @Test
    fun automaticRefreshKeepsRoomRowsAndPagingUsesFreshGeneration() = runBlocking {
        val cache = GameFeedCache(database)
        val feedKey = GameFeedKey.top(null)

        cache.replaceAfterRefresh(
            feedKey,
            GameFeedPage(games("old-a", "old-b"), GameFeedCursor("gql", "old-next")),
            nowMs = 1L,
            preserveTail = false,
            pruneStaleOnEnd = true,
        )
        cache.replaceAfterRefresh(
            feedKey,
            GameFeedPage(games("old-a", "fresh-c"), GameFeedCursor("gql", "fresh-next")),
            nowMs = 2L,
            preserveTail = true,
            pruneStaleOnEnd = false,
        )

        assertEquals(
            listOf("id:old-a", "id:fresh-c", "id:old-b"),
            database.gameFeedDao().itemsForFeed(feedKey.value).map { it.itemKey },
        )
        val result = cache.pagingSource(feedKey).load(
            PagingSource.LoadParams.Refresh(
                key = null,
                loadSize = 30,
                placeholdersEnabled = false,
            )
        )
        assertTrue(result is PagingSource.LoadResult.Page)
        assertEquals(
            listOf("id:old-a", "id:fresh-c"),
            (result as PagingSource.LoadResult.Page).data.map { it.itemKey },
        )
    }

    @Test
    fun repeatedRefreshDropsObsoleteRowsBeforeColdAppend() = runBlocking {
        val key = GameFeedKey.top(null)
        val cache = GameFeedCache(database)
        val dao = database.gameFeedDao()
        val cursor = GameFeedCursor("gql", "next")
        val all = (1..465).map { Game(id = it.toString(), name = "Game $it") }
        val first = GameFeedPage(all.take(30), cursor)
        val second = GameFeedPage(all.subList(30, 60), cursor)
        cache.replaceAfterRefresh(key, GameFeedPage(all, cursor), 1L, false, true)
        cache.replaceAfterRefresh(key, first, 2L, true, false)
        cache.appendPage(key, second, 3L, false)
        assertEquals(465, dao.itemsForFeed(key.value).size)

        cache.replaceAfterRefresh(key, first, 4L, true, false)
        val cold = GameFeedCache(database)
        cold.recordFailure(key, 5L, 10L, null)
        assertEquals(all.take(30).map { it.id }, dao.activeItems(key.value).map { it.gameId })
        assertEquals(all.take(60).map { it.id }, dao.itemsForFeed(key.value).map { it.gameId })
        assertEquals("next", cold.state(key)?.nextCursor)
        cold.appendPage(key, second, 11L, false)
        assertEquals(dao.activeItems(key.value), dao.itemsForFeed(key.value))
        assertEquals(60, cold.itemCount(key))
        assertEquals(null, cold.state(key)?.staleTailRetainedAt)
    }

    @Test
    fun expiredTailIsRemovedWithoutDroppingTheLastActiveGeneration() = runBlocking {
        val key = GameFeedKey.top(null)
        val cache = GameFeedCache(database)
        val cursor = GameFeedCursor("gql", "next")
        cache.replaceAfterRefresh(key, GameFeedPage(games("a", "b"), cursor), 1L, false, true)
        cache.replaceAfterRefresh(key, GameFeedPage(games("c"), cursor), 2L, true, false)
        val expiredAt = 2L + GameFeedFreshnessPolicy.MAX_RETAINED_STALE_TAIL_AGE_MS
        cache.replaceAfterRefresh(key, GameFeedPage(games("d"), cursor), expiredAt, true, false)
        assertEquals(listOf("d", "c"), database.gameFeedDao().itemsForFeed(key.value).map { it.gameId })
        assertEquals(expiredAt, cache.state(key)?.staleTailRetainedAt)
    }

    private fun games(vararg names: String): List<Game> = names.map { name ->
        Game(id = name, slug = name, name = name)
    }
}
