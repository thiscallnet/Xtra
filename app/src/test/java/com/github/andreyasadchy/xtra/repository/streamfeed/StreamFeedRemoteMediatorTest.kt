package com.github.andreyasadchy.xtra.repository.streamfeed

import androidx.paging.ExperimentalPagingApi
import androidx.paging.LoadType
import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.paging.RemoteMediator
import com.github.andreyasadchy.xtra.db.CachedStreamFeedItem
import com.github.andreyasadchy.xtra.db.StreamFeedState
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.repository.datasource.StreamFeedPage
import com.github.andreyasadchy.xtra.repository.datasource.StreamFeedCursor
import com.github.andreyasadchy.xtra.repository.datasource.StreamFeedPageLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

@OptIn(ExperimentalPagingApi::class)
class StreamFeedRemoteMediatorTest {

    @Test
    fun cancellationIsNotConvertedToMediatorError() = runBlocking {
        val now = 1_000_000L
        val key = StreamFeedKey("top:mediator-cancellation")
        val cache = FakeCache(key, emptyList(), StreamFeedState(key.value, lastSuccessAt = 0L))
        val cancellation = CancellationException("cancelled")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val coordinator = StreamFeedRefreshCoordinator(cache, scope, { now }, { 1_000L }, false)
        val loader = object : StreamFeedPageLoader {
            override suspend fun load(cursor: StreamFeedCursor?): StreamFeedPage {
                assertTrue(coordinator.isRefreshing(key).first())
                throw cancellation
            }
        }
        val mediator = StreamFeedRemoteMediator(StreamFeedSpec(key, loader), cache, coordinator, { now })

        mediator.initialize()

        assertThrows(CancellationException::class.java) {
            runBlocking { mediator.load(LoadType.REFRESH, emptyPagingState()) }
        }
        assertTrue(!coordinator.isRefreshing(key).first())
        scope.cancel()
    }

    @Test
    fun initialFailureCanBeRetriedWithoutLeavingTheMediatorLoading() = runBlocking {
        val now = 1_000_000L
        val key = StreamFeedKey("top:mediator-retry")
        val cache = FakeCache(key, emptyList(), StreamFeedState(key.value, lastSuccessAt = 0L))
        var loads = 0
        val observed = mutableListOf<String?>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val coordinator = StreamFeedRefreshCoordinator(
            cache, scope, { now }, { 1_000L }, false,
            onLivePage = { streams -> observed.addAll(streams.map { it.channelId }) },
        )
        val loader = object : StreamFeedPageLoader {
            override suspend fun load(cursor: StreamFeedCursor?): StreamFeedPage {
                assertTrue(coordinator.isRefreshing(key).first())
                loads++
                if (loads == 1) error("offline")
                return StreamFeedPage(listOf(Stream(channelId = "fresh")), null)
            }
        }
        val mediator = StreamFeedRemoteMediator(StreamFeedSpec(key, loader), cache, coordinator, { now })

        assertEquals(RemoteMediator.InitializeAction.LAUNCH_INITIAL_REFRESH, mediator.initialize())
        assertTrue(mediator.load(LoadType.REFRESH, emptyPagingState()) is RemoteMediator.MediatorResult.Error)
        assertTrue(!coordinator.isRefreshing(key).first())
        val retry = mediator.load(LoadType.REFRESH, emptyPagingState())

        assertTrue(retry is RemoteMediator.MediatorResult.Success)
        assertTrue(!coordinator.isRefreshing(key).first())
        assertEquals(2, loads)
        assertEquals(listOf("fresh"), observed)
        assertEquals(listOf("channel:fresh"), cache.rows.map { it.itemKey })
        scope.cancel()
    }

    private fun emptyPagingState(): PagingState<Int, CachedStreamFeedItem> {
        return PagingState(
            pages = emptyList(),
            anchorPosition = null,
            config = PagingConfig(pageSize = 30),
            leadingPlaceholderCount = 0,
        )
    }

    private class FakeCache(
        private val key: StreamFeedKey,
        var rows: List<CachedStreamFeedItem>,
        var currentState: StreamFeedState?,
    ) : StreamFeedCacheStore {
        override fun pagingSource(feedKey: StreamFeedKey): PagingSource<Int, CachedStreamFeedItem> = error("unused")

        override suspend fun state(feedKey: StreamFeedKey): StreamFeedState? = currentState

        override suspend fun itemCount(feedKey: StreamFeedKey): Int = rows.size

        override suspend fun touchAccess(feedKey: StreamFeedKey, nowMs: Long) {
            currentState = (currentState ?: StreamFeedState(feedKey.value)).copy(lastAccessAt = nowMs)
        }

        override suspend fun markAttempt(feedKey: StreamFeedKey, nowMs: Long) {
            currentState = (currentState ?: StreamFeedState(feedKey.value)).copy(lastAttemptAt = nowMs)
        }

        override suspend fun replaceAfterRefresh(
            feedKey: StreamFeedKey,
            page: StreamFeedPage,
            nowMs: Long,
        ) {
            rows = page.items.distinctBy { it.cacheItemKey() }.mapIndexedNotNull { index, stream ->
                stream.toCachedStreamFeedItem(feedKey.value, index)
            }
            currentState = StreamFeedState(
                feedKey.value,
                page.nextCursor?.value,
                nowMs,
                nowMs,
                nowMs,
                nextCursorApi = page.nextCursor?.api,
            )
        }

        override suspend fun appendPage(
            feedKey: StreamFeedKey,
            page: StreamFeedPage,
            nowMs: Long,
        ) = Unit

        override suspend fun pruneStaleGeneration(feedKey: StreamFeedKey) {
            rows = rows.filter { it.generation == currentState?.activeGeneration }
        }

        override suspend fun recordFailure(feedKey: StreamFeedKey, nowMs: Long, failureBackoffUntil: Long?, rateLimitUntil: Long?) {
            currentState = (currentState ?: StreamFeedState(feedKey.value)).copy(
                lastAttemptAt = nowMs,
                failureBackoffUntil = failureBackoffUntil,
                rateLimitUntil = rateLimitUntil,
            )
        }

        override suspend fun invalidatePrefix(prefix: String, nowMs: Long) = Unit

        override suspend fun cleanup(nowMs: Long) = Unit
    }
}
