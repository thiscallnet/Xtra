package com.github.andreyasadchy.xtra.ui.search

import com.github.andreyasadchy.xtra.model.ui.SearchHistoryItem
import com.github.andreyasadchy.xtra.model.ui.ranked
import org.junit.Assert.assertEquals
import org.junit.Test

class FollowedMatchesTest {
    private fun channel(id: String, name: String, login: String?) =
        SearchHistoryItem("channel", id, name, login, null, 0, 0L)

    @Test
    fun boundedMatchesKeepRankingTiesAndExcludeRecentsBeforeLimiting() {
        val names = listOf("cat", "scatter", "big cat", "CATer", "a-cat", "other", "?land")
        val followed = List(140) { i -> channel("$i", names[i % names.size], if (i % 3 == 0) null else "cat$i") }
        val recent = listOf(followed.first(), channel("different", "Other", "CAT1"))
        for (query in listOf("  CAt ", "big c", "CAT1", "?", "missing", "ter")) {
            for (limit in 0..4) {
                val expected = followed.ranked(query).filter { row -> recent.none { it.sameAs(row) } }.take(limit)
                assertEquals(expected, followed.topFollowedMatches(query, recent, limit))
            }
        }
        assertEquals(emptyList<SearchHistoryItem>(), followed.topFollowedMatches(" ", recent, 4))
    }
}
