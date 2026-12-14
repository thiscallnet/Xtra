package com.github.andreyasadchy.xtra.repository.streamfeed

import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.repository.mergeFeedPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class StreamFeedSnapshotTest {
    @Test
    fun onlyIncomingKeysAreWrittenAndOverlapsKeepTheirOriginalSlot() {
        val existing = List(400) { Stream(channelId = "$it") }
        val page = listOf(
            Stream(), Stream(channelId = "new"), Stream(channelId = "2", title = "updated"),
            Stream(channelId = "2", title = "duplicate"), Stream(channelId = "new"), Stream(channelId = "last"),
        )
        val writes = mutableListOf<Int>()
        val snapshot = mergeFeedPage(existing, page, Stream::cacheItemKey, Stream::cacheItemKey) { item, index ->
            writes.add(index)
            item
        }
        assertEquals(listOf(2, 400, 401), writes)
        assertSame(existing[1], snapshot[1])
        assertEquals("updated", snapshot[2].title)
        assertEquals(listOf("new", "last"), snapshot.drop(400).map { it.channelId })
    }

    @Test
    fun emptyPageRetainsSnapshotWithoutWrites() {
        val items = listOf(Stream(channelId = "live"))
        val result = mergeFeedPage(items, emptyList(), Stream::cacheItemKey, Stream::cacheItemKey) { _, _ ->
            error("Unexpected write")
        }
        assertSame(items, result)
    }
}
