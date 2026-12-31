package com.github.andreyasadchy.xtra.repository

import com.github.andreyasadchy.xtra.db.VideoPositionsDao
import com.github.andreyasadchy.xtra.model.VideoPosition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext

private const val SMALL_HISTORY_LIMIT = 128

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal fun VideoPositionsDao.observeLoadedPositions(ids: Flow<Set<Long>>): Flow<List<VideoPosition>> =
    // Read one extra row to distinguish a complete small history without a count
    // query. Room invalidates this sample even for writes outside the limit.
    observeSample(SMALL_HISTORY_LIMIT + 1).transformLatest { sample ->
        if (sample.size <= SMALL_HISTORY_LIMIT) {
            emit(sample)
        } else {
            val snapshot = PositionSnapshot()
            ids.distinctUntilChanged().collect { loaded ->
                // Keep the upstream paging snapshot on the main thread.
                emit(withContext(Dispatchers.Default) { snapshot.read(this@observeLoadedPositions, loaded) })
            }
        }
    }

private class PositionSnapshot {
    private var previous = emptySet<Long>()
    private val hits = mutableMapOf<Long, VideoPosition>()

    suspend fun read(dao: VideoPositionsDao, ids: Set<Long>): List<VideoPosition> {
        // Only query newly loaded IDs as pages append. Leave headroom under
        // SQLite's 999 bind variable limit on older Android versions.
        hits.keys.retainAll(ids)
        (ids - previous).chunked(900).forEach { batch ->
            dao.getByIds(batch).associateByTo(hits) { it.id }
        }
        previous = ids
        return hits.values.toList()
    }
}
