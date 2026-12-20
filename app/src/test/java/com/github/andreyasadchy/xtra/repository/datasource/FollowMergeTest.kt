package com.github.andreyasadchy.xtra.repository.datasource

import com.github.andreyasadchy.xtra.model.ui.Game
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FollowMergeTest {
    @Test
    fun missingIdsRetainTheFirstLocalGame() {
        val rows = mutableListOf(Game(localFollow = true), Game(localFollow = true))
        mergeFollowedGames(rows, listOf(Game(viewerCount = 7)))
        assertEquals(2, rows.size)
        assertEquals(7, rows.first().viewerCount)
        assertNull(rows.last().viewerCount)
    }

    @Test
    fun gamesKeepFirstLocalMatchAndUpdateRepeatedRemoteGames() {
        val first = Game(id = "a", localFollow = true)
        val duplicate = Game(id = "a", localFollow = true)
        val added = Game(id = "b")
        val rows = mutableListOf(first, duplicate)
        mergeFollowedGames(rows, listOf(Game(id = "a", viewerCount = 5), added, Game(id = "b", viewerCount = 9)))
        assertEquals(listOf(first, duplicate, added), rows)
        assertTrue(first.localFollow && first.accountFollow && added.accountFollow)
        assertEquals(5, first.viewerCount)
        assertNull(duplicate.viewerCount)
        assertEquals(9, added.viewerCount)
    }
}
