package com.github.andreyasadchy.xtra.model.chat

enum class EmoteProvider {
    TWITCH,
    SEVENTV,
    BTTV,
    FFZ,
    TWEMOJI,
}

data class FavoriteEmoteKey(
    val provider: EmoteProvider,
    val emoteId: String,
)
