package com.github.andreyasadchy.xtra.repository.streamfeed

import androidx.paging.AsyncPagingDataDiffer
import androidx.paging.PagingConfig
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListUpdateCallback
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.db.AppDatabase
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.repository.datasource.StreamFeedCursor
import com.github.andreyasadchy.xtra.repository.datasource.StreamFeedPage
import com.github.andreyasadchy.xtra.repository.datasource.StreamFeedPageLoader
import com.github.andreyasadchy.xtra.ui.main.StartupNetworkTasks
import com.github.andreyasadchy.xtra.util.C
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StreamFeedPagingIntegrationTest {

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
    fun startupRespectsFreshnessButReconnectStillForcesRefresh() = runBlocking {
        val cache = StreamFeedCache(database)
        val owner = SupervisorJob()
        val scope = CoroutineScope(owner + Dispatchers.IO)
        val maintenance = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var now = 1_000_000L
        val coordinator = StreamFeedRefreshCoordinator(cache, scope, { now }, { now }, false, maintenance)
        val loads = mutableListOf<String>()
        val page = StreamFeedPage(listOf(Stream(channelId = "live")), null)
        suspend fun simulate(name: String, fresh: Boolean, visible: Boolean, restored: Boolean): Int {
            val key = StreamFeedKey("top:$name")
            val spec = StreamFeedSpec(key, object : StreamFeedPageLoader {
                override suspend fun load(cursor: StreamFeedCursor?): StreamFeedPage {
                    loads.add(name)
                    return page
                }
            })
            if (fresh) cache.replaceAfterRefresh(key, page, now)
            coordinator.setVisibleFeed(spec)
            if (visible) coordinator.maybeRefresh(spec, RefreshReason.SCREEN_VISIBLE)
            now += 250L
            val startup = StartupNetworkTasks()
            if (restored) startup.markOffline()
            startup.dispatch(restored, { true }, coordinator::onNetworkAvailable, {}, {})
            withTimeout(5000L) { owner.children.toList().forEach { it.join() } }
            return loads.count { it == name }
        }
        try {
            val counts = listOf(
                simulate("fast", fresh = false, visible = true, restored = false),
                simulate("cached", fresh = true, visible = true, restored = false),
                simulate("cold", fresh = false, visible = false, restored = false),
                simulate("reconnect", fresh = true, visible = true, restored = true),
            )
            assertEquals(listOf(1, 0, 1, 1), counts)
        } finally {
            scope.cancel()
            maintenance.cancel()
        }
    }

    @Test
    fun refreshShowsOnlyFreshPagesWhileKeepingStaleTailOutOfTheList() = runBlocking {
        val cache = StreamFeedCache(database)
        val feedKey = StreamFeedKey("top:paging-tail")
        cache.replaceAfterRefresh(
            feedKey,
            StreamFeedPage(
                (0 until 90).map { Stream(channelId = "old-$it") },
                StreamFeedCursor(C.GQL, "old-page-4"),
            ),
            nowMs = 1L,
        )

        val cursors = mutableListOf<StreamFeedCursor?>()
        val loader = object : StreamFeedPageLoader {
            override suspend fun load(cursor: StreamFeedCursor?): StreamFeedPage {
                cursors += cursor
                return if (cursor == null) {
                    StreamFeedPage(
                        (0 until 30).map { Stream(channelId = "fresh-$it") },
                        StreamFeedCursor(C.GQL, "fresh-page-2"),
                    )
                } else {
                    assertEquals(StreamFeedCursor(C.GQL, "fresh-page-2"), cursor)
                    StreamFeedPage(
                        (30 until 60).map { Stream(channelId = "fresh-$it") },
                        nextCursor = null,
                    )
                }
            }
        }
        val coordinatorScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val coordinator = StreamFeedRefreshCoordinator(
            cache = cache,
            scope = coordinatorScope,
            maintenanceScope = coordinatorScope,
            wallClockMs = { 1_000_000L },
            elapsedRealtimeMs = { 1_000L },
            debugLoggingEnabled = false,
        )
        val pager = StreamFeedPager(cache, coordinator)
        val differ = AsyncPagingDataDiffer(
            diffCallback = object : DiffUtil.ItemCallback<Stream>() {
                override fun areItemsTheSame(oldItem: Stream, newItem: Stream): Boolean {
                    return oldItem.channelId == newItem.channelId
                }

                override fun areContentsTheSame(oldItem: Stream, newItem: Stream): Boolean {
                    return oldItem == newItem
                }
            },
            updateCallback = NoOpListUpdateCallback,
            mainDispatcher = Dispatchers.Main,
            workerDispatcher = Dispatchers.Default,
        )
        val collectionJob = launch(Dispatchers.Default) {
            pager.flow(
                spec = StreamFeedSpec(feedKey, loader),
                config = PagingConfig(pageSize = 30, initialLoadSize = 30, prefetchDistance = 3),
            ).collectLatest { differ.submitData(it) }
        }

        try {
            val ids = withContext(Dispatchers.Main) {
                withTimeout(5_000L) {
                    while (differ.itemCount == 0) delay(20L)
                    differ.getItem(0)
                    // The loader returns before Room invalidates and Paging presents the new rows.
                    while (differ.itemCount != 60) delay(20L)
                    // Room can report all 60 positions with the second page still represented by placeholders.
                    differ.getItem(59)
                    while (differ.snapshot().items.size != 60) delay(20L)
                    assertEquals(60, differ.itemCount)
                    differ.snapshot().items.map { it.channelId }
                }
            }
            assertEquals((0 until 60).map { "fresh-$it" }, ids)
            assertEquals(
                listOf(null, StreamFeedCursor(C.GQL, "fresh-page-2")),
                cursors,
            )
            assertEquals(null, database.streamFeedDao().state(feedKey.value)?.nextCursor)
        } finally {
            collectionJob.cancel()
            coordinatorScope.cancel()
        }
    }

    private object NoOpListUpdateCallback : ListUpdateCallback {
        override fun onInserted(position: Int, count: Int) = Unit
        override fun onRemoved(position: Int, count: Int) = Unit
        override fun onMoved(fromPosition: Int, toPosition: Int) = Unit
        override fun onChanged(position: Int, count: Int, payload: Any?) = Unit
    }
}
