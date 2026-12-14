package com.github.andreyasadchy.xtra.model.ui

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

@Serializable
enum class TwitchDropImageSource {
    ORIGINAL,
    GAME_BOX_ART,
}

@Serializable
data class TwitchDrop(
    val id: String,
    val campaignId: String?,
    val campaignName: String?,
    val gameName: String?,
    val name: String?,
    val rewardName: String?,
    val imageUrl: String?,
    // Claim IDs are session credentials returned by Twitch. Never persist them.
    @Transient
    val dropInstanceId: String? = null,
    // DropCurrentSessionContext can report progress before Inventory exposes the drop.
    // Such rows are presentation-only and must never be claimed or persisted as inventory.
    @Transient
    val sessionOnly: Boolean = false,
    val currentMinutesWatched: Int,
    val requiredMinutesWatched: Int,
    val isClaimed: Boolean,
    val benefits: List<TwitchDropBenefit> = emptyList(),
    val campaignStartTime: String? = null,
    val campaignEndTime: String? = null,
    val imageSource: TwitchDropImageSource = TwitchDropImageSource.ORIGINAL,
    val prerequisitesMet: Boolean = true,
    val requiredSubs: Int = 0,
    val currentSubs: Int = 0,
    val requiredTurboSubs: Int = 0,
    val awardedAt: String? = null,
    val startsAt: String? = null,
    val endsAt: String? = null,
) {
    val progressPercent: Int
        get() = if (requiredMinutesWatched <= 0) {
            0
        } else {
            ((currentMinutesWatched * 100) / requiredMinutesWatched)
                .coerceIn(0, 100)
        }

    // Twitch allows completed Drops to be claimed for seven days after the campaign ends.
    val claimDeadline: Instant?
        get() = campaignEndTime?.let(Instant::parseOrNull)?.plus(7.days)

    val isClaimable: Boolean
        get() = canClaimAt(Clock.System.now())

    fun canClaimAt(now: Instant): Boolean =
            !sessionOnly &&
            !isClaimed &&
            prerequisitesMet &&
            requiredTurboSubs == 0 &&
            currentSubs >= requiredSubs &&
            !dropInstanceId.isNullOrBlank() &&
            (requiredMinutesWatched > 0 || requiredSubs > 0) &&
            currentMinutesWatched >= requiredMinutesWatched &&
            claimDeadline?.let { now > it } != true
}

@Serializable
data class TwitchDropBenefit(
    val name: String?,
    val imageUrl: String?,
    val id: String? = null,
)

@Serializable
data class TwitchDropCampaign(
    val id: String,
    val name: String?,
    val gameName: String?,
    val imageUrl: String?,
    val startTime: String?,
    val endTime: String?,
    val isUpcoming: Boolean,
    val drops: List<TwitchDropCatalogItem>,
    val gameId: String? = null,
    val imageSource: TwitchDropImageSource = TwitchDropImageSource.ORIGINAL,
    val gameSlug: String? = null,
)

@Serializable
data class TwitchDropCatalogItem(
    val id: String,
    val name: String?,
    val requiredMinutesWatched: Int,
    val benefits: List<TwitchDropBenefit>,
)

data class TwitchChannelDropCampaign(
    val id: String,
    val name: String?,
    val gameId: String?,
    val gameName: String?,
    val imageUrl: String?,
    val detailsUrl: String?,
    val startTime: String?,
    val endTime: String?,
    val includesWatchRequirement: Boolean,
    val includesSubscriptionRequirement: Boolean,
    val isSitewide: Boolean,
    val isRewardCampaign: Boolean,
    val localizedTitle: String?,
    val earnInstructions: String?,
    val drops: List<TwitchChannelDrop>,
)

data class TwitchChannelDrop(
    val id: String,
    val name: String?,
    val startTime: String?,
    val endTime: String?,
    val requiredMinutesWatched: Int,
    val requiredSubs: Int,
    val benefits: List<TwitchDropBenefit>,
    val isEventBased: Boolean,
) {
    val isWatchTimeDrop: Boolean
        get() = !isEventBased && requiredMinutesWatched > 0

    val isSubscriptionDrop: Boolean
        get() = requiredSubs > 0
}
