package com.github.andreyasadchy.xtra.repository.datasource

import com.github.andreyasadchy.xtra.model.helix.user.User
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HelixUserLookupTest {
    @Test
    fun shuffledPartialResponseKeepsFirstMatchEvenWhenFieldsAreMissing() {
        val first = User(id = "a")
        val second = User(id = "b", login = "bee", profileImageURL = "image")
        val users = listOf(second, User(), first, User(id = "a", login = "later", profileImageURL = "later"))
        val byId = users.firstHelixUsersById()
        val channels = listOf("a", null, "missing", "b", "a")

        assertEquals(listOf(first, null, null, second, first), channels.map { it?.let(byId::get) })
        assertEquals(2, byId.size)
    }

    @Test
    fun emptyResponseHasNoMatches() {
        assertTrue(emptyList<User>().firstHelixUsersById().isEmpty())
    }
}
