package com.github.andreyasadchy.xtra.ui.search

import com.github.andreyasadchy.xtra.model.ui.SearchHistoryItem

/** True when both entries are the same channel/category (id or login/slug match). */
internal fun SearchHistoryItem.sameAs(other: SearchHistoryItem): Boolean =
    kind == other.kind && (refId == other.refId || (slug != null && slug.equals(other.slug, true)))

// Followed entries all have zero opens and timestamps. Equal match ranks
// therefore keep source order. Only the first few of each rank can be shown.
internal fun List<SearchHistoryItem>.topFollowedMatches(
    query: String,
    recent: List<SearchHistoryItem>,
    limit: Int,
): List<SearchHistoryItem> {
    if (limit <= 0 || isEmpty() || query.isBlank()) return emptyList()
    val key = query.trim().lowercase()
    val matches = Array(4) { ArrayList<SearchHistoryItem>(limit) }
    for (item in this) {
        val rank = item.matchNormalized(key)
        if (rank == 0) continue
        val bucket = matches[rank - 1]
        if (bucket.size == limit || recent.any { it.sameAs(item) }) continue
        bucket.add(item)
        if (rank == 4 && bucket.size == limit) return bucket
    }
    return buildList {
        for (index in matches.indices.reversed()) {
            for (item in matches[index]) {
                add(item)
                if (size == limit) return@buildList
            }
        }
    }
}
