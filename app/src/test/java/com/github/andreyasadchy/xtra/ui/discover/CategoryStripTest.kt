package com.github.andreyasadchy.xtra.ui.discover

import com.github.andreyasadchy.xtra.db.CachedGameFeedItem
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CategoryStripTest {
    @Test
    fun onlySkipUnchangedVisibleGames() {
        val items = List(12) { CachedGameFeedItem("feed", "key$it", it, gameId = "$it") }
        val last = items.last()
        assertTrue(sameCategoryStrip(items, items.map { it.copy(generation = 2) }))
        assertFalse(sameCategoryStrip(items, emptyList()))
        assertFalse(sameCategoryStrip(emptyList(), items))
        assertFalse(sameCategoryStrip(items, items.reversed()))
        for (changed in listOf(
            last.copy(feedKey = "other"), last.copy(itemKey = "other"),
            last.copy(gameId = "other"), last.copy(gameSlug = "slug"),
            last.copy(gameName = "name"), last.copy(boxArtURL = "image"),
            last.copy(viewerCount = 0), last.copy(broadcasterCount = 3), last.copy(tags = "[]"),
        )) {
            assertFalse(sameCategoryStrip(items, items.dropLast(1) + changed))
        }
    }
}
