package com.github.andreyasadchy.xtra.ui.chat.v2.catalog

import com.github.andreyasadchy.xtra.model.chat.Emote

internal fun replayCatalog(
    revision: Long,
    badges: Map<String, ChatCatalogBadge>,
    emotes: List<Emote>,
): ChatCatalogSnapshot {
    val sources = emotes.groupBy { it.source }
    // Replay is read-only. Personal sets need sender attribution and cannot be treated as channel aliases.
    fun provider(provider: ChatAssetProvider, global: Int, channel: Int) = ScopedEmoteCatalog(
        global = catalogEmotes(sources[global].orEmpty(), provider, ChatEmoteScope.GLOBAL) { it == null },
        channel = catalogEmotes(sources[channel].orEmpty(), provider, ChatEmoteScope.CHANNEL) { it == null },
    )
    return ChatCatalogSnapshot(
        revision = revision,
        badges = badges,
        sevenTv = provider(ChatAssetProvider.SEVEN_TV, Emote.GLOBAL_STV, Emote.CHANNEL_STV),
        bttv = provider(ChatAssetProvider.BTTV, Emote.GLOBAL_BTTV, Emote.CHANNEL_BTTV),
        ffz = provider(ChatAssetProvider.FFZ, Emote.GLOBAL_FFZ, Emote.CHANNEL_FFZ),
    )
}
