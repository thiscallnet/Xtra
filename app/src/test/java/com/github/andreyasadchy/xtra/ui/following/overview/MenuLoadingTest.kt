package com.github.andreyasadchy.xtra.ui.following.overview

import com.github.andreyasadchy.xtra.repository.RecommendationAccountKey
import com.github.andreyasadchy.xtra.repository.RecommendationAuthMode
import com.github.andreyasadchy.xtra.repository.RecommendationMenu
import com.github.andreyasadchy.xtra.repository.menuKey
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MenuLoadingTest {
    @Test
    fun coldRowsAppendInOrderAndRefreshNeverHidesVisibleRows() {
        val sections = listOf(
            FollowingOverviewSection("live", 1, 2),
            FollowingOverviewSection("recommended", 1, 2, isLoading = true),
            FollowingOverviewSection("continue", 1, 2),
        )
        assertEquals(sections.take(2), revealedSections(sections, 0))
        assertEquals(sections, revealedSections(sections, 3))
        val ready = sections.map { it.copy(isLoading = false) }
        assertEquals(ready, revealedSections(ready, 2))
    }

    @Test
    fun concurrentShelvesShareEvenAnUnavailableResult() = runBlocking {
        var calls = 0
        val read = RefreshRead<List<String>?> {
            calls++
            yield()
            null
        }
        assertEquals(listOf(null, null), listOf(async { read.get() }, async { read.get() }).awaitAll())
        assertEquals(1, calls)
    }

    @Test
    fun snapshotsAreScopedByAccountAuthAndMenuWithoutPersistingCredentialIdentity() {
        val key = RecommendationAccountKey("42", "user", RecommendationAuthMode.WEB, 12345)
        val menu = RecommendationMenu.OVERVIEW
        assertEquals("OVERVIEW:WEB:42", key.menuKey(menu))
        assertNotEquals(key.menuKey(menu), key.copy(userId = "43").menuKey(menu))
        assertNotEquals(key.menuKey(menu), key.copy(authMode = RecommendationAuthMode.ANONYMOUS).menuKey(menu))
        assertNotEquals(key.menuKey(menu), key.menuKey(RecommendationMenu.DISCOVER))
        assertNull(key.copy(userId = null).menuKey(menu))
    }
}
