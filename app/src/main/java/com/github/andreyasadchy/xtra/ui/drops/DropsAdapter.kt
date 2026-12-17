package com.github.andreyasadchy.xtra.ui.drops

import android.content.Context
import android.content.res.Configuration
import android.text.format.DateUtils
import android.util.Log
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.appcompat.widget.PopupMenu
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.AsyncListDiffer
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import coil3.dispose
import coil3.load
import coil3.request.crossfade
import coil3.request.error
import coil3.request.fallback
import coil3.request.placeholder
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.BuildConfig
import com.github.andreyasadchy.xtra.databinding.ItemDropBinding
import com.github.andreyasadchy.xtra.databinding.ItemDropRewardBinding
import com.github.andreyasadchy.xtra.model.ui.TwitchDrop
import com.github.andreyasadchy.xtra.model.ui.TwitchDropBenefit
import com.github.andreyasadchy.xtra.model.ui.TwitchDropCampaign
import com.github.andreyasadchy.xtra.model.ui.TwitchDropImageSource
import com.github.andreyasadchy.xtra.util.isTelevision
import kotlin.time.Instant

sealed interface DropsRow {
    data class Section(val title: String, val count: Int = 0) : DropsRow
    data class Drop(val value: TwitchDrop) : DropsRow
    data class Campaign(val value: TwitchDropCampaign) : DropsRow
}

class DropsAdapter(
    private val expandedCampaignIds: MutableSet<String>,
    private val onClaim: (TwitchDrop) -> Unit,
    private val onCampaignClick: (String) -> Unit,
    private val onFindStreams: (TwitchDropCampaign) -> Unit,
    private val onFindStreamsForDrop: (TwitchDrop) -> Unit,
    private val onTrack: (TwitchDrop) -> Unit,
    private val onImageClick: (String, String?, TwitchDropImageSource) -> Unit,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    private val differ = AsyncListDiffer(this, object : DiffUtil.ItemCallback<DropsRow>() {
        override fun areItemsTheSame(oldItem: DropsRow, newItem: DropsRow): Boolean = when {
            oldItem is DropsRow.Section && newItem is DropsRow.Section -> oldItem.title == newItem.title
            oldItem is DropsRow.Drop && newItem is DropsRow.Drop -> oldItem.value.id == newItem.value.id
            oldItem is DropsRow.Campaign && newItem is DropsRow.Campaign -> oldItem.value.id == newItem.value.id
            else -> false
        }

        override fun areContentsTheSame(oldItem: DropsRow, newItem: DropsRow) = oldItem == newItem

        override fun getChangePayload(oldItem: DropsRow, newItem: DropsRow): Any? = when {
            oldItem is DropsRow.Drop && newItem is DropsRow.Drop && oldItem.value.copy(
                currentMinutesWatched = newItem.value.currentMinutesWatched,
                requiredMinutesWatched = newItem.value.requiredMinutesWatched,
                isClaimed = newItem.value.isClaimed,
                dropInstanceId = newItem.value.dropInstanceId,
                sessionOnly = newItem.value.sessionOnly,
            ) == newItem.value -> STATE
            oldItem is DropsRow.Campaign && newItem is DropsRow.Campaign &&
                oldItem.value.copy(drops = newItem.value.drops) == newItem.value -> STATE
            else -> null
        }
    })
    private val rows: List<DropsRow> get() = differ.currentList
    private var submittedRows: List<DropsRow> = emptyList()
    private var pendingCommit: (() -> Unit)? = null
    private var claimingDropId: String? = null
    private var autoClaiming = false
    private var trackedDropId: String? = null
    private var campaignDetailsLoading: Set<String> = emptySet()

    fun setClaimingDropId(id: String?, automatic: Boolean) {
        if (claimingDropId == id && autoClaiming == automatic) return
        val changedIds = setOfNotNull(claimingDropId, id)
        val availabilityChanged = (claimingDropId == null) != (id == null) || autoClaiming != automatic
        autoClaiming = automatic
        claimingDropId = id
        rows.forEachIndexed { index, row ->
            if (row is DropsRow.Drop && (row.value.id in changedIds || availabilityChanged && row.value.isClaimable)) {
                notifyItemChanged(index, STATE)
            }
        }
    }

    fun setTrackedDropId(id: String?) {
        if (trackedDropId == id) return
        val changedIds = setOfNotNull(trackedDropId, id)
        trackedDropId = id
        rows.forEachIndexed { index, row ->
            if (row is DropsRow.Drop && row.value.id in changedIds) notifyItemChanged(index, STATE)
        }
    }

    private fun toggleCampaign(campaignId: String) {
        if (currentCampaign(campaignId) == null) return
        if (!expandedCampaignIds.add(campaignId)) {
            expandedCampaignIds.remove(campaignId)
        }
        rows.indexOfFirst { it is DropsRow.Campaign && it.value.id == campaignId }
            .takeIf { it >= 0 }
            ?.let { notifyItemChanged(it, STATE) }
        if (campaignId in expandedCampaignIds) onCampaignClick(campaignId)
    }

    fun expandCampaign(campaignId: String) {
        if (!expandedCampaignIds.add(campaignId)) return
        rows.indexOfFirst { it is DropsRow.Campaign && it.value.id == campaignId }
            .takeIf { it >= 0 }
            ?.let { notifyItemChanged(it, STATE) }
        onCampaignClick(campaignId)
    }

    fun setCampaignDetailsLoading(ids: Set<String>) {
        if (campaignDetailsLoading == ids) return
        val changedIds = campaignDetailsLoading xor ids
        campaignDetailsLoading = ids.toSet()
        rows.forEachIndexed { index, row ->
            if (row is DropsRow.Campaign && row.value.id in changedIds) notifyItemChanged(index, STATE)
        }
    }

    fun submitList(value: List<DropsRow>, onCommitted: (() -> Unit)? = null) {
        // Avoid restarting an in-flight diff for refresh flags or identical inventory emissions.
        if (submittedRows == value) {
            if (differ.currentList == value) onCommitted?.invoke() else pendingCommit = onCommitted
            return
        }
        pendingCommit = onCommitted
        submittedRows = value.toList()
        differ.submitList(submittedRows) {
            val callback = pendingCommit
            pendingCommit = null
            callback?.invoke()
        }
    }

    private fun claimDrop(drop: TwitchDrop) {
        if (claimingDropId != null || autoClaiming) return
        // A row can still show the previous model while its diff is in flight.
        // Never claim a removed row or use credentials from a stale submission.
        currentDrop(drop.id)?.takeIf { it.isClaimable }?.let(onClaim)
    }

    private fun currentDrop(id: String): TwitchDrop? =
        submittedRows.asSequence().filterIsInstance<DropsRow.Drop>().firstOrNull { it.value.id == id }?.value

    private fun currentCampaign(id: String): TwitchDropCampaign? =
        submittedRows.asSequence().filterIsInstance<DropsRow.Campaign>().firstOrNull { it.value.id == id }?.value

    fun refreshSectionSpacing() {
        rows.forEachIndexed { index, row ->
            if (row is DropsRow.Section) notifyItemChanged(index, STATE)
        }
    }

    override fun getItemViewType(position: Int): Int =
        if (rows[position] is DropsRow.Section) SECTION else CARD

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
        if (viewType == SECTION) {
            object : RecyclerView.ViewHolder(TextView(parent.context).apply {
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleSmall)
                setTextColor(
                    com.google.android.material.color.MaterialColors.getColor(
                        this,
                        androidx.appcompat.R.attr.colorPrimary,
                    ),
                )
            }) {}
        } else {
            DropViewHolder(ItemDropBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        bind(holder, position, stateOnly = false)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
        bind(holder, position, stateOnly = payloads.isNotEmpty() && payloads.all { it == STATE })
    }

    private fun bind(holder: RecyclerView.ViewHolder, position: Int, stateOnly: Boolean) {
        when (val row = rows[position]) {
            is DropsRow.Section -> (holder.itemView as TextView).apply {
                val density = resources.displayMetrics.density
                val compact = resources.configuration.let {
                    !context.isTelevision() &&
                        it.orientation == Configuration.ORIENTATION_LANDSCAPE && it.screenHeightDp < 480
                }
                // Align with the cards' 12dp margin plus a 4dp optical inset.
                setPadding(
                    (16 * density).toInt(),
                    ((if (compact) 6 else 12) * density).toInt(),
                    (16 * density).toInt(),
                    ((if (compact) 4 else 6) * density).toInt(),
                )
                text = context.getString(R.string.drops_section_count, row.title, row.count)
            }
            is DropsRow.Drop -> (holder as DropViewHolder).bind(
                row.value,
                if (autoClaiming && row.value.isClaimable) row.value.id else claimingDropId,
                ::claimDrop,
                { currentDrop(it.id)?.let(onFindStreamsForDrop) },
                { currentDrop(it.id)?.let(onTrack) },
                trackedDropId,
                onImageClick,
                bindImages = !stateOnly,
            )
            is DropsRow.Campaign -> (holder as DropViewHolder).bind(
                row.value,
                row.value.id in expandedCampaignIds,
                row.value.id in campaignDetailsLoading,
                ::toggleCampaign,
                { currentCampaign(it.id)?.let(onFindStreams) },
                onImageClick,
                bindImage = !stateOnly,
            )
        }
    }

    override fun getItemCount(): Int = rows.size

    private class DropViewHolder(private val binding: ItemDropBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(
            drop: TwitchDrop,
            claimingDropId: String?,
            onClaim: (TwitchDrop) -> Unit,
            onFindStreams: (TwitchDrop) -> Unit,
            onTrack: (TwitchDrop) -> Unit,
            trackedDropId: String?,
            onImageClick: (String, String?, TwitchDropImageSource) -> Unit,
            bindImages: Boolean,
        ) {
            binding.title.text = drop.benefits.mapNotNull { it.name }
                .distinct()
                .ifEmpty { listOfNotNull(drop.rewardName ?: drop.name ?: drop.campaignName) }
                .joinToString(", ")
            val context = binding.root.context
            val identity = listOfNotNull(
                drop.gameName,
                drop.campaignName,
            ).distinct().joinToString(" \u00b7 ")
            val status = drop.rewardStatus()
            val timing = when {
                drop.isClaimed -> drop.awardedAt.formatCampaignTime(context)
                drop.isClaimable -> drop.claimDeadline?.toString().formatCampaignTime(context)
                    ?.let { context.getString(R.string.drops_claim_by, it) }
                else -> (drop.endsAt ?: drop.campaignEndTime).formatCampaignTime(context)
                    ?.let { context.getString(R.string.stream_drops_ends, it) }
            }
            binding.subtitle.text = listOfNotNull(
                identity.takeIf { it.isNotBlank() }, timing,
            ).joinToString("\n")
            if (bindImages) {
                bindRewards(
                    drop.benefits,
                    visible = drop.benefits.size > 1,
                    onImageClick = onImageClick,
                )
            }
            binding.detailsLoading.isVisible = false
            val watching = status == RewardStatus.WATCHING || status == RewardStatus.NOT_STARTED
            binding.stats.isVisible = watching
            binding.progress.isVisible = watching
            binding.progressLabel.isVisible = false
            if (watching) {
                binding.progress.progress = drop.progressPercent
                binding.watched.text = context.getString(
                    R.string.drops_progress_short, drop.progressPercent,
                    drop.currentMinutesWatched, drop.requiredMinutesWatched,
                )
                binding.remaining.text = context.getString(
                    R.string.drops_minutes_left, drop.requiredMinutesWatched - drop.currentMinutesWatched,
                )
                binding.progress.contentDescription = context.getString(
                    R.string.drops_progress_accessibility, drop.currentMinutesWatched,
                    drop.requiredMinutesWatched, drop.progressPercent,
                )
            }
            binding.findStreams.isVisible = false
            binding.claimButton.isVisible = drop.isClaimable
            binding.claimButton.isEnabled = claimingDropId == null
            binding.claimButton.text = if (claimingDropId == drop.id) {
                binding.root.context.getString(com.github.andreyasadchy.xtra.R.string.drops_claiming)
            } else {
                binding.root.context.getString(com.github.andreyasadchy.xtra.R.string.drops_tap_to_claim)
            }
            binding.claimButton.setOnClickListener { onClaim(drop) }
            binding.card.setOnClickListener(null)
            binding.card.isClickable = false
            binding.card.isFocusable = false
            binding.expandIcon.isVisible = drop.isClaimed
            if (drop.isClaimed) {
                binding.expandIcon.setImageResource(R.drawable.ic_done)
                binding.expandIcon.rotation = 0f
                binding.expandIcon.setContentDescription(context.getString(R.string.drops_claimed))
            }
            val canFindStreams = watching && dropCanFindLiveStreams(drop)
            val isTracked = trackedDropId == drop.id
            binding.trackedLabel.isVisible = isTracked && !drop.isClaimed
            binding.actions.isVisible = canFindStreams || isTracked
            binding.actions.contentDescription = binding.root.context.getString(
                R.string.drops_more_actions_for,
                binding.title.text,
            )
            binding.actions.setOnClickListener { anchor ->
                val isCurrentlyTracked = trackedDropId == drop.id
                PopupMenu(binding.root.context, anchor).apply {
                    if (canFindStreams) {
                        menu.add(R.string.drops_find_streams).setOnMenuItemClickListener {
                            onFindStreams(drop)
                            true
                        }
                    }
                    if (canFindStreams || isCurrentlyTracked) {
                        menu.add(if (isCurrentlyTracked) R.string.drops_untrack else R.string.drops_track)
                            .setOnMenuItemClickListener {
                                onTrack(drop)
                                true
                            }
                    }
                    show()
                }
            }
            binding.image.contentDescription = binding.root.context.getString(
                R.string.drops_view_image,
                drop.rewardName ?: drop.name ?: binding.root.context.getString(R.string.drops),
            )
            binding.image.setOnClickListener {
                drop.imageUrl?.takeIf { it.isNotBlank() }?.let {
                    onImageClick(it, drop.rewardName ?: drop.name, drop.imageSource)
                }
            }
            if (bindImages) binding.image.loadDropImage(
                drop.imageUrl.takeIf { drop.imageSource == TwitchDropImageSource.ORIGINAL },
                drop.imageSource,
            )
            binding.image.isClickable = drop.imageUrl != null && drop.imageSource == TwitchDropImageSource.ORIGINAL
            binding.image.isFocusable = binding.image.isClickable
        }

        fun bind(
            campaign: TwitchDropCampaign,
            expanded: Boolean,
            detailsLoading: Boolean,
            onClick: (String) -> Unit,
            onFindStreams: (TwitchDropCampaign) -> Unit,
            onImageClick: (String, String?, TwitchDropImageSource) -> Unit,
            bindImage: Boolean,
        ) {
            binding.title.text = campaign.name ?: campaign.gameName ?: binding.root.context.getString(R.string.drops)
            binding.subtitle.text = listOfNotNull(
                campaign.gameName,
                campaign.startTime.formatCampaignTime(binding.root.context)
                    ?.let { binding.root.context.getString(R.string.source_vod_start, it) },
                campaign.endTime.formatCampaignTime(binding.root.context)
                    ?.let { binding.root.context.getString(R.string.source_vod_end, it) },
            ).joinToString(" \u00b7 ")
            // Detail requests enrich the dashboard. Keep known rewards visible while they run.
            val rewardsVisible = expanded && (!detailsLoading || campaign.drops.isNotEmpty())
            val rewards = if (rewardsVisible) {
                campaign.drops.flatMap { drop ->
                    val duration = drop.requiredMinutesWatched.takeIf { it > 0 }
                        ?.let { binding.root.context.getString(R.string.drops_watch_minutes, it) }
                    drop.benefits.ifEmpty {
                        listOf(TwitchDropBenefit(drop.name, null))
                    }.map { benefit ->
                        benefit.copy(name = listOfNotNull(benefit.name ?: drop.name, duration)
                            .joinToString("\n").ifBlank { binding.root.context.getString(R.string.drops) })
                    }
                }
            } else emptyList()
            bindRewards(
                rewards,
                visible = rewardsVisible,
                onImageClick = onImageClick,
            )
            binding.detailsLoading.isVisible = expanded && detailsLoading && rewards.isEmpty()
            binding.stats.isVisible = false
            binding.progress.isVisible = false
            binding.progressLabel.isVisible = rewardsVisible && rewards.isEmpty()
            binding.progressLabel.setText(R.string.drops_details_unavailable)
            binding.claimButton.isVisible = false
            binding.trackedLabel.isVisible = false
            binding.actions.isVisible = false
            binding.claimButton.isEnabled = true
            binding.claimButton.setOnClickListener(null)
            binding.actions.setOnClickListener(null)
            binding.card.setOnClickListener { onClick(campaign.id) }
            binding.card.isClickable = true
            binding.card.isFocusable = true
            binding.expandIcon.setImageResource(R.drawable.ic_expand_less)
            binding.expandIcon.isVisible = true
            binding.expandIcon.rotation = if (expanded) 0f else 180f
            binding.expandIcon.contentDescription = binding.root.context.getString(
                if (expanded) R.string.chat_identity_campaign_collapse
                else R.string.chat_identity_campaign_expand,
            )
            binding.findStreams.isVisible = expanded && campaignCanFindLiveStreams(campaign)
            binding.findStreams.setOnClickListener { onFindStreams(campaign) }
            binding.image.contentDescription = binding.root.context.getString(
                R.string.drops_view_image,
                campaign.gameName ?: campaign.name ?: binding.root.context.getString(R.string.drops),
            )
            binding.image.isFocusable = !campaign.imageUrl.isNullOrBlank()
            binding.image.setOnClickListener {
                campaign.imageUrl?.takeIf { it.isNotBlank() }?.let {
                    onImageClick(it, campaign.gameName ?: campaign.name, campaign.imageSource)
                }
            }
            binding.image.isClickable = !campaign.imageUrl.isNullOrBlank()
            if (bindImage) binding.image.loadDropImage(campaign.imageUrl, campaign.imageSource)
        }

        private var boundRewards: List<TwitchDropBenefit>? = null

        private fun bindRewards(
            rewards: List<TwitchDropBenefit>,
            visible: Boolean,
            onImageClick: (String, String?, TwitchDropImageSource) -> Unit,
        ) {
            val displayed = if (visible) rewards else emptyList()
            if (boundRewards == displayed) return
            boundRewards = displayed
            binding.rewardScroll.scrollTo(0, 0)
            binding.rewardStrip.removeAllViews()
            binding.rewardScroll.isVisible = visible && rewards.isNotEmpty()
            if (!binding.rewardScroll.isVisible) {
                if (BuildConfig.DEBUG) Log.d("XtraDropRewards", "event=skip visible=$visible count=0")
                return
            }
            val distinctRewards = rewards.distinctBy { it.name to it.imageUrl }
            if (BuildConfig.DEBUG) Log.d("XtraDropRewards", "event=build visible=$visible count=${distinctRewards.size}")
            distinctRewards.forEach { reward ->
                val rewardBinding = ItemDropRewardBinding.inflate(
                    LayoutInflater.from(binding.root.context),
                    binding.rewardStrip,
                    false,
                )
                rewardBinding.title.text = reward.name
                rewardBinding.root.contentDescription = binding.root.context.getString(
                    R.string.drops_view_image,
                    reward.name ?: binding.root.context.getString(R.string.drops),
                )
                rewardBinding.root.isClickable = !reward.imageUrl.isNullOrBlank()
                rewardBinding.root.isFocusable = rewardBinding.root.isClickable
                rewardBinding.root.setOnClickListener {
                    reward.imageUrl?.takeIf { it.isNotBlank() }?.let {
                        onImageClick(it, reward.name, TwitchDropImageSource.ORIGINAL)
                    }
                }
                rewardBinding.image.contentDescription = reward.name
                rewardBinding.image.loadDropImage(reward.imageUrl, TwitchDropImageSource.ORIGINAL)
                binding.rewardStrip.addView(rewardBinding.root)
            }
        }
    }

    private infix fun Set<String>.xor(other: Set<String>): Set<String> =
        (this - other) + (other - this)

    private companion object {
        const val SECTION = 0
        const val CARD = 1
        const val STATE = "state"
    }
}

internal fun ImageView.loadDropImage(
    url: String?,
    source: TwitchDropImageSource,
) {
    if (url.isNullOrBlank()) {
        dispose()
        setImageResource(R.drawable.ic_drops)
        return
    }
    load(dropsImageUrl(url, source)) {
        placeholder(R.drawable.ic_drops)
        error(R.drawable.ic_thumbnail_error)
        fallback(R.drawable.ic_thumbnail_error)
        crossfade(false)
    }
}

private fun String?.formatCampaignTime(context: Context): String? {
    val timestamp = this
        ?.let(Instant::parseOrNull)
        ?.toEpochMilliseconds()
        ?: return null
    return DateUtils.formatDateTime(
        context,
        timestamp,
        DateUtils.FORMAT_SHOW_DATE or
            DateUtils.FORMAT_SHOW_TIME or
            DateUtils.FORMAT_ABBREV_ALL,
    )
}
