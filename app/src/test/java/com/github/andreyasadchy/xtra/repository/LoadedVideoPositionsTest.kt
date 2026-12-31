package com.github.andreyasadchy.xtra.repository

import com.github.andreyasadchy.xtra.db.VideoPositionsDao
import com.github.andreyasadchy.xtra.model.VideoPosition
import com.github.andreyasadchy.xtra.ui.player.isVideoCompleted
import com.github.andreyasadchy.xtra.ui.player.resolveVideoResumePosition
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

class LoadedVideoPositionsTest {
    @Test
    fun completedVideoRestartsBeforeAndAfterThePageQueryFinishes() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val completed = VideoPosition(42, 60_000)
        val dao = object : VideoPositionsDao {
            override fun observeCount() = flowOf(10000)
            override suspend fun getByIds(ids: List<Long>): List<VideoPosition> {
                started.complete(Unit)
                release.await()
                return listOf(completed)
            }
            override suspend fun getAll() = error("Unexpected full history scan")
            override fun getById(id: Long) = completed
            override fun insert(position: VideoPosition) = error("Unexpected write")
            override fun deleteAll() = error("Unexpected delete")
        }
        fun tap(listPosition: Long?): Long {
            if (isVideoCompleted(listPosition, 60)) return 0L
            return resolveVideoResumePosition(null, dao.getById(42).position, null, 60)
        }
        val ids = MutableStateFlow(emptySet<Long>())
        val updates = dao.observeLoadedPositions(ids).produceIn(this)
        try {
            withTimeout(5000) {
                val previous = updates.receive()
                ids.value = setOf(42L)
                started.await()
                assertEquals(0L, tap(previous.singleOrNull()?.position))
                release.complete(Unit)
                assertEquals(0L, tap(updates.receive().single().position))
            }
        } finally {
            updates.cancel()
        }
    }

    @Test
    fun remoteZeroAndPartialProgressWinAndRestoreKeepsTheEndOffset() {
        assertEquals(0L, resolveVideoResumePosition(0, 30_000, null, 60))
        assertEquals(30_000L, resolveVideoResumePosition(30_000, 60_000, null, 60))
        assertEquals(0L, resolveVideoResumePosition(61_000, null, null, 60))
        assertEquals(60_000L, resolveVideoResumePosition(null, null, 60_000, 60))
        assertEquals(60_000L, resolveVideoResumePosition(null, 60_000, null, 0))
        assertEquals(59_999L, resolveVideoResumePosition(null, 59_999, null, 60))
    }

    @Test
    fun appendQueriesOnlyNewIdsAndKeepsMissesUntilDropped() = runBlocking {
        val batches = mutableListOf<List<Long>>()
        val dao = object : VideoPositionsDao {
            override fun observeCount() = flowOf(10000)
            override suspend fun getByIds(ids: List<Long>): List<VideoPosition> {
                batches.add(ids)
                return ids.filter { it != 2L }.map { VideoPosition(it, 0) }
            }
            override suspend fun getAll() = error("Unexpected full history scan")
            override fun getById(id: Long) = error("Unexpected individual lookup")
            override fun insert(position: VideoPosition) = error("Unexpected write")
            override fun deleteAll() = error("Unexpected delete")
        }
        val ids = MutableStateFlow(setOf(1L, 2L))
        val updates = dao.observeLoadedPositions(ids).produceIn(this)
        try {
            withTimeout(5000) {
                assertEquals(1L, updates.receive().single().id)
                ids.value += 3L
                assertEquals(setOf(1L, 3L), updates.receive().map { it.id }.toSet())
                ids.value = setOf(3L)
                assertEquals(3L, updates.receive().single().id)
                ids.value += 2L
                assertEquals(3L, updates.receive().single().id)
                assertEquals(listOf(listOf(1L, 2L), listOf(3L), listOf(2L)), batches)
            }
        } finally {
            updates.cancel()
        }
    }
}
