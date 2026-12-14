package com.github.andreyasadchy.xtra.repository

import android.os.Process
import android.util.Log
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.db.AppDatabase
import com.github.andreyasadchy.xtra.model.ui.Game
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.repository.datasource.GameFeedPage
import com.github.andreyasadchy.xtra.repository.datasource.StreamFeedPage
import com.github.andreyasadchy.xtra.repository.gamefeed.GameFeedCache
import com.github.andreyasadchy.xtra.repository.gamefeed.GameFeedKey
import com.github.andreyasadchy.xtra.repository.streamfeed.StreamFeedCache
import com.github.andreyasadchy.xtra.repository.streamfeed.StreamFeedKey
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.system.measureNanoTime

class FeedPaginationWorkloadTest {
    @Test
    fun paginate() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val streams = StreamFeedCache(db)
            val games = GameFeedCache(db)
            val sKey = StreamFeedKey("top:benchmark")
            val gKey = GameFeedKey.top(null)
            val streamPages = List(16) { p ->
                StreamFeedPage(List(30) {
                    val id = (p * 29 + it).toString()
                    Stream(channelId = id, channelName = "Channel $id", title = "Live $id", viewerCount = p,
                        tags = listOf("English", "Speedrun"), thumbnailURL = "https://example.org/$id.jpg")
                }, null)
            }
            val gamePages = List(16) { p ->
                GameFeedPage(List(30) { Game(id = (p * 29 + it).toString(), name = "Game $it", viewerCount = p) }, null)
            }
            repeat(7) { run ->
                streams.replaceAfterRefresh(sKey, streamPages.first(), 1L)
                games.replaceAfterRefresh(gKey, gamePages.first(), 1L, false, true)
                val s = measureNanoTime {
                    for (i in 1..15) streams.appendPage(sKey, streamPages[i], i + 1L)
                }
                val g = measureNanoTime {
                    for (i in 1..15) games.appendPage(gKey, gamePages[i], i + 1L, true)
                }
                assertEquals(465, streams.itemCount(sKey))
                assertEquals(465, games.itemCount(gKey))
                val labels = measureNanoTime {
                    repeat(500) { TwitchApiHelper.formatCount(2012 + it * 31, true) }
                }
                Log.i("FeedWorkload", "pid=${Process.myPid()} run=$run streamsUs=${s / 1000} gamesUs=${g / 1000} labelsUs=${labels / 1000}")
            }
        } finally {
            db.close()
        }
    }
}
