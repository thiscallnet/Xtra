package com.github.andreyasadchy.xtra.repository.streamfeed

import com.github.andreyasadchy.xtra.model.ui.Stream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamFeedSnapshotTest {

    @Test
    fun successfulEmptyRefreshProducesAnEmptySnapshot() {
        val items = refreshCachedItems("top:test", emptyList(), generation = 2L)

        assertTrue(items.isEmpty())
    }

    @Test
    fun appendOnlyExtendsTheCurrentRefreshGeneration() {
        val existing = refreshCachedItems(
            "top:test",
            listOf(Stream(channelId = "a"), Stream(channelId = "b")),
            generation = 1L,
        ) + refreshCachedItems(
            "top:test",
            listOf(Stream(channelId = "old-tail")),
            generation = 0L,
        )

        val appended = appendCachedPage(
            "top:test",
            existing,
            listOf(Stream(channelId = "c")),
            generation = 1L,
        )

        assertEquals(listOf("channel:a", "channel:b", "channel:c"), appended.map { it.itemKey })
        assertTrue(appended.all { it.generation == 1L })
    }
}
