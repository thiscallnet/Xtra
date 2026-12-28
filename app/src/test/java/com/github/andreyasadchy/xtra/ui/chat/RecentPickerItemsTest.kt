package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.model.chat.Emote
import com.github.andreyasadchy.xtra.model.chat.RecentEmote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class RecentPickerItemsTest {
    private fun recent(name: String) = RecentEmote(name, 0L)

    @Test
    fun preservesExactFirstMatchAndRecentOrderAcrossCatalogChanges() {
        val first = Emote(name = "Same", id = "1")
        val second = Emote(name = "Same", id = "2")
        val lower = Emote(name = "same")
        val recents = listOf("same", "missing", "Same", "SAME", "Same").map(::recent)
        val items = recentPickerItems(recents) { listOf(Emote(), first, second, lower) }
        assertEquals(3, items.size)
        assertSame(lower, items[0])
        assertSame(first, items[1])
        assertSame(first, items[2])
        val refreshed = recentPickerItems(recents) { listOf(second) }
        assertEquals(2, refreshed.size)
        assertSame(second, refreshed.first())
        assertTrue(recentPickerItems(recents) { emptyList() }.isEmpty())
    }

    @Test
    fun emptyRecentsSkipCatalogAndEarlyMatchesSkipTheTail() {
        assertTrue(recentPickerItems(emptyList()) { error("unexpected catalog load") }.isEmpty())
        val catalog = CountingCatalog()
        assertSame(catalog.items.first(), recentPickerItems(listOf(recent("0"))) { catalog }.single())
        assertEquals(1, catalog.reads)
        catalog.reads = 0
        val items = recentPickerItems(listOf(recent("1"), recent("0"))) { catalog }
        assertEquals(listOf("1", "0"), items.map { it.name })
        assertEquals(2, catalog.reads)
    }

    @Test
    fun missingRecentsScanCatalogOnce() {
        val catalog = CountingCatalog()
        val recents = List(RecentEmote.MAX_SIZE) { recent("missing$it") }
        val baseline = recents.mapNotNull { recent -> catalog.find { it.name == recent.name } }
        assertEquals(recents.size * catalog.size, catalog.reads)
        catalog.reads = 0
        assertEquals(baseline, recentPickerItems(recents) { catalog })
        assertEquals(catalog.size, catalog.reads)
    }

    private class CountingCatalog : AbstractList<Emote>() {
        val items = List(1000) { Emote(name = it.toString()) }
        var reads = 0
        override val size get() = items.size
        override fun get(index: Int): Emote {
            reads++
            return items[index]
        }
    }
}
