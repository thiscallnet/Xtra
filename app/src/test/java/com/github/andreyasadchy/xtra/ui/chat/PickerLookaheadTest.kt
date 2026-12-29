package com.github.andreyasadchy.xtra.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PickerLookaheadTest {
    @Test
    fun lookaheadSkipsEarlierCellsAndPreservesGroupedOrder() {
        val catalog = EmojiPickerCatalog.items
        val readIndices = mutableListOf<Int>()
        val rows = object : AbstractList<EmojiPickerItem?>() {
            override val size = catalog.size
            override fun get(index: Int): EmojiPickerItem? {
                readIndices += index
                return if (index % 10 == 0) null else catalog[index]
            }
        }
        val position = rows.size - 40
        val limit = EmotePickerImageLoader.LOOKAHEAD_PREFETCH_LIMIT
        val expectedIndices = (position + 1..rows.lastIndex).filter { it % 10 != 0 }.take(limit)
        val result = rows.pickerItemsAfter(position).filterNotNull().take(limit).toList()
        assertEquals(limit, result.size)
        assertEquals(expectedIndices.map(catalog::get), result)
        assertEquals((position + 1..expectedIndices.last()).toList(), readIndices)
        assertTrue(rows.pickerItemsAfter(rows.lastIndex).none())
    }

    @Test
    fun overlappingLookaheadReusesArtworkAndCopiesResolveTheirOwnValue() {
        val catalog = EmojiPickerCatalog.items
        val item = catalog.first()
        val original = item.artwork
        assertTrue(original === item.artwork)
        assertEquals(Twemoji.asset(catalog.last().value), item.copy(value = catalog.last().value).artwork)
        assertEquals(item, EmojiPickerCatalog.findByAlias(item.alias))
    }
}
