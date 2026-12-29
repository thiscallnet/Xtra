package com.github.andreyasadchy.xtra.repository.datasource

import androidx.paging.PagingSource.LoadResult
import com.github.andreyasadchy.xtra.model.ui.User
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import com.github.andreyasadchy.xtra.ui.search.followedSearchItems
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class FollowedChannelsLookupTest {
    @Test
    fun failedEnrichmentAndCancellationLeaveProviderAndCursorRetryable() = runBlocking {
        val cursor = FollowedChannelCursor("first", "previous")
        val result = cursor.load {
            api = "second"
            offset = "next"
            error("enrichment failed")
        }
        assertTrue(result is LoadResult.Error)
        assertEquals(FollowedChannelCursor("first", "previous"), cursor)
        val cancelled = runCatching {
            cursor.load {
                offset = null
                throw CancellationException()
            }
        }
        assertTrue(cancelled.exceptionOrNull() is CancellationException)
        assertEquals("previous", cursor.offset)
        cursor.load {
            api = "second"
            offset = "next"
            LoadResult.Page(emptyList(), null, 2)
        }
        assertEquals(FollowedChannelCursor("second", "next"), cursor)
    }

    @Test
    fun orderedThenShuffledRepliesAndLateDuplicatesKeepExactOrder() {
        val rows = MutableList(1000) { User(it.toString()) }
        val channels = OrderedFollowedChannels()
        rows.forEach(channels::add)
        for (id in (0..499) + (500..999).reversed()) {
            val row = rows.first { it.id == id.toString() }
            assertSame(row, channels.removeFirst(row.id))
            rows.remove(row)
            rows.add(row)
            channels.add(row)
        }
        val duplicate = User("1")
        channels.add(duplicate)
        rows.add(duplicate)
        assertSame(rows.removeAt(1), channels.removeFirst("1"))
        assertEquals(rows, channels.rows.toList())
    }

    @Test
    fun reorderedPartialResponsesMatchListRemovalThroughSortAndSearch() {
        for (size in listOf(0, 4, 64, 65, 1000)) {
            val reference = MutableList(size) {
                User(if (it % 8 == 0) null else (it % 41).toString(), "tie", "local$it", localFollow = true)
            }
            val channels = OrderedFollowedChannels()
            reference.forEach(channels::add)
            fun replace(id: String?, name: String, remote: Boolean) {
                val old = reference.find { it.id == id }
                assertSame(old, channels.removeFirst(id))
                if (old == null && !remote) return
                if (old != null) reference.remove(old)
                val row = User(
                    id, "tie", name,
                    accountFollow = remote || old?.accountFollow == true,
                    localFollow = old?.localFollow == true,
                )
                reference.add(row)
                channels.add(row)
            }
            listOf("new", null, "2", "2", "1", null).forEachIndexed { index, id ->
                replace(id, "remote$index", true)
            }
            val requests = reference.mapNotNull { it.id }.chunked(100)
            assertEquals(requests, channels.rows.mapNotNull { it.id }.chunked(100))
            requests.forEach { ids ->
                ids.asReversed().drop(1).forEachIndexed { index, id -> replace(id, "detail$index", false) }
            }
            replace("unknown", "unused", false)
            replace(null, "nullable", false)
            val sorted = channels.rows.sortedBy { it.login }
            assertEquals(reference.sortedBy { it.login }, sorted)
            val suggestions = followedSearchItems(sorted)
            assertEquals(reference.map { it.id ?: it.login }, suggestions.map { it.refId })
            assertEquals(reference.map { it.name }, suggestions.map { it.title })
            assertEquals(true, suggestions.all { it.openCount == 0 && it.lastOpenedAt == 0L })
        }
    }

    @Test
    fun laterPagesKeepUpdatingSameFirstRowIncludingNullIds() {
        val rows = listOf(User(null), User("x"), User(null), User("x"))
        val index = rows.firstFollowedById()
        for (id in listOf(null, "x", "missing", "x", null)) {
            assertSame(rows.find { it.id == id }, index[id])
            index[id]?.lastBroadcast = "updated"
        }
        assertEquals(listOf("updated", "updated", null, null), rows.map { it.lastBroadcast })
    }
}
