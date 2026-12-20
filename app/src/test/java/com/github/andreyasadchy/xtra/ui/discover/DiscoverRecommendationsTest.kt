package com.github.andreyasadchy.xtra.ui.discover

import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.ui.common.sameStreamIdentity
import com.github.andreyasadchy.xtra.ui.common.streamIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class DiscoverRecommendationsTest {
    @Test
    fun unrelatedUpdatesReuseRowsButNewSnapshotsReplaceThem() {
        val filter = DiscoverRecommendations()
        val a = Stream(channelId = "a")
        val b = Stream(channelId = "b")
        val unknown = Stream()
        val top = listOf(a)
        val candidates = listOf(a, unknown, b)
        val visible = filter.filter(top, candidates)
        assertEquals(listOf(unknown, b), visible)
        assertSame(visible, filter.filter(top, candidates))
        val updated = Stream(channelId = "b", viewerCount = 500)
        assertEquals(listOf(updated), filter.filter(top, listOf(a, updated)))
        assertEquals(listOf(a, unknown), filter.filter(listOf(b), candidates))
        assertSame(candidates, filter.filter(emptyList(), candidates))
        assertEquals(emptyList<Stream>(), filter.filter(top, emptyList()))
    }

    @Test
    fun cardIdentityPreservesChannelPriorityAndFallbacks() {
        val items = listOf(
            Stream(channelId = "1", id = "2"), Stream(channelId = "1", id = "3"),
            Stream(channelId = " ", id = "1"), Stream(id = "1"), Stream(channelLogin = "One"),
            Stream(channelLogin = "ONE"), Stream(channelName = "One"), Stream(), Stream(channelId = ""),
        )
        for (a in items) for (b in items) {
            assertEquals(a.streamIdentity() == b.streamIdentity(), a.sameStreamIdentity(b))
        }
    }
}
