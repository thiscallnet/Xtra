package com.github.andreyasadchy.xtra.ui.following.overview

import com.github.andreyasadchy.xtra.model.ui.Stream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class OverviewFeedTest {
    @Test
    fun statusChangesReuseExclusionsOnlyWithinOneStreamSnapshot() {
        val keys = listOf(FollowingOverviewSections.RECOMMENDED)
        val feed = OverviewFeed(keys, List(500) { Stream(channelId = it.toString()) })
        for (status in listOf(LiveStatus.CHECKING, LiveStatus.CACHED, LiveStatus.CURRENT)) {
            val updated = feed.withStatus(status)
            assertEquals(status, updated.status)
            assertSame(feed.live, updated.live)
            assertSame(feed.liveIds, updated.liveIds)
        }
        val next = OverviewFeed(keys, listOf(Stream(channelId = "new"), Stream(channelId = null)))
        assertEquals(setOf("new"), next.withStatus(LiveStatus.CHECKING).liveIds)
        assertEquals(emptySet<String>(), OverviewFeed(listOf(FollowingOverviewSections.LIVE), feed.live).liveIds)
    }

    @Test
    fun onlyReadStreamsRequiredByVisibleShelves() {
        with(FollowingOverviewSections) {
            assertEquals(0, overviewFeedLimit(emptyList()))
            assertEquals(0, overviewFeedLimit(listOf(CONTINUE, UPCOMING)))
            assertEquals(12, overviewFeedLimit(listOf(LIVE, CONTINUE)))
            for (shelf in listOf(EXPECTED_SOON, RECENTLY_OFFLINE, RECOMMENDED)) {
                assertEquals(Int.MAX_VALUE, overviewFeedLimit(listOf(shelf)))
            }
        }
    }

    @Test
    fun excludeLiveChannelsBeyondTheVisibleStrip() {
        val streams = List(16) { Stream(channelId = it.toString()) }
        val keys = listOf(FollowingOverviewSections.LIVE, FollowingOverviewSections.RECOMMENDED)
        val feed = OverviewFeed(keys, streams)
        assertEquals(streams.take(12), feed.live)
        assertEquals((0..15).map { it.toString() }.toSet(), feed.liveIds)
    }
}
