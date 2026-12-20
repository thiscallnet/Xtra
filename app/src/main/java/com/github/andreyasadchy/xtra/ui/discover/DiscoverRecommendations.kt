package com.github.andreyasadchy.xtra.ui.discover

import com.github.andreyasadchy.xtra.model.ui.Stream

/** The Discover state collector receives immutable shelf snapshots. Game and
 * loading updates can reuse the same filtered list and skip nested shelf diffs. */
internal class DiscoverRecommendations {
    private var top: List<Stream>? = null
    private var recommendations: List<Stream>? = null
    private var visible = emptyList<Stream>()

    fun filter(topStreams: List<Stream>, candidates: List<Stream>): List<Stream> {
        if (topStreams === top && candidates === recommendations) return visible
        top = topStreams
        recommendations = candidates
        visible = if (topStreams.isEmpty() || candidates.isEmpty()) candidates else {
            val excluded = topStreams.mapNotNullTo(HashSet()) { it.channelId }
            candidates.filterNot { it.channelId in excluded }
        }
        return visible
    }
}
