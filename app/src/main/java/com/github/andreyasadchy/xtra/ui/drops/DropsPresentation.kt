package com.github.andreyasadchy.xtra.ui.drops

import com.github.andreyasadchy.xtra.model.ui.matchesDropCampaign
import com.github.andreyasadchy.xtra.model.ui.TwitchDrop
import com.github.andreyasadchy.xtra.model.ui.TwitchDropCampaign
import kotlin.time.Clock
import kotlin.time.Instant

/** A stream search is useful only while the campaign is active and has a game name. */
internal fun campaignCanFindLiveStreams(
    campaign: TwitchDropCampaign,
    now: Instant = Clock.System.now(),
): Boolean =
    !campaign.isUpcoming &&
        !campaign.gameName.isNullOrBlank() &&
        (campaign.endTime?.let { end -> Instant.parseOrNull(end)?.let { now < it } } ?: true)

internal fun dropCanFindLiveStreams(
    drop: TwitchDrop,
    now: Instant = Clock.System.now(),
): Boolean {
    if (drop.campaignId.isNullOrBlank() || drop.gameName.isNullOrBlank()) return false
    val endTime = drop.campaignEndTime?.let(Instant::parseOrNull) ?: return true
    return now < endTime
}

internal fun restoreDropsTab(savedTab: Int?): Int =
    savedTab?.coerceIn(0, 2) ?: 0

internal fun channelOffersCampaign(
    availableIds: Set<String>,
    campaignId: String,
    dropIds: Set<String>,
): Boolean = matchesDropCampaign(availableIds, campaignId, dropIds)

internal enum class RewardStatus {
    READY, WATCHING, NOT_STARTED, LOCKED, SUBSCRIPTION, WAITING, ENDED, CLAIMED,
}

internal fun TwitchDrop.rewardStatus(now: Instant = Clock.System.now()): RewardStatus = when {
    isClaimed -> RewardStatus.CLAIMED
    canClaimAt(now) -> RewardStatus.READY
    requiredMinutesWatched > 0 && currentMinutesWatched >= requiredMinutesWatched &&
        prerequisitesMet && currentSubs >= requiredSubs && requiredTurboSubs == 0 &&
        claimDeadline?.let { now <= it } == true -> RewardStatus.WAITING
    listOfNotNull(endsAt, campaignEndTime).any { Instant.parseOrNull(it)?.let { end -> now >= end } == true } ->
        RewardStatus.ENDED
    !prerequisitesMet || startsAt?.let(Instant::parseOrNull)?.let { now < it } == true -> RewardStatus.LOCKED
    requiredTurboSubs > 0 || currentSubs < requiredSubs -> RewardStatus.SUBSCRIPTION
    currentMinutesWatched >= requiredMinutesWatched -> RewardStatus.WAITING
    currentMinutesWatched > 0 -> RewardStatus.WATCHING
    else -> RewardStatus.NOT_STARTED
}
