package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.model.chat.Emote
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogSnapshot
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PickerGroupsTest {
    private val twitch = Emote(name = "Twitch")
    private val channel = Emote(name = "Same", source = Emote.CHANNEL_STV)
    private val global = Emote(name = "Same", source = Emote.GLOBAL_STV)
    private val personal = Emote(name = "Personal", source = Emote.PERSONAL_STV)
    private val legacy = Emote(name = "Unknown", source = Emote.CHANNEL_BTTV, hasUnknownScope = true)
    private val ffz = Emote(name = "FFZ", source = Emote.CHANNEL_FFZ)
    private val thirdParty = listOf(personal, global, ffz, channel, legacy)

    @Test
    fun emptyChannelRetainsProviderFailureAfterTwitchSucceeds() {
        val cached = ChatViewModel.PickerCatalog(emptyList(), emptyList())
        val state = ChatCatalogState(
            snapshot = ChatCatalogSnapshot(revision = 1L),
            hydrated = true,
            structuralCatalogSettled = true,
            thirdPartyRefreshFailed = true,
        )
        val result = cached.withRefreshState(state)
        assertTrue(channelPickerItems(result.channel, result.thirdParty).isEmpty())
        assertFalse(result.twitchLoading)
        assertFalse(result.twitchFailed)
        assertTrue(result.thirdPartyFailed)
        assertFalse(cached.withRefreshState(state.copy(thirdPartyRefreshFailed = false)).thirdPartyFailed)
    }

    @Test
    fun thisChannelKeepsAvailableSetsWhenOtherProvidersAreMissing() {
        assertEquals(listOf(twitch), channelPickerItems(listOf(twitch), emptyList()))
        assertEquals(listOf(PickerGroup.CHANNEL_STV, PickerGroup.CHANNEL_FFZ),
            providerGroups(channelPickerItems(emptyList(), thirdParty)).keys.toList())
        assertEquals(listOf(PickerGroup.TWITCH, PickerGroup.CHANNEL_STV, PickerGroup.CHANNEL_FFZ),
            providerGroups(channelPickerItems(listOf(twitch), thirdParty)).keys.toList())
    }

    @Test
    fun providerTabKeepsScopeAndProviderIncludingUnknownCacheEntries() {
        assertEquals(listOf(PickerGroup.CHANNEL_STV, PickerGroup.CHANNEL_FFZ, PickerGroup.GLOBAL_STV,
            PickerGroup.PERSONAL_STV, PickerGroup.LEGACY_BTTV),
            providerGroups(thirdParty + Emote(name = " ", source = Emote.CHANNEL_BTTV)).keys.toList())
    }
}
