package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.model.chat.Emote
import com.github.andreyasadchy.xtra.model.chat.TwitchEmote
import com.github.andreyasadchy.xtra.model.chat.TwitchEmoteGroup
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatAssetProvider
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogEmote
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatEmoteScope
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetKey
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class TwitchPickerOrderTest {
    private fun emote(name: String, owner: String?, type: String, channel: String? = "42"): Emote {
        val owned = TwitchEmote(ownerId = owner).isOwnedBy(channel)
        return Emote(name = name, twitchGroup = TwitchEmoteGroup.fromRestrictionType(type, ownedByChannel = owned))
    }

    @Test fun ownershipTakesPriorityWithoutChangingOtherGroupsOrAutocomplete() {
        val other = emote("other", "7", "follower")
        val global = emote("Kappa", null, "global")
        val sub = emote("Zed", "42", "subscriptions")
        val points = emote("apple", "42", "channelpoints")
        val original = listOf(other, global, sub, points)
        val catalog = ChatViewModel.PickerCatalog(original, emptyList())
        assertEquals(listOf(points, sub), catalog.channel)
        assertEquals(listOf(points, sub, other, global), catalog.twitchForDisplay)
        assertEquals(original, catalog.twitch)
        assertEquals(TwitchEmoteGroup.CURRENT_CHANNEL, TwitchEmoteGroup.entries.first())
        assertEquals(TwitchEmoteGroup.UNLOCKED, other.twitchGroup)
        assertEquals(TwitchEmoteGroup.GLOBAL, global.twitchGroup)
    }

    @Test fun failedRefreshKeepsLegacyChannelSelectionUntilOwnershipIsKnown() {
        val cached = ChatCatalogEmote(
            name = "wave",
            asset = ChatAssetSpec(ChatAssetKey("wave"), 28, 28, 28),
            provider = ChatAssetProvider.TWITCH,
            animated = false,
            scope = ChatEmoteScope.CHANNEL,
            twitchRestrictionType = "follower",
        )
        fun picker(entry: ChatCatalogEmote) = ChatViewModel.PickerCatalog(
            listOf(Emote(name = entry.name, twitchGroup = entry.twitchPickerGroup())),
            emptyList(),
        )
        val offline = picker(cached).copy(twitchFailed = true)
        assertEquals(listOf("wave"), offline.channel.map { it.name })
        assertEquals(0, picker(cached.copy(scope = ChatEmoteScope.GLOBAL)).channel.size)
        val refreshed = picker(cached.copy(twitchOwnedByChannel = false))
        assertEquals(0, refreshed.channel.size)
        assertEquals(listOf("wave"), refreshed.twitchForDisplay.map { it.name })
    }

    @Test fun missingOrUnrelatedOwnersNeverFillTheChannelTab() {
        val original = listOf(
            emote("a", null, "follower", null),
            emote("b", "", "channelpoints", ""),
            emote("c", "42", "subscriptions", "7"),
        )
        val catalog = ChatViewModel.PickerCatalog(original, emptyList())
        assertEquals(emptyList<Emote>(), catalog.channel)
        assertSame(original, catalog.twitchForDisplay)
    }
}
