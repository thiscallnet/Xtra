package com.github.andreyasadchy.xtra.model.chat

/** Show the current broadcaster first, then group other Twitch emotes by availability. */
enum class TwitchEmoteGroup {
    CURRENT_CHANNEL,
    UNLOCKED,
    HYPE_TRAIN,
    SUBSCRIBER,
    GLOBAL,
    ;

    companion object {
        fun fromRestrictionType(
            restrictionType: String?,
            ownedByChannel: Boolean = false,
        ): TwitchEmoteGroup {
            if (ownedByChannel) return CURRENT_CHANNEL
            val normalized = restrictionType.orEmpty()
                .replace("_", "")
                .replace("-", "")
                .lowercase()
            return when {
                normalized == "hypetrain" -> HYPE_TRAIN
                normalized == "subscriptions" -> SUBSCRIBER
                normalized in GLOBAL_RESTRICTIONS -> GLOBAL
                // A Twitch emote returned in the viewer's catalog is available to that
                // viewer. Keep new/unknown entitlement types out of Global until Twitch
                // introduces an explicitly global restriction value.
                else -> UNLOCKED
            }
        }

        private val GLOBAL_RESTRICTIONS = setOf(
            "globals",
            "global",
            "smilies",
        )
    }
}
