package com.github.andreyasadchy.xtra.util.chat

import com.github.andreyasadchy.xtra.model.ui.TwitchDrop
import com.github.andreyasadchy.xtra.model.ui.TwitchDropBenefit
import com.github.andreyasadchy.xtra.model.ui.TwitchDropCampaign
import com.github.andreyasadchy.xtra.model.ui.TwitchDropCatalogItem
import com.github.andreyasadchy.xtra.model.ui.TwitchChannelDrop
import com.github.andreyasadchy.xtra.model.ui.TwitchChannelDropCampaign
import com.github.andreyasadchy.xtra.model.ui.TwitchDropImageSource
import org.json.JSONArray
import org.json.JSONObject

data class DropProgressUpdate(
    val dropId: String,
    val currentMinutesWatched: Int,
    val requiredMinutesWatched: Int? = null,
)

sealed interface CurrentDropSessionResult {
    data class Present(val progress: DropProgressUpdate) : CurrentDropSessionResult

    data object None : CurrentDropSessionResult

    data class Unavailable(val reason: Reason) : CurrentDropSessionResult {
        enum class Reason {
            QUERY_FAILED,
            SCHEMA_CHANGED,
        }
    }
}

data class DropClaimUpdate(
    val dropId: String?,
    val claimed: Boolean,
)

internal object GqlDropsParser {

    fun parseInventory(body: String): List<TwitchDrop>? {
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return null

        if (root.optJSONArray("errors")?.length()?.let { it > 0 } == true) {
            return null
        }

        val inventory = root
            .optJSONObject("data")
            ?.optJSONObject("currentUser")
            ?.optJSONObject("inventory")
            ?: return null

        val campaigns = inventory.optJSONArray("dropCampaignsInProgress") ?: return null
        val history = inventory.optJSONObject("gameEventDropsConnection")?.optJSONArray("edges")
            ?: inventory.optJSONArray("gameEventDrops")

        return buildList<TwitchDrop> {
            for (campaignIndex in 0 until campaigns.length()) {
                val campaign =
                    campaigns.optJSONObject(campaignIndex) ?: continue

                val campaignId = campaign.optionalString("id")
                val campaignName = campaign.optionalString("name")

                val game = campaign.optJSONObject("game")
                val gameName = game?.optionalString("displayName", "name")
                val gameImageUrl = game?.optionalString("boxArtURL")

                val drops = campaign.optJSONArray("timeBasedDrops") ?: continue

                for (dropIndex in 0 until drops.length()) {
                    val drop = drops.optJSONObject(dropIndex) ?: continue
                    val id = drop.optionalString("id") ?: continue
                    val self = drop.optJSONObject("self")

                    val required =
                        drop.optionalInt("requiredMinutesWatched") ?: 0
                    val current =
                        self?.optionalInt("currentMinutesWatched") ?: 0

                    val benefits = parseBenefits(drop)
                    val benefit = benefits.firstOrNull { it.imageUrl != null } ?: benefits.firstOrNull()

                    add(
                        TwitchDrop(
                            id = id,
                            campaignId = campaignId,
                            campaignName = campaignName,
                            gameName = gameName,
                            name = drop.optionalString("name"),
                            rewardName = benefit?.name,
                            imageUrl = benefit?.imageUrl ?: gameImageUrl,
                            imageSource = if (benefit?.imageUrl != null) {
                                TwitchDropImageSource.ORIGINAL
                            } else {
                                TwitchDropImageSource.GAME_BOX_ART
                            },
                            dropInstanceId =
                                self?.optionalString("dropInstanceID"),
                            currentMinutesWatched = current.coerceAtLeast(0),
                            requiredMinutesWatched = required.coerceAtLeast(0),
                            isClaimed = self?.optBoolean("isClaimed", false) == true,
                            prerequisitesMet = self?.optBoolean("hasPreconditionsMet", true) ?: true,
                            requiredSubs = drop.optInt("requiredSubs").coerceAtLeast(0),
                            currentSubs = self?.optInt("currentSubs")?.coerceAtLeast(0) ?: 0,
                            requiredTurboSubs = drop.optInt("requiredTurboSubs").coerceAtLeast(0),
                            startsAt = drop.optionalString("startAt"),
                            endsAt = drop.optionalString("endAt"),
                            benefits = benefits,
                            campaignStartTime = campaign.optionalString("startAt", "startTime", "startDate"),
                            campaignEndTime = campaign.optionalString("endAt", "endTime", "endDate"),
                        ),
                    )
                }
            }
            // Twitch also reports awarded benefits after their campaign leaves progress.
            val claimedBenefits = filter { it.isClaimed }.flatMap { it.benefits }.mapNotNull { it.id }.toSet()
            for (edge in history.objects()) {
                val reward = edge.optJSONObject("node") ?: edge
                val id = reward.optionalString("id") ?: continue
                val benefitId = reward.optJSONObject("benefit")?.optionalString("id")
                if (benefitId in claimedBenefits) continue
                val name = reward.optionalString("name") ?: continue
                add(TwitchDrop(
                    id = "awarded:$id",
                    campaignId = null,
                    campaignName = null,
                    gameName = reward.optJSONObject("game")?.optionalString("name"),
                    name = name,
                    rewardName = name,
                    imageUrl = reward.optionalString("imageURL"),
                    currentMinutesWatched = 0,
                    requiredMinutesWatched = 0,
                    isClaimed = true,
                    awardedAt = reward.optionalString("lastAwardedAt"),
                ))
            }
        }.mergeById(::mergeDrops)
    }

    fun parseDashboard(body: String): List<TwitchDropCampaign>? {
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return null
        if (hasErrors(root)) return null
        val data = root.optJSONObject("data") ?: return null
        val currentUser = data.optJSONObject("currentUser")
        val dashboard = data.optJSONObject("viewerDropsDashboard")
            ?: currentUser?.optJSONObject("dropsDashboard")
            ?: currentUser?.optJSONObject("dropDashboard")
        val campaigns = when {
            dashboard?.has("campaigns") == true -> dashboard.optJSONArray("campaigns")
                ?: JSONArray()
            dashboard?.has("dropCampaigns") == true -> dashboard.optJSONArray("dropCampaigns")
                ?: JSONArray()
            currentUser?.has("dropCampaigns") == true -> currentUser.optJSONArray("dropCampaigns")
                ?: JSONArray()
            else -> return null
        }

        return buildList {
            for (index in 0 until campaigns.length()) {
                val campaign = campaigns.optJSONObject(index) ?: continue
                val id = campaign.optionalString("id") ?: continue
                val game = campaign.optJSONObject("game")
                val campaignImage = campaign.optionalString(
                    "imageURL",
                    "imageUrl",
                    "imageAssetURL",
                    "thumbnailURL",
                )
                val gameBoxArt = game?.optionalString("boxArtURL", "boxArtUrl")
                val gameImage = campaignImage ?: gameBoxArt ?: game?.optionalString(
                    "imageURL",
                    "imageUrl",
                    "imageAssetURL",
                )
                val drops = campaign.optJSONArray("timeBasedDrops")
                    ?: campaign.optJSONArray("drops")
                    ?: JSONArray()
                val catalog = parseCatalogDrops(drops)
                add(
                    TwitchDropCampaign(
                        id = id,
                        name = campaign.optionalString("name"),
                        gameName = game?.optionalString("displayName", "name"),
                        imageUrl = gameImage,
                        startTime = campaign.optionalString("startAt", "startTime", "startDate"),
                        endTime = campaign.optionalString("endAt", "endTime", "endDate"),
                        isUpcoming = campaign.optBoolean(
                            "isUpcoming",
                            campaign.optionalString("status")?.equals("UPCOMING", true) == true,
                        ),
                        drops = catalog,
                        gameId = game?.optionalString("id"),
                        imageSource = if (campaignImage == null && gameBoxArt != null) {
                            TwitchDropImageSource.GAME_BOX_ART
                        } else TwitchDropImageSource.ORIGINAL,
                        gameSlug = game?.optionalString("slug", "urlSlug"),
                    ),
                )
            }
        }.mergeById(::mergeCampaigns)
    }

    /** Parses lazy campaign enrichment without assuming the private schema is stable. */
    fun parseCampaignDetails(body: String, fallbackCampaignId: String): TwitchDropCampaign? {
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return null
        if (hasErrors(root)) return null
        val data = root.optJSONObject("data") ?: return null
        val campaign = findObject(data, "dropCampaign") ?: return null
        if (!campaign.has("timeBasedDrops")) return null

        val game = campaign.optJSONObject("game")
        val drops = campaign.optJSONArray("timeBasedDrops") ?: JSONArray()
        val catalog = parseCatalogDrops(drops)
        val campaignImage = campaign.optionalString(
            "imageURL",
            "imageUrl",
            "imageAssetURL",
            "thumbnailURL",
        )
        val gameBoxArt = game?.optionalString("boxArtURL", "boxArtUrl")
        val imageUrl = campaignImage ?: gameBoxArt ?: game?.optionalString(
            "imageURL",
            "imageUrl",
            "imageAssetURL",
        )

        return TwitchDropCampaign(
            id = campaign.optionalString("id") ?: fallbackCampaignId,
            name = campaign.optionalString("name"),
            gameName = game?.optionalString("displayName", "name"),
            imageUrl = imageUrl,
            startTime = campaign.optionalString("startTime", "startDate", "startAt"),
            endTime = campaign.optionalString("endTime", "endDate", "endAt"),
            isUpcoming = campaign.optBoolean(
                "isUpcoming",
                campaign.optionalString("status")?.equals("UPCOMING", true) == true,
            ),
            drops = catalog,
            gameId = game?.optionalString("id"),
            imageSource = if (campaignImage == null && gameBoxArt != null) {
                TwitchDropImageSource.GAME_BOX_ART
            } else TwitchDropImageSource.ORIGINAL,
            gameSlug = game?.optionalString("slug", "urlSlug"),
        )
    }

    private fun mergeDrops(first: TwitchDrop, second: TwitchDrop): TwitchDrop {
        val useFirstImage = first.imageUrl != null &&
            (first.imageSource == TwitchDropImageSource.ORIGINAL || second.imageUrl == null)
        return first.copy(
            campaignId = first.campaignId ?: second.campaignId,
            campaignName = first.campaignName ?: second.campaignName,
            gameName = first.gameName ?: second.gameName,
            name = first.name ?: second.name,
            rewardName = first.rewardName ?: second.rewardName,
            imageUrl = if (useFirstImage) first.imageUrl else second.imageUrl,
            imageSource = if (useFirstImage) first.imageSource else second.imageSource,
            dropInstanceId = when {
                second.isClaimed && !first.isClaimed -> second.dropInstanceId ?: first.dropInstanceId
                second.currentMinutesWatched > first.currentMinutesWatched ->
                    second.dropInstanceId ?: first.dropInstanceId
                else -> first.dropInstanceId ?: second.dropInstanceId
            },
            currentMinutesWatched = maxOf(first.currentMinutesWatched, second.currentMinutesWatched),
            requiredMinutesWatched = maxOf(first.requiredMinutesWatched, second.requiredMinutesWatched),
            isClaimed = first.isClaimed || second.isClaimed,
            benefits = mergeBenefits(first.benefits, second.benefits),
            campaignStartTime = first.campaignStartTime ?: second.campaignStartTime,
            campaignEndTime = first.campaignEndTime ?: second.campaignEndTime,
        )
    }

    private fun mergeCampaigns(
        first: TwitchDropCampaign,
        second: TwitchDropCampaign,
    ): TwitchDropCampaign {
        val useFirstImage = first.imageUrl != null &&
            (first.imageSource == TwitchDropImageSource.ORIGINAL || second.imageUrl == null)
        return first.copy(
            name = first.name ?: second.name,
            gameName = first.gameName ?: second.gameName,
            imageUrl = if (useFirstImage) first.imageUrl else second.imageUrl,
            imageSource = if (useFirstImage) first.imageSource else second.imageSource,
            startTime = first.startTime ?: second.startTime,
            endTime = first.endTime ?: second.endTime,
            isUpcoming = first.isUpcoming && second.isUpcoming,
            drops = (first.drops + second.drops).mergeById(::mergeCatalogDrops),
            gameId = first.gameId ?: second.gameId,
            gameSlug = first.gameSlug ?: second.gameSlug,
        )
    }

    private fun mergeCatalogDrops(
        first: TwitchDropCatalogItem,
        second: TwitchDropCatalogItem,
    ): TwitchDropCatalogItem = first.copy(
        name = first.name ?: second.name,
        requiredMinutesWatched = maxOf(first.requiredMinutesWatched, second.requiredMinutesWatched),
        benefits = mergeBenefits(first.benefits, second.benefits),
    )

    private fun mergeBenefits(
        first: List<TwitchDropBenefit>,
        second: List<TwitchDropBenefit>,
    ): List<TwitchDropBenefit> = (first + second).distinctBy { it.name to it.imageUrl }

    private fun <T> List<T>.mergeById(merge: (T, T) -> T): List<T> = buildList {
        val indexes = mutableMapOf<String, Int>()
        for (item in this@mergeById) {
            val id = when (item) {
                is TwitchDrop -> item.id
                is TwitchDropCampaign -> item.id
                is TwitchDropCatalogItem -> item.id
                else -> null
            } ?: continue
            val existingIndex = indexes[id]
            if (existingIndex == null) {
                indexes[id] = size
                add(item)
            } else {
                set(existingIndex, merge(this[existingIndex], item))
            }
        }
    }

    /** Returns null for a private-API/schema failure, and an empty set for valid no-results. */
    fun parseAvailableDropIds(body: String): Set<String>? {
        parseAvailableDrops(body)?.let { campaigns ->
            return campaigns.flatMap { campaign ->
                listOf(campaign.id) + campaign.drops.map(TwitchChannelDrop::id)
            }.toSet()
        }

        val root = runCatching { JSONObject(body) }.getOrNull() ?: return null
        if (hasErrors(root)) return null
        val channel = root.optJSONObject("data")?.optJSONObject("channel")
        if (channel?.has("viewerDropCampaigns") == true) {
            val channelCampaigns = channel.optJSONArray("viewerDropCampaigns") ?: return emptySet()
            return channelCampaigns.objects()
                .flatMap { campaign ->
                    listOfNotNull(campaign.optionalString("id")) +
                        campaign.optJSONArray("timeBasedDrops").objects()
                            .mapNotNull { it.optionalString("id") }
                }
                .toSet()
        }
        return parseDropIds(body, "availableDrops")
    }

    fun parseAvailableDrops(body: String): List<TwitchChannelDropCampaign>? {
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return null
        if (hasErrors(root)) return null
        val channel = root.optJSONObject("data")?.optJSONObject("channel") ?: return null
        if (!channel.has("viewerDropCampaigns")) return null

        val campaigns = channel.optJSONArray("viewerDropCampaigns") ?: return emptyList()
        return campaigns.objects().mapNotNull { campaign ->
            val id = campaign.optionalString("id") ?: return@mapNotNull null
            val game = campaign.optJSONObject("game")
            val summary = campaign.optJSONObject("summary")
            val localizedContent = campaign.optJSONObject("localizedContent")
            val drops = buildList {
                listOf(
                    "timeBasedDrops" to false,
                    "eventBasedDrops" to true,
                ).forEach { (key, isEventBased) ->
                    campaign.optJSONArray(key).objects().forEach { drop ->
                        val dropId = drop.optionalString("id") ?: return@forEach
                        add(
                            TwitchChannelDrop(
                                id = dropId,
                                name = drop.optionalString("name"),
                                startTime = drop.optionalString("startAt", "startTime", "startDate"),
                                endTime = drop.optionalString("endAt", "endTime", "endDate"),
                                requiredMinutesWatched =
                                    (drop.optionalInt("requiredMinutesWatched") ?: 0).coerceAtLeast(0),
                                requiredSubs =
                                    (drop.optionalInt("requiredSubs") ?: 0).coerceAtLeast(0),
                                benefits = parseBenefits(drop),
                                isEventBased = isEventBased,
                            ),
                        )
                    }
                }
            }.distinctBy(TwitchChannelDrop::id)

            TwitchChannelDropCampaign(
                id = id,
                name = campaign.optionalString("name"),
                gameId = game?.optionalString("id"),
                gameName = game?.optionalString("displayName", "name"),
                imageUrl = campaign.optionalString(
                    "imageURL",
                    "imageUrl",
                    "imageAssetURL",
                ) ?: game?.optionalString("boxArtURL", "boxArtUrl"),
                detailsUrl = campaign.optionalString("detailsURL", "detailsUrl"),
                startTime = campaign.optionalString("startAt", "startTime", "startDate"),
                endTime = campaign.optionalString("endAt", "endTime", "endDate"),
                includesWatchRequirement = summary?.optBoolean("includesMWRequirement", false) == true,
                includesSubscriptionRequirement = summary?.optBoolean("includesSubRequirement", false) == true,
                isSitewide = summary?.optBoolean("isSitewide", false) == true,
                isRewardCampaign = summary?.optBoolean("isRewardCampaign", false) == true,
                localizedTitle = localizedContent?.optionalString("title"),
                earnInstructions = localizedContent?.optionalString("earnInstructions"),
                drops = drops,
            )
        }
    }

    fun parseCurrentDropIds(body: String): Set<String>? = parseDropIds(body, "currentDrop")

    fun parseCurrentDropSession(body: String): CurrentDropSessionResult {
        val root = runCatching { JSONObject(body) }.getOrNull()
            ?: return CurrentDropSessionResult.Unavailable(
                CurrentDropSessionResult.Unavailable.Reason.SCHEMA_CHANGED,
            )
        if (hasErrors(root)) {
            return CurrentDropSessionResult.Unavailable(
                CurrentDropSessionResult.Unavailable.Reason.QUERY_FAILED,
            )
        }
        val data = root.optJSONObject("data")
            ?: return CurrentDropSessionResult.Unavailable(
                CurrentDropSessionResult.Unavailable.Reason.SCHEMA_CHANGED,
            )
        val user = data.optJSONObject("currentUser")
            ?: return CurrentDropSessionResult.Unavailable(
                CurrentDropSessionResult.Unavailable.Reason.SCHEMA_CHANGED,
            )
        if (!user.has("dropCurrentSession")) {
            return CurrentDropSessionResult.Unavailable(
                CurrentDropSessionResult.Unavailable.Reason.SCHEMA_CHANGED,
            )
        }
        val sessionValue = user.opt("dropCurrentSession")
        if (sessionValue == null || sessionValue == JSONObject.NULL) {
            return CurrentDropSessionResult.None
        }
        val session = sessionValue as? JSONObject
            ?: return CurrentDropSessionResult.Unavailable(
                CurrentDropSessionResult.Unavailable.Reason.SCHEMA_CHANGED,
            )
        val progress = parseDropProgress(
            dropId = session.optionalString("dropID", "dropId", "id"),
            current = session.optionalInt("currentMinutesWatched", "current_progress_min"),
            required = session.optionalInt("requiredMinutesWatched", "required_progress_min"),
        ) ?: return CurrentDropSessionResult.Unavailable(
            CurrentDropSessionResult.Unavailable.Reason.SCHEMA_CHANGED,
        )
        return CurrentDropSessionResult.Present(progress)
    }

    fun parseCurrentDropProgress(body: String): DropProgressUpdate? =
        (parseCurrentDropSession(body) as? CurrentDropSessionResult.Present)?.progress

    fun parseDropProgressMessage(message: JSONObject): DropProgressUpdate? {
        if (!message.optString("type").equals("drop-progress", ignoreCase = true)) {
            return null
        }
        val data = message.optJSONObject("data") ?: return null
        return parseDropProgress(
            dropId = message.optionalString("drop_id", "dropID", "dropId")
                ?: data.optionalString("drop_id", "dropID", "dropId"),
            current = data.optionalInt("current_progress_min", "currentMinutesWatched"),
            required = data.optionalInt("required_progress_min", "requiredMinutesWatched"),
        )
    }

    fun parseDropClaimMessage(message: JSONObject): DropClaimUpdate? {
        if (!message.optString("type").equals("drop-claim", ignoreCase = true)) return null
        val data = message.optJSONObject("data") ?: return null
        val dropId = message.optionalString("drop_id", "dropID", "dropId")
            ?: data.optionalString("drop_id", "dropID", "dropId")
        val claimed = when {
            data.has("claimed") -> data.optBoolean("claimed")
            data.has("success") -> data.optBoolean("success")
            else -> true
        }
        return DropClaimUpdate(dropId = dropId, claimed = claimed)
    }

    private fun parseDropProgress(
        dropId: String?,
        current: Int?,
        required: Int?,
    ): DropProgressUpdate? {
        val id = dropId?.takeIf { it.isNotBlank() } ?: return null
        val currentMinutes = current?.takeIf { it >= 0 } ?: return null
        return DropProgressUpdate(
            dropId = id,
            currentMinutesWatched = currentMinutes,
            requiredMinutesWatched = required?.takeIf { it > 0 },
        )
    }

    private fun parseDropIds(body: String, preferredKey: String): Set<String>? {
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return null
        if (hasErrors(root)) return null
        val data = root.optJSONObject("data") ?: return null
        val node = findObject(data, preferredKey)
            ?: findObject(data, "dropCurrentSession")
            ?: findObject(data, "drops")
            ?: return null
        val arrays = listOf("drops", "availableDrops", "dropCampaigns", "campaigns")
            .mapNotNull { node.optJSONArray(it) }
        val hasIdentity = node.has("id") ||
            node.has("dropID") ||
            node.has("dropId")
        if (arrays.isEmpty() && !hasIdentity) return null
        return buildSet {
            val items = arrays.flatMap { array ->
                (0 until array.length()).mapNotNull { index -> array.optJSONObject(index) }
            } + listOfNotNull(node.takeIf { arrays.isEmpty() && hasIdentity })
            for (item in items) {
                item.optionalString("id", "dropID", "dropId")?.let(::add)
                item.optJSONArray("timeBasedDrops").objects().forEach { drop ->
                    drop.optionalString("id")?.let(::add)
                }
            }
        }
    }

    private fun hasErrors(root: JSONObject): Boolean =
        root.optJSONArray("errors")?.length()?.let { it > 0 } == true

    private fun parseBenefits(drop: JSONObject): List<TwitchDropBenefit> =
        drop.optJSONArray("benefitEdges")
            .objects()
            .mapNotNull { it.optJSONObject("benefit") }
            .map {
                TwitchDropBenefit(
                    id = it.optionalString("id"),
                    name = it.optionalString("name"),
                    imageUrl = it.optionalString("imageAssetURL", "imageURL"),
                )
            }

    private fun parseCatalogDrops(drops: JSONArray): List<TwitchDropCatalogItem> =
        drops.objects().mapNotNull { drop ->
            val id = drop.optionalString("id") ?: return@mapNotNull null
            TwitchDropCatalogItem(
                id = id,
                name = drop.optionalString("name"),
                requiredMinutesWatched =
                    (drop.optionalInt("requiredMinutesWatched") ?: 0).coerceAtLeast(0),
                benefits = parseBenefits(drop),
            )
        }

    private fun findObject(root: JSONObject, key: String): JSONObject? {
        if (root.has(key)) return root.optJSONObject(key)
        val keys = root.keys()
        while (keys.hasNext()) {
            val value = root.opt(keys.next())
            when (value) {
                is JSONObject -> findObject(value, key)?.let { return it }
                is JSONArray -> {
                    for (index in 0 until value.length()) {
                        value.optJSONObject(index)?.let { findObject(it, key)?.let { found -> return found } }
                    }
                }
            }
        }
        return null
    }

    fun claimSucceeded(body: String): Boolean {
        val root = runCatching { JSONObject(body) }.getOrNull()
            ?: return false

        if (root.optJSONArray("errors")?.length()?.let { it > 0 } == true) {
            return false
        }

        val data = root.optJSONObject("data") ?: return false

        if (data.optJSONArray("errors")?.length()?.let { it > 0 } == true) {
            return false
        }

        val result = data.optJSONObject("claimDropRewards") ?: return false
        if (!result.isNull("error")) return false
        val status = result.optionalString("status")?.uppercase() ?: return false

        return status == "ELIGIBLE_FOR_ALL" || status == "LIMITED" ||
            status == "DROP_INSTANCE_ALREADY_CLAIMED"
    }

    private fun JSONObject.optionalString(
        vararg keys: String,
    ): String? = keys.firstNotNullOfOrNull { key ->
        if (!has(key) || isNull(key)) {
            null
        } else {
            optString(key).takeIf { it.isNotBlank() }
        }
    }

    private fun JSONObject.optionalInt(
        vararg keys: String,
    ): Int? = keys.firstNotNullOfOrNull { key ->
        if (!has(key) || isNull(key)) {
            null
        } else {
            opt(key)?.toString()?.toDoubleOrNull()?.toInt()
        }
    }

    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else buildList {
            for (index in 0 until length()) optJSONObject(index)?.let(::add)
        }
}
