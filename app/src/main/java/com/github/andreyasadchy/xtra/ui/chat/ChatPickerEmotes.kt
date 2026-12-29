package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.model.chat.Emote
import com.github.andreyasadchy.xtra.model.chat.TwitchEmote
import com.github.andreyasadchy.xtra.model.chat.TwitchEmoteGroup
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatAssetProvider
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogEmote
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatEmoteScope

internal fun toPickerEmote(emote: ChatCatalogEmote): Emote {
    val source = when (emote.provider) {
        ChatAssetProvider.SEVEN_TV -> when (emote.scope) {
            ChatEmoteScope.PERSONAL -> Emote.PERSONAL_STV
            ChatEmoteScope.CHANNEL -> Emote.CHANNEL_STV
            ChatEmoteScope.GLOBAL -> Emote.GLOBAL_STV
            // The legacy cache did not record scope, but it did record provider.
            // Keep the emote identified as 7TV so favorites retain the provider
            // key when this cached entry is replaced by the scoped catalog.
            ChatEmoteScope.LEGACY_COMBINED -> Emote.GLOBAL_STV
        }
        ChatAssetProvider.BTTV ->
            if (emote.scope == ChatEmoteScope.GLOBAL) Emote.GLOBAL_BTTV else Emote.CHANNEL_BTTV
        ChatAssetProvider.FFZ ->
            if (emote.scope == ChatEmoteScope.GLOBAL) Emote.GLOBAL_FFZ else Emote.CHANNEL_FFZ
        else -> null
    }
    return Emote(
        name = emote.name,
        url2x = emote.asset.compactUrl,
        url4x = emote.asset.key.value,
        previewUrl = emote.asset.previewKey?.value,
        hasUnknownScope = emote.scope == ChatEmoteScope.LEGACY_COMBINED,
        isAnimated = emote.animated,
        isOverlayEmote = emote.zeroWidth,
        ffzModifierFlags = emote.ffzModifierFlags,
        source = source,
        id = emote.id,
        width = emote.asset.sourceWidth,
        height = emote.asset.sourceHeight,
        twitchGroup = if (emote.provider == ChatAssetProvider.TWITCH) {
            emote.twitchPickerGroup()
        } else null,
    )
}

internal fun TwitchEmote.toPickerEmote(channelId: String? = null): Emote = Emote(
    name = name,
    id = id,
    url1x = url1x,
    url2x = url2x,
    url3x = url3x,
    url4x = url4x,
    format = format,
    twitchGroup = TwitchEmoteGroup.fromRestrictionType(restrictionType, ownedByChannel = isOwnedBy(channelId)),
)

internal fun ChatCatalogEmote.twitchPickerGroup(): TwitchEmoteGroup =
    TwitchEmoteGroup.fromRestrictionType(
        twitchRestrictionType,
        // Older caches only recorded usage scope. Keep their previous Channel
        // selection until a refresh supplies an explicit ownership decision.
        ownedByChannel = twitchOwnedByChannel ?: (scope == ChatEmoteScope.CHANNEL),
    )
