package com.github.andreyasadchy.xtra.repository

import com.github.andreyasadchy.xtra.db.VideoPositionsDao
import com.github.andreyasadchy.xtra.model.VideoPosition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

internal fun VideoPositionsDao.observeLoadedPositions(ids: Flow<Set<Long>>): Flow<List<VideoPosition>> =
    // Room emits even when an update leaves the count unchanged. Each emission
    // discards both cached hits and misses, including on a collector restart.
    observeCount().map { PositionSnapshot(it) }
        .combine(ids.distinctUntilChanged()) { snapshot, loaded ->
            // The upstream paging snapshot must still be read on the main thread.
            withContext(Dispatchers.Default) { snapshot.read(this@observeLoadedPositions, loaded) }
        }

private class PositionSnapshot(private val count: Int) {
    private var all: List<VideoPosition>? = null
    private var previous = emptySet<Long>()
    private val hits = mutableMapOf<Long, VideoPosition>()

    suspend fun read(dao: VideoPositionsDao, ids: Set<Long>): List<VideoPosition> {
        if (count == 0) return emptyList()
        if (count <= 128) {
            return all ?: dao.getAll().also { all = it }
        }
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
