package com.github.andreyasadchy.xtra.model.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class SearchHistoryRankTest {
    private fun item(title: String, slug: String? = null, opens: Int = 1) =
        SearchHistoryItem("channel", title, title, slug, null, opens, 0)

    @Test
    fun keepsWordBoundariesAndFindsLaterStrongMatches() {
        assertEquals(2, item("cab ab").matchRank(" AB "))
        assertEquals(1, item("game:one-two").matchRank("one-t"))
        assertEquals(3, item("game:one-two").matchRank("game:o"))
        assertEquals(4, item("Alias", "actual").matchRank("ACTUAL"))
        assertEquals(0, item("Alias").matchRank("   "))
        for (separator in " _-:") assertEquals(2, item("a${separator}Name").matchRank("na"))
    }

    @Test
    fun preservesMatchPriorityFrequencyAndStableTies() {
        val entries = listOf("ice", "Rice", "nice", "Ice Age", "icecream", "dune").map { item(it) }
        val frequent = item("ICED", opens = 5)
        assertEquals(listOf("ice", "ICED", "Ice Age", "icecream", "Rice", "nice"),
            (entries + frequent).ranked(" ICE ", now = 0).map { it.title })
    }
}
