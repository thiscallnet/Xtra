package com.github.andreyasadchy.xtra.db

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.repository.gamefeed.GameFeedCache
import com.github.andreyasadchy.xtra.repository.gamefeed.GameFeedKey
import com.github.andreyasadchy.xtra.repository.streamfeed.StreamFeedCache
import com.github.andreyasadchy.xtra.repository.streamfeed.StreamFeedKey
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class FeedPruningTest {
    @Test
    fun terminalPruningOnlyWritesStateWhenClearingATimestamp() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val streams = StreamFeedCache(db)
            val games = GameFeedCache(db)
            val streamKey = StreamFeedKey("top:prune")
            val gameKey = GameFeedKey.top(null)
            val streamState = StreamFeedState(streamKey.value, activeGeneration = 2L, lastSuccessAt = 123L)
            val gameState = GameFeedState(gameKey.value, activeGeneration = 2L, lastSuccessAt = 123L)
            val streamDao = db.streamFeedDao()
            val gameDao = db.gameFeedDao()
            streamDao.insertState(streamState.copy(staleTailRetainedAt = 1L))
            gameDao.insertState(gameState.copy(staleTailRetainedAt = 1L))
            val sql = db.openHelper.writableDatabase
            sql.execSQL("CREATE TABLE state_writes (kind TEXT)")
            for (kind in listOf("stream", "game")) {
                sql.execSQL("CREATE TRIGGER count_${kind}_writes AFTER INSERT ON ${kind}_feed_states " +
                    "BEGIN INSERT INTO state_writes VALUES ('$kind'); END")
            }
            suspend fun prune() {
                streams.pruneStaleGeneration(streamKey)
                games.pruneStaleGeneration(gameKey)
            }
            prune()
            assertEquals(streamState, streamDao.state(streamKey.value))
            assertEquals(gameState, gameDao.state(gameKey.value))

            // Legacy stale rows may still exist even without a retained-tail timestamp.
            streamDao.insertItems(listOf(
                CachedStreamFeedItem(streamKey.value, "old", 0, generation = 1L),
                CachedStreamFeedItem(streamKey.value, "active", 1, generation = 2L),
            ))
            gameDao.insertItems(listOf(
                CachedGameFeedItem(gameKey.value, "old", 0, generation = 1L),
                CachedGameFeedItem(gameKey.value, "active", 1, generation = 2L),
            ))
            repeat(100) { prune() }
            assertEquals(listOf("active"), streamDao.itemsForFeed(streamKey.value).map { it.itemKey })
            assertEquals(listOf("active"), gameDao.itemsForFeed(gameKey.value).map { it.itemKey })
            sql.query("SELECT kind FROM state_writes ORDER BY kind").use { cursor ->
                val writes = buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
                assertEquals(listOf("game", "stream"), writes)
            }
        } finally {
            db.close()
        }
    }
}
