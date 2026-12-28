package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.model.chat.Emote
import com.github.andreyasadchy.xtra.model.chat.RecentEmote
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatEmoteScope

internal enum class PickerGroup(val provider: String, val scope: ChatEmoteScope? = null) {
    TWITCH("Twitch"),
    CHANNEL_STV("7TV", ChatEmoteScope.CHANNEL),
    CHANNEL_BTTV("BTTV", ChatEmoteScope.CHANNEL),
    CHANNEL_FFZ("FFZ", ChatEmoteScope.CHANNEL),
    GLOBAL_STV("7TV", ChatEmoteScope.GLOBAL),
    GLOBAL_BTTV("BTTV", ChatEmoteScope.GLOBAL),
    GLOBAL_FFZ("FFZ", ChatEmoteScope.GLOBAL),
    PERSONAL_STV("7TV", ChatEmoteScope.PERSONAL),
    LEGACY_STV("7TV"),
    LEGACY_BTTV("BTTV"),
    LEGACY_FFZ("FFZ"),
}

internal fun Emote.pickerGroup(): PickerGroup = when (source) {
    Emote.CHANNEL_STV -> if (hasUnknownScope) PickerGroup.LEGACY_STV else PickerGroup.CHANNEL_STV
    Emote.CHANNEL_BTTV -> if (hasUnknownScope) PickerGroup.LEGACY_BTTV else PickerGroup.CHANNEL_BTTV
    Emote.CHANNEL_FFZ -> if (hasUnknownScope) PickerGroup.LEGACY_FFZ else PickerGroup.CHANNEL_FFZ
    Emote.GLOBAL_STV -> if (hasUnknownScope) PickerGroup.LEGACY_STV else PickerGroup.GLOBAL_STV
    Emote.GLOBAL_BTTV -> if (hasUnknownScope) PickerGroup.LEGACY_BTTV else PickerGroup.GLOBAL_BTTV
    Emote.GLOBAL_FFZ -> if (hasUnknownScope) PickerGroup.LEGACY_FFZ else PickerGroup.GLOBAL_FFZ
    Emote.PERSONAL_STV -> PickerGroup.PERSONAL_STV
    else -> PickerGroup.TWITCH
}

internal fun channelPickerItems(twitch: List<Emote>, thirdParty: List<Emote>): List<Emote> =
    twitch + thirdParty.filter { it.pickerGroup().scope == ChatEmoteScope.CHANNEL }

internal fun providerGroups(emotes: List<Emote>) =
    emotes.filterNot { it.name.isNullOrBlank() }.groupBy(Emote::pickerGroup).toSortedMap()

internal inline fun recentPickerItems(recents: List<RecentEmote>, catalog: () -> List<Emote>): List<Emote> {
    if (recents.isEmpty()) return emptyList()
    val current = catalog()
    if (recents.size == 1) return listOfNotNull(current.find { it.name == recents.first().name })

    // Index just the requested names. Removing a name on its first match preserves provider priority.
    val remaining = recents.mapTo(HashSet()) { it.name }
    val matches = HashMap<String, Emote>()
    for (emote in current) {
        val name = emote.name ?: continue
        if (remaining.remove(name)) {
            matches[name] = emote
            if (remaining.isEmpty()) break
        }
    }
    return recents.mapNotNull { matches[it.name] }
}
