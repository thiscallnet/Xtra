package com.github.andreyasadchy.xtra.ui.common

import com.github.andreyasadchy.xtra.ui.game.useHorizontalGameStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GameCardLayoutTest {
    @Test
    fun detailPreviewNeedsSpaceBesideItForTheChannel() {
        assertTrue(useHorizontalGameStream(true, 411, 434f, 1f))
        assertFalse(useHorizontalGameStream(false, 411, 434f, 1f))
        assertFalse(useHorizontalGameStream(true, 600, 434f, 1f))
        assertFalse(useHorizontalGameStream(true, 411, 280f, 1f))
        assertFalse(useHorizontalGameStream(true, 411, 434f, 2f))
    }

    @Test
    fun shortLandscapeRowsKeepTheirLabelsInView() {
        for (columns in 1..3) {
            assertTrue(gameCardLayout(columns, 914, 151, 1f).horizontal)
        }
        for (columns in 4..6) {
            val layout = gameCardLayout(columns, 914, 151, 1f)
            assertTrue(requireNotNull(layout.coverWidthDp) * 4 / 3 + 84 <= 151)
        }
    }

    @Test
    fun tallGridsKeepFullWidthArtAndSingleColumnKeepsCompactRows() {
        assertEquals(GameCardLayout(false), gameCardLayout(2, 411, 642, 1f))
        assertEquals(GameCardLayout(true, singleColumn = true), gameCardLayout(1, 411, 642, 1f))
        assertEquals(GameCardLayout(false), gameCardLayout(2, 914, 740, 1f))
    }
}
