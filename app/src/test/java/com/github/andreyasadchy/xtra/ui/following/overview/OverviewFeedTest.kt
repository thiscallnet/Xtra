package com.github.andreyasadchy.xtra.ui.following.overview

import com.github.andreyasadchy.xtra.model.ui.Stream
import org.junit.Assert.assertEquals
import org.junit.Test

class OverviewFeedTest {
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
