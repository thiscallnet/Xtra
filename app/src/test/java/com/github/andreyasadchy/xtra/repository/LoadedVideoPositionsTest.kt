package com.github.andreyasadchy.xtra.repository

import com.github.andreyasadchy.xtra.db.VideoPositionsDao
import com.github.andreyasadchy.xtra.model.VideoPosition
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

class LoadedVideoPositionsTest {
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
