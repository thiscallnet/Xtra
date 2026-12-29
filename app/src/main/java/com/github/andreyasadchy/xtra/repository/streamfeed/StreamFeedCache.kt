package com.github.andreyasadchy.xtra.repository.streamfeed

import com.github.andreyasadchy.xtra.db.AppDatabase
import com.github.andreyasadchy.xtra.db.CachedStreamFeedItem
import com.github.andreyasadchy.xtra.db.StreamFeedDao
import com.github.andreyasadchy.xtra.db.StreamFeedState
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.repository.datasource.StreamFeedPage
import com.github.andreyasadchy.xtra.repository.ProcessLocalFeedSnapshot
import com.github.andreyasadchy.xtra.repository.mergeFeedPage
import com.github.andreyasadchy.xtra.repository.datasource.isBroadcasterTypeFresh
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.json.JSONArray

private const val FEED_RETENTION_MS = 7 * 24 * 60 * 60 * 1_000L
private const val MAX_FEED_VARIANTS = 80

interface StreamFeedCacheStore {
    fun pagingSource(feedKey: StreamFeedKey): androidx.paging.PagingSource<Int, CachedStreamFeedItem>
    suspend fun state(feedKey: StreamFeedKey): StreamFeedState?
    suspend fun itemCount(feedKey: StreamFeedKey): Int
    suspend fun touchAccess(feedKey: StreamFeedKey, nowMs: Long)
    suspend fun markAttempt(feedKey: StreamFeedKey, nowMs: Long)
    suspend fun replaceAfterRefresh(
        feedKey: StreamFeedKey,
        page: StreamFeedPage,
        nowMs: Long,
    )
    suspend fun appendPage(
        feedKey: StreamFeedKey,
        page: StreamFeedPage,
        nowMs: Long,
    )
    suspend fun pruneStaleGeneration(feedKey: StreamFeedKey)
    suspend fun recordFailure(feedKey: StreamFeedKey, nowMs: Long, failureBackoffUntil: Long?, rateLimitUntil: Long?)
    suspend fun invalidatePrefix(prefix: String, nowMs: Long)
    suspend fun cleanup(nowMs: Long)
}

internal fun Stream.cacheItemKey(): String? {
    return channelId?.trim()?.takeIf { it.isNotEmpty() }?.let { "channel:$it" }
        ?: id?.trim()?.takeIf { it.isNotEmpty() }?.let { "stream:$it" }
        ?: channelLogin?.trim()?.takeIf { it.isNotEmpty() }?.let { "login:${it.lowercase()}" }
}

internal fun Stream.toCachedStreamFeedItem(
    feedKey: String,
    position: Int,
    generation: Long = 0L,
): CachedStreamFeedItem? {
    return cacheItemKey()?.let { itemKey ->
        CachedStreamFeedItem(
            feedKey = feedKey,
            itemKey = itemKey,
            position = position,
            streamId = id,
            channelId = channelId,
            channelLogin = channelLogin,
            channelName = channelName,
            channelImageURL = channelImageURL,
            gameId = gameId,
            gameSlug = gameSlug,
            gameName = gameName,
            title = title,
            thumbnailURL = thumbnailURL,
            createdAt = createdAt,
            viewerCount = viewerCount,
            tags = tags?.let(::encodeTags),
            broadcasterType = broadcasterType,
            broadcasterTypeFetchedAtEpochMs = broadcasterTypeFetchedAtEpochMs,
            generation = generation,
        )
    }
}

internal fun CachedStreamFeedItem.toStream(): Stream {
    val broadcasterStatusFresh = isBroadcasterTypeFresh(broadcasterTypeFetchedAtEpochMs)
    return Stream(
        id = streamId,
        channelId = channelId,
        channelLogin = channelLogin,
        channelName = channelName,
        channelImageURL = channelImageURL,
        gameId = gameId,
        gameSlug = gameSlug,
        gameName = gameName,
        title = title,
        thumbnailURL = thumbnailURL,
        createdAt = createdAt,
        viewerCount = viewerCount,
        tags = tags?.let(::decodeTags),
        thumbnailGeneration = generation,
        broadcasterType = broadcasterType.takeIf { broadcasterStatusFresh },
        broadcasterTypeFetchedAtEpochMs = broadcasterTypeFetchedAtEpochMs.takeIf { broadcasterStatusFresh },
    )
}

private fun encodeTags(tags: List<String>): String {
    return JSONArray().apply { tags.forEach(::put) }.toString()
}

private fun decodeTags(value: String): List<String>? {
    return runCatching {
        JSONArray(value).let { array ->
            List(array.length()) { index -> array.getString(index) }
        }
    }.getOrNull()
}

/**
 * Room is the durable bootstrap/offline store for stream-feed data. The
 * process-local active snapshot is the live UI source; replacement and page
 * application still persist their result in one SQLite transaction.
 */
class StreamFeedCache(
    private val database: AppDatabase,
    private val dao: StreamFeedDao = database.streamFeedDao(),
) : StreamFeedCacheStore {

    private val activeSnapshot = ProcessLocalFeedSnapshot<Stream>()

    override fun pagingSource(feedKey: StreamFeedKey) =
        if (feedKey.byWatchTime) dao.mostWatchedPagingSource(feedKey.value) else dao.pagingSource(feedKey.value)

    fun observeState(feedKey: StreamFeedKey) = dao.observeState(feedKey.value).distinctUntilChanged()

    fun activeItemsFlow(feedKey: StreamFeedKey, limit: Int): Flow<List<Stream>> {
        if (feedKey.byWatchTime) {
            return dao.mostWatchedItems(feedKey.value, limit).distinctUntilChanged().map { rows ->
                withContext(Dispatchers.Default) { rows.map(CachedStreamFeedItem::toStream) }
            }
        }
        return activeSnapshot.flow(feedKey.value, limit) {
            withContext(Dispatchers.IO) {
                dao.activeItems(feedKey.value).map(CachedStreamFeedItem::toStream)
            }
        }
    }

    fun allActiveItemsFlow(feedKey: StreamFeedKey): Flow<List<Stream>> = activeItemsFlow(feedKey, Int.MAX_VALUE)

    suspend fun activeChannelIds(key: StreamFeedKey): Set<String> =
        if (key.byWatchTime) withContext(Dispatchers.IO) {
            dao.activeChannelIds(key.value).filterNotNullTo(hashSetOf())
        } else {
            allActiveItemsFlow(key).first().mapNotNullTo(hashSetOf()) { it.channelId }
        }

    // Read the strip and its exclusions in one transaction so a refresh cannot split generations.
    internal fun rankedOverview(key: StreamFeedKey, limit: Int) =
        database.invalidationTracker.createFlow("stream_feed_items", "stream_feed_states", "viewing_intervals")
            .map {
                withContext(Dispatchers.IO) {
                    database.runInTransaction(java.util.concurrent.Callable {
                        dao.rankedItems(key.value, limit) to dao.activeChannelIds(key.value).filterNotNullTo(hashSetOf())
                    })
                }
            }
            .distinctUntilChanged()
            .map { (rows, ids) -> rows.map(CachedStreamFeedItem::toStream) to ids }
            .flowOn(Dispatchers.Default)

    override suspend fun state(feedKey: StreamFeedKey): StreamFeedState? = withContext(Dispatchers.IO) {
        dao.state(feedKey.value)
    }

    override suspend fun itemCount(feedKey: StreamFeedKey): Int = withContext(Dispatchers.IO) {
        dao.activeItemCount(feedKey.value)
    }

    override suspend fun touchAccess(feedKey: StreamFeedKey, nowMs: Long) = withContext(Dispatchers.IO) {
        database.runInTransaction {
            val current = dao.state(feedKey.value)
            if (current != null) {
                dao.deleteItemsExceptGeneration(feedKey.value, current.activeGeneration)
            }
            dao.insertState(
                (current ?: StreamFeedState(feedKey.value)).copy(
                    lastAccessAt = nowMs,
                    staleTailRetainedAt = null,
                )
            )
        }
    }

    override suspend fun markAttempt(feedKey: StreamFeedKey, nowMs: Long) = withContext(Dispatchers.IO) {
        database.runInTransaction {
            val current = dao.state(feedKey.value)
            if (current != null) {
                dao.deleteItemsExceptGeneration(feedKey.value, current.activeGeneration)
            }
            dao.insertState(
                (current ?: StreamFeedState(feedKey.value)).copy(
                    lastAttemptAt = nowMs,
                    lastAccessAt = nowMs,
                    staleTailRetainedAt = null,
                )
            )
        }
    }

    /** Replace the complete cached snapshot only after its network request succeeded. */
    override suspend fun replaceAfterRefresh(
        feedKey: StreamFeedKey,
        page: StreamFeedPage,
        nowMs: Long,
    ) = withContext(Dispatchers.IO) {
        var activeItems: List<Stream> = emptyList()
        database.runInTransaction {
            val current = dao.state(feedKey.value)
            val generation = (current?.activeGeneration ?: 0L) + 1L
            dao.deleteItems(feedKey.value)
            activeItems = persistPage(feedKey.value, emptyList(), page.items, generation)
            dao.insertState(
                StreamFeedState(
                    feedKey = feedKey.value,
                    nextCursor = page.nextCursor?.value,
                    lastSuccessAt = nowMs,
                    lastAttemptAt = nowMs,
                    lastAccessAt = nowMs,
                    failureBackoffUntil = null,
                    rateLimitUntil = null,
                    nextCursorApi = page.nextCursor?.api,
                    activeGeneration = generation,
                    staleTailRetainedAt = null,
                )
            )
        }
        activeSnapshot.publish(feedKey.value, activeItems)
    }

    /** Append a downloaded page while keeping an existing channel's position stable. */
    override suspend fun appendPage(
        feedKey: StreamFeedKey,
        page: StreamFeedPage,
        nowMs: Long,
    ) = withContext(Dispatchers.IO) {
        var activeItems: List<Stream> = emptyList()
        database.runInTransaction {
            val current = dao.state(feedKey.value) ?: StreamFeedState(feedKey.value)
            val generation = current.activeGeneration
            dao.deleteItemsExceptGeneration(feedKey.value, generation)
            val last = dao.lastPosition(feedKey.value, generation) ?: -1
            val existing = activeSnapshot.current(feedKey.value)?.takeIf {
                it.lastIndex == last && (it.isEmpty() || it.first().thumbnailGeneration == generation)
            } ?: run {
                val rows = dao.activeItems(feedKey.value)
                // Older refreshes could leave a gap when an item had no usable key.
                if (rows.lastIndex != last) {
                    dao.insertItems(rows.mapIndexed { index, row -> row.copy(position = index) })
                }
                rows.map(CachedStreamFeedItem::toStream)
            }
            activeItems = persistPage(feedKey.value, existing, page.items, generation)
            dao.insertState(
                current.copy(
                    nextCursor = page.nextCursor?.value,
                    lastSuccessAt = current.lastSuccessAt ?: nowMs,
                    lastAttemptAt = nowMs,
                    lastAccessAt = nowMs,
                    failureBackoffUntil = null,
                    rateLimitUntil = null,
                    nextCursorApi = page.nextCursor?.api,
                    staleTailRetainedAt = null,
                )
            )
        }
        activeSnapshot.publish(feedKey.value, activeItems)
    }

    private fun persistPage(
        key: String,
        existing: List<Stream>,
        page: List<Stream>,
        generation: Long,
    ): List<Stream> {
        val changes = ArrayList<CachedStreamFeedItem>(page.size)
        val snapshot = mergeFeedPage(existing, page, Stream::cacheItemKey, Stream::cacheItemKey) { stream, position ->
            changes.add(requireNotNull(stream.toCachedStreamFeedItem(key, position, generation)))
            stream.withThumbnailGeneration(generation)
        }
        if (changes.isNotEmpty()) dao.insertItems(changes)
        return snapshot
    }

    override suspend fun pruneStaleGeneration(feedKey: StreamFeedKey) = withContext(Dispatchers.IO) {
        database.runInTransaction {
            dao.state(feedKey.value)?.let { state ->
                dao.deleteItemsExceptGeneration(feedKey.value, state.activeGeneration)
                if (state.staleTailRetainedAt != null) {
                    dao.insertState(state.copy(staleTailRetainedAt = null))
                }
            }
        }
    }

    /** Keep old rows and lastSuccessAt intact when an automatic request fails. */
    override suspend fun recordFailure(
        feedKey: StreamFeedKey,
        nowMs: Long,
        failureBackoffUntil: Long?,
        rateLimitUntil: Long?,
    ) = withContext(Dispatchers.IO) {
        database.runInTransaction {
            val current = dao.state(feedKey.value) ?: StreamFeedState(feedKey.value)
            dao.insertState(
                current.copy(
                    lastAttemptAt = nowMs,
                    lastAccessAt = nowMs,
                    failureBackoffUntil = failureBackoffUntil,
                    rateLimitUntil = rateLimitUntil,
                    staleTailRetainedAt = null,
                )
            )
        }
    }

    override suspend fun invalidatePrefix(prefix: String, nowMs: Long) = withContext(Dispatchers.IO) {
        database.runInTransaction {
            dao.allStates()
                .filter { it.feedKey.startsWith(prefix) }
                .forEach { state ->
                    dao.insertState(
                        state.copy(
                            lastSuccessAt = null,
                            lastAccessAt = nowMs,
                        )
                    )
                }
        }
    }

    override suspend fun cleanup(nowMs: Long) = withContext(Dispatchers.IO) {
        val removedKeys = mutableSetOf<String>()
        database.runInTransaction {
            val cutoff = nowMs - FEED_RETENTION_MS
            val states = dao.allStates()
            states.filter { it.staleTailRetainedAt != null }
                .forEach { state ->
                    dao.deleteItemsExceptGeneration(state.feedKey, state.activeGeneration)
                    dao.insertState(state.copy(staleTailRetainedAt = null))
                }
            states.filter { it.lastAccessAt <= cutoff }
                .forEach { state ->
                    dao.deleteItems(state.feedKey)
                    dao.deleteState(state.feedKey)
                    removedKeys += state.feedKey
                }
            states.asSequence()
                .filter { it.lastAccessAt >= cutoff }
                .drop(MAX_FEED_VARIANTS)
                .forEach { state ->
                    dao.deleteItems(state.feedKey)
                    dao.deleteState(state.feedKey)
                    removedKeys += state.feedKey
                }
        }
        removedKeys.forEach(activeSnapshot::evict)
    }
}
