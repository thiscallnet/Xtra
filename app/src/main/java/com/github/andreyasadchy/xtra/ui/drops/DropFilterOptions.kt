package com.github.andreyasadchy.xtra.ui.drops

import com.github.andreyasadchy.xtra.model.ui.TwitchDrop
import com.github.andreyasadchy.xtra.model.ui.TwitchDropCampaign
import kotlin.time.Clock
import kotlin.time.Instant

internal data class DropFilterOption(
    val key: String,
    val campaignId: String,
    val campaignName: String,
    val gameId: String?,
    val gameName: String,
    val dropId: String?,
    val name: String?,
    val imageUrl: String?,
    val requiredMinutesWatched: Int,
    val currentMinutesWatched: Int,
    val progressPercent: Int,
)

internal fun optionKey(campaignId: String, dropId: String): String = "$campaignId:$dropId"

internal class DropFilterOptions(
    private val campaigns: List<TwitchDropCampaign>,
    inventory: List<TwitchDrop>,
    private val fallbackName: String,
) {
    // Match the first inventory row for a drop, including duplicate session rows.
    private val byId = inventory.asReversed().associateBy(TwitchDrop::id)
    private val rows = campaigns.map { campaign ->
        lazy(LazyThreadSafetyMode.NONE) {
            if (campaign.drops.isEmpty()) {
                listOf(
                    DropFilterOption(
                        key = campaign.id,
                        campaignId = campaign.id,
                        campaignName = campaign.name ?: campaign.gameName.orEmpty(),
                        gameId = campaign.gameId,
                        gameName = campaign.gameName.orEmpty(),
                        dropId = null,
                        name = campaign.name ?: campaign.gameName,
                        imageUrl = campaign.imageUrl,
                        requiredMinutesWatched = 0,
                        currentMinutesWatched = 0,
                        progressPercent = 0,
                    ),
                )
            } else {
                campaign.drops.map { drop ->
                    val accountDrop = byId[drop.id]
                    DropFilterOption(
                        key = optionKey(campaign.id, drop.id),
                        campaignId = campaign.id,
                        campaignName = campaign.name ?: campaign.gameName.orEmpty(),
                        gameId = campaign.gameId,
                        gameName = campaign.gameName.orEmpty(),
                        dropId = drop.id,
                        name = drop.name ?: drop.benefits.firstOrNull()?.name ?: fallbackName,
                        imageUrl = drop.benefits.firstOrNull()?.imageUrl ?: campaign.imageUrl,
                        requiredMinutesWatched = drop.requiredMinutesWatched,
                        currentMinutesWatched = accountDrop?.currentMinutesWatched ?: 0,
                        progressPercent = accountDrop?.progressPercent ?: 0,
                    )
                }
            }
        }
    }

    fun matching(query: String, now: Instant = Clock.System.now()): List<DropFilterOption> {
        val normalized = query.lowercase()
        val all = normalized.isBlank()
        return buildList {
            campaigns.forEachIndexed { index, campaign ->
                // Eligibility can change even without a new dashboard emission.
                if (!campaignCanFindLiveStreams(campaign, now)) return@forEachIndexed
                val options = rows[index].value
                if (all || campaign.name?.contains(normalized, ignoreCase = true) == true ||
                    campaign.gameName?.contains(normalized, ignoreCase = true) == true
                ) {
                    addAll(options)
                } else {
                    options.filterTo(this) { it.name?.contains(normalized, ignoreCase = true) == true }
                }
            }
        }
    }
}
