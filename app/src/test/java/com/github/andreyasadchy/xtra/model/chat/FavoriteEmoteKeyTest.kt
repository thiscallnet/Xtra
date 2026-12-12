package com.github.andreyasadchy.xtra.model.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class FavoriteEmoteKeyTest {

    @Test
    fun providersWithTheSameNameAndIdRemainIndependent() {
        val twitch = Emote(name = "OMEGALUL", id = "same")
        val ffz = emote(Emote.CHANNEL_FFZ, "same", "OMEGALUL")

        assertEquals(FavoriteEmoteKey(EmoteProvider.TWITCH, "same"), twitch.favoriteKey())
        assertEquals(FavoriteEmoteKey(EmoteProvider.FFZ, "same"), ffz.favoriteKey())
    }

    @Test
    fun renamedEmoteKeepsItsFavoriteKey() {
        val before = emote(Emote.CHANNEL_BTTV, "bttv-id", "old_name")
        val after = emote(Emote.CHANNEL_BTTV, "bttv-id", "new_name")

        assertEquals(before.favoriteKey(), after.favoriteKey())
    }

    @Test
    fun reorderingAvailableFavoritesKeepsUnavailableSlots() {
        val hidden = FavoriteEmoteKey(EmoteProvider.FFZ, "hidden")
        val first = FavoriteEmoteKey(EmoteProvider.TWITCH, "first")
        val second = FavoriteEmoteKey(EmoteProvider.TWITCH, "second")
        val third = FavoriteEmoteKey(EmoteProvider.TWITCH, "third")

        val result = FavoriteEmoteCatalog.reorderAvailableFavorites(
            currentOrder = listOf(first, hidden, second, third),
            availableOrder = listOf(third, first, second),
        )

        assertEquals(listOf(third, hidden, first, second), result)
    }

    private fun emote(source: Int, id: String, name: String = "emote") = Emote(
        source = source,
        id = id,
        name = name,
    )
}
