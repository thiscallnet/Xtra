package com.github.andreyasadchy.xtra.model.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class AvailableFavoritesTest {
    @Test fun preservesOrderProviderAndBestScopeAcrossRenames() {
        val favorites = listOf("TWITCH", "FFZ", "SEVENTV").map { FavoriteEmote(it, "42", 0) }
        val twitch = Emote("shared", id = "42")
        val channel = Emote("renamed", source = Emote.CHANNEL_STV, id = "42")
        val matches = FavoriteEmoteCatalog.availableFavorites(favorites, listOf(
            Emote("shared", source = Emote.GLOBAL_STV, id = "42"),
            channel, twitch, Emote("later", source = Emote.CHANNEL_STV, id = "42"),
        ))
        assertEquals(2, matches.size)
        assertSame(twitch, matches.first())
        assertSame(channel, matches.last())
    }
}
