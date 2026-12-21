package com.github.andreyasadchy.xtra.ui.following.overview

import android.content.res.Configuration
import android.graphics.Typeface
import android.os.Parcelable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.StyleSpan
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.ItemFollowingSectionBinding
import com.github.andreyasadchy.xtra.model.VideoHistory
import com.github.andreyasadchy.xtra.model.ui.Game
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.model.ui.UpcomingStream
import com.github.andreyasadchy.xtra.ui.common.streamContentsSame
import com.github.andreyasadchy.xtra.ui.common.ExpressiveShapeStyling
import com.github.andreyasadchy.xtra.ui.common.OverviewStreamsAdapter
import com.github.andreyasadchy.xtra.ui.common.usesExpressiveInterface
import com.github.andreyasadchy.xtra.ui.common.SectionStatus
import com.github.andreyasadchy.xtra.ui.common.bindStatus

data class FollowingOverviewSection(
    val key: String,
    val titleRes: Int,
    val emptyRes: Int,
    val title: CharSequence? = null,
    val streams: List<Stream> = emptyList(),
    val games: List<Game> = emptyList(),
    val videos: List<VideoHistory> = emptyList(),
    val scheduledStreams: List<UpcomingStream> = emptyList(),
    val isLoading: Boolean = false,
    val showSeeAll: Boolean = true,
    val isFeatured: Boolean = false,
    val status: SectionStatus? = null,
    val showingEarlierResults: Boolean = false,
    val liveLabel: Int = R.string.live,
)

class FollowingOverviewAdapter(
    private val fragment: androidx.fragment.app.Fragment,
    private val onStreamClick: (Stream) -> Unit,
    private val onVideoClick: (VideoHistory) -> Unit,
    private val onUpcomingClick: (UpcomingStream) -> Unit,
    private val onSeeAll: (String) -> Unit,
    private val onGameClick: (Game) -> Unit = {},
    private val onStreamTagClick: (String) -> Unit = {},
    private val onStreamShelfAttached: ((String, RecyclerView, (Int) -> Stream?, Boolean) -> Unit)? = null,
    private val onStreamShelfDetached: ((String) -> Unit)? = null,
    private val onVideoShelfAttached: ((String, RecyclerView, (Int) -> VideoHistory?) -> Unit)? = null,
    private val onVideoShelfDetached: ((String) -> Unit)? = null,
    private val useFollowedStreamCardLayout: Boolean = false,
    private val onRetry: (String) -> Unit = {},
) : ListAdapter<FollowingOverviewSection, FollowingOverviewAdapter.ViewHolder>(DIFF_CALLBACK) {

    // A cold page grows downward. Never remove an already visible row just because
    // an earlier shelf is being retried or the trending category changes.
    private var revealedCount = 0

    fun submitSections(sections: List<FollowingOverviewSection>) {
        val visible = revealedSections(sections, revealedCount)
        revealedCount = visible.size
        submitList(visible)
    }

    private val shelfLayoutStates = mutableMapOf<String, Parcelable>()

    init {
        setHasStableIds(true)
    }

    override fun getItemId(position: Int): Long = getItem(position).key.hashCode().toLong()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val expressive = parent.context.usesExpressiveInterface()
        val layout = if (expressive) {
            R.layout.item_following_section
        } else {
            R.layout.item_following_section_classic
        }
        val itemView = LayoutInflater.from(parent.context).inflate(layout, parent, false)
        if (expressive) ExpressiveShapeStyling.applyFollowingOverviewSection(itemView)
        return ViewHolder(ItemFollowingSectionBinding.bind(itemView))
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position), position > 0)
    }

    override fun onViewRecycled(holder: ViewHolder) {
        holder.saveShelfState()
        holder.detachStreamShelf()
        holder.detachVideoShelf()
        holder.clearBoundSection()
        super.onViewRecycled(holder)
    }

    override fun onViewDetachedFromWindow(holder: ViewHolder) {
        holder.saveShelfState()
        super.onViewDetachedFromWindow(holder)
    }

    inner class ViewHolder(
        private val binding: ItemFollowingSectionBinding,
    ) : RecyclerView.ViewHolder(binding.root) {
        private val shelfAdapter by lazy(LazyThreadSafetyMode.NONE) {
            StreamShelfAdapter(fragment, onStreamClick, onStreamTagClick, compactOverviewCards = true)
        }
        private val videoShelfAdapter by lazy(LazyThreadSafetyMode.NONE) { VideoShelfAdapter(fragment, onVideoClick) }
        private val upcomingShelfAdapter by lazy(LazyThreadSafetyMode.NONE) { UpcomingStreamShelfAdapter(fragment, onUpcomingClick) }
        private val gameShelfAdapter by lazy(LazyThreadSafetyMode.NONE) { GameShelfAdapter(onGameClick) }
        private val featuredShelfAdapter by lazy(LazyThreadSafetyMode.NONE) { FeaturedStreamShelfAdapter(fragment, onStreamClick, onStreamTagClick) }
        private val feedStreamShelfAdapter by lazy {
            OverviewStreamsAdapter(fragment, onStreamTagClick)
        }
        private val feedFeaturedShelfAdapter by lazy {
            OverviewStreamsAdapter(fragment, onStreamTagClick, featuredCarousel = true)
        }
        private var shelfType: ShelfType? = null
        private var boundStreamShelfKey: String? = null
        private var boundVideoShelfKey: String? = null
        private var boundSectionKey: String? = null
        private var submittedStreams: List<Stream>? = null
        private var submittedGames: List<Game>? = null
        private var submittedVideos: List<VideoHistory>? = null
        private var submittedScheduledStreams: List<UpcomingStream>? = null
        private var layoutOrientation = binding.root.resources.configuration.orientation

        init {
            binding.shelfRecyclerView.apply {
                itemAnimator = null
                isNestedScrollingEnabled = false
                clipToPadding = false
            }
            binding.seeAll.setOnClickListener {
                boundSectionKey?.let(onSeeAll)
            }
            binding.heroPrevious.setOnClickListener {
                scrollFeaturedShelf(-1)
            }
            binding.heroNext.setOnClickListener {
                scrollFeaturedShelf(1)
            }
        }

        private val usesFollowedStreamCardLayout: Boolean
            get() = useFollowedStreamCardLayout && binding.root.context.usesExpressiveInterface()

        private fun scrollFeaturedShelf(direction: Int) {
            if (usesFollowedStreamCardLayout) {
                feedFeaturedShelfAdapter.scrollBy(binding.shelfRecyclerView, direction)
            } else {
                featuredShelfAdapter.scrollBy(binding.shelfRecyclerView, direction)
            }
        }

        fun bind(section: FollowingOverviewSection, showDivider: Boolean) {
            val orientation = binding.root.resources.configuration.orientation
            val orientationChanged = layoutOrientation != orientation
            layoutOrientation = orientation
            binding.sectionDivider.visibility = if (showDivider) android.view.View.VISIBLE else android.view.View.GONE
            if (boundSectionKey != section.key) {
                saveShelfState()
                clearFeedSection()
                boundSectionKey = section.key
                submittedStreams = null
                submittedGames = null
                submittedVideos = null
                submittedScheduledStreams = null
            }
            binding.sectionTitle.apply {
                text = section.title ?: context.getText(section.titleRes)
                val history = if (section.showingEarlierResults) {
                    context.getDrawable(R.drawable.ic_picker_history_24)?.mutate()?.apply {
                        val size = textSize.toInt()
                        setBounds(0, 0, size, size)
                        setTint(currentTextColor)
                        alpha = 160
                    }
                } else null
                compoundDrawablePadding = (4 * resources.displayMetrics.density).toInt()
                setCompoundDrawablesRelative(null, null, history, null)
                contentDescription = if (section.showingEarlierResults) {
                    context.getString(R.string.following_cached_recommendations, text)
                } else null
            }
            val hasItems = section.streams.isNotEmpty() || section.games.isNotEmpty() || section.videos.isNotEmpty() || section.scheduledStreams.isNotEmpty()
            val status = if (section.isLoading && !hasItems) SectionStatus(loading = true) else section.status
            val compactEmptyState = binding.root.context.usesExpressiveInterface() &&
                !hasItems && status == null
            binding.sectionTitle.visibility = if (compactEmptyState) android.view.View.GONE else android.view.View.VISIBLE
            if (compactEmptyState) {
                val title = section.title ?: binding.root.context.getText(section.titleRes)
                val message = binding.root.context.getText(section.emptyRes)
                binding.emptyMessage.text = SpannableStringBuilder(title)
                    .append(" · ")
                    .append(message)
                    .apply {
                        setSpan(StyleSpan(Typeface.BOLD), 0, title.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
            } else {
                binding.emptyMessage.setText(section.emptyRes)
            }
            binding.emptyMessage.visibility = if (hasItems || status != null) android.view.View.GONE else android.view.View.VISIBLE
            binding.sectionStatus.bindStatus(status, section.title ?: binding.root.context.getText(section.titleRes)) { onRetry(section.key) }
            binding.shelfRecyclerView.visibility = if (hasItems) android.view.View.VISIBLE else android.view.View.GONE
            binding.seeAll.visibility = if (hasItems && section.showSeeAll) android.view.View.VISIBLE else android.view.View.GONE
            // An empty or failed section has no horizontal content. In particular,
            // don't initialize adapters and the preview machinery for a hidden shelf.
            if (!hasItems) {
                detachStreamShelf()
                detachVideoShelf()
                if (shelfType != null) {
                    clearFeedSection()
                    binding.shelfRecyclerView.adapter = null
                    shelfType = null
                }
                binding.heroPrevious.visibility = android.view.View.GONE
                binding.heroNext.visibility = android.view.View.GONE
                return
            }
            val nextShelfType = when {
                section.isFeatured && section.streams.isNotEmpty() -> ShelfType.FEATURED
                section.games.isNotEmpty() -> ShelfType.GAME
                section.videos.isNotEmpty() -> ShelfType.VIDEO
                section.scheduledStreams.isNotEmpty() -> ShelfType.UPCOMING
                else -> ShelfType.STREAM
            }
            if ((nextShelfType != ShelfType.STREAM && nextShelfType != ShelfType.FEATURED) || section.streams.isEmpty()) {
                detachStreamShelf()
            }
            if (nextShelfType != ShelfType.VIDEO || section.videos.isEmpty()) {
                detachVideoShelf()
            }
            if (shelfType != nextShelfType) {
                clearFeedSection()
                when (nextShelfType) {
                    ShelfType.STREAM, ShelfType.FEATURED -> submittedStreams = null
                    ShelfType.VIDEO -> submittedVideos = null
                    ShelfType.UPCOMING -> submittedScheduledStreams = null
                    ShelfType.GAME -> submittedGames = null
                }
                configureShelfLayout(nextShelfType)
                // Holders schedule images through the adapter that created them.
                // Keep the native pool local and clear incompatible holders on type changes.
                binding.shelfRecyclerView.adapter = when (nextShelfType) {
                    ShelfType.VIDEO -> videoShelfAdapter
                    ShelfType.UPCOMING -> upcomingShelfAdapter
                    ShelfType.GAME -> gameShelfAdapter
                    ShelfType.FEATURED -> if (usesFollowedStreamCardLayout) feedFeaturedShelfAdapter else featuredShelfAdapter
                    ShelfType.STREAM -> if (usesFollowedStreamCardLayout) feedStreamShelfAdapter else shelfAdapter
                }
                shelfType = nextShelfType
            }
            binding.heroPrevious.visibility = if (section.isFeatured && section.streams.size > 1) android.view.View.VISIBLE else android.view.View.GONE
            binding.heroNext.visibility = if (section.isFeatured && section.streams.size > 1) android.view.View.VISIBLE else android.view.View.GONE
            when (nextShelfType) {
                ShelfType.VIDEO -> {
                    if (submittedVideos == null || submittedVideos != section.videos) {
                        videoShelfAdapter.submitList(section.videos)
                        submittedVideos = section.videos
                    }
                    restoreShelfState(section.key)
                    if (hasItems && boundVideoShelfKey != section.key) {
                        detachVideoShelf()
                        boundVideoShelfKey = section.key
                        onVideoShelfAttached?.invoke(section.key, binding.shelfRecyclerView) { position ->
                            videoShelfAdapter.currentList.getOrNull(position)
                        }
                    }
                }
                ShelfType.UPCOMING -> {
                    if (submittedScheduledStreams == null || submittedScheduledStreams != section.scheduledStreams) {
                        upcomingShelfAdapter.submitList(section.scheduledStreams)
                        submittedScheduledStreams = section.scheduledStreams
                    }
                    restoreShelfState(section.key)
                }
                ShelfType.GAME -> {
                    if (submittedGames == null || !gameListsSame(submittedGames!!, section.games)) {
                        gameShelfAdapter.submitList(section.games)
                        submittedGames = section.games
                    }
                    restoreShelfState(section.key)
                }
                ShelfType.FEATURED -> {
                    if (submittedStreams == null || !streamListsSame(submittedStreams!!, section.streams)) {
                        if (usesFollowedStreamCardLayout) {
                            feedFeaturedShelfAdapter.submitList(section.streams)
                        } else {
                            featuredShelfAdapter.submitList(section.streams)
                        }
                        submittedStreams = section.streams
                    }
                    if (shelfLayoutStates[section.key] == null) {
                        if (usesFollowedStreamCardLayout) {
                            feedFeaturedShelfAdapter.centerInitialCard(binding.shelfRecyclerView)
                        } else {
                            featuredShelfAdapter.centerInitialCard(binding.shelfRecyclerView)
                        }
                    }
                    restoreShelfState(section.key)
                    if (hasItems && boundStreamShelfKey != section.key) {
                        detachStreamShelf()
                        boundStreamShelfKey = section.key
                        onStreamShelfAttached?.invoke(section.key, binding.shelfRecyclerView, { position ->
                            if (usesFollowedStreamCardLayout) feedFeaturedShelfAdapter.currentList.getOrNull(position)
                            else featuredShelfAdapter.currentList.getOrNull(position)
                        }, true)
                    }
                }
                ShelfType.STREAM -> {
                    if (usesFollowedStreamCardLayout) feedStreamShelfAdapter.updateLiveLabel(section.liveLabel)
                    else shelfAdapter.updateLiveLabel(section.liveLabel)
                    if (submittedStreams == null || !streamListsSame(submittedStreams!!, section.streams)) {
                        if (usesFollowedStreamCardLayout) {
                            feedStreamShelfAdapter.submitList(section.streams)
                        } else {
                            shelfAdapter.submitList(section.streams)
                        }
                        submittedStreams = section.streams
                    }
                    if (orientationChanged && !usesFollowedStreamCardLayout) shelfAdapter.notifyDataSetChanged()
                    restoreShelfState(section.key)
                    if (hasItems && boundStreamShelfKey != section.key) {
                        detachStreamShelf()
                        boundStreamShelfKey = section.key
                        onStreamShelfAttached?.invoke(section.key, binding.shelfRecyclerView, { position ->
                            if (usesFollowedStreamCardLayout) feedStreamShelfAdapter.currentList.getOrNull(position)
                            else shelfAdapter.currentList.getOrNull(position)
                        }, false)
                    }
                }
            }
        }

        private fun configureShelfLayout(type: ShelfType) {
            val shelf = binding.shelfRecyclerView
            val compactStreamShelf = type == ShelfType.STREAM && binding.root.context.usesExpressiveInterface()
            val followedStreamShelf = usesFollowedStreamCardLayout &&
                (type == ShelfType.STREAM || type == ShelfType.FEATURED)
            val shelfSidePadding = if (compactStreamShelf || followedStreamShelf || type == ShelfType.UPCOMING) 0
                else (16 * shelf.resources.displayMetrics.density).toInt()
            shelf.setPaddingRelative(shelfSidePadding, shelf.paddingTop, shelfSidePadding, shelf.paddingBottom)
            if (type == ShelfType.UPCOMING) {
                val spanCount = if (shelf.resources.configuration.smallestScreenWidthDp >= 600) 2 else 1
                shelf.layoutManager = GridLayoutManager(shelf.context, spanCount).apply {
                    spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                        override fun getSpanSize(position: Int): Int =
                            if (spanCount > 1 && position == 0) spanCount else 1
                    }
                }
            } else {
                shelf.layoutManager = LinearLayoutManager(shelf.context, RecyclerView.HORIZONTAL, false)
            }
            shelf.setHasFixedSize(
                type != ShelfType.STREAM && type != ShelfType.UPCOMING && !followedStreamShelf,
            )
        }

        fun saveShelfState() {
            if (shelfType == null) return
            val key = boundSectionKey ?: return
            binding.shelfRecyclerView.layoutManager?.onSaveInstanceState()?.let { shelfLayoutStates[key] = it }
        }

        private fun restoreShelfState(key: String) {
            val state = shelfLayoutStates.remove(key) ?: return
            binding.shelfRecyclerView.post {
                if (boundSectionKey == key) {
                    binding.shelfRecyclerView.layoutManager?.onRestoreInstanceState(state)
                } else {
                    shelfLayoutStates.putIfAbsent(key, state)
                }
            }
        }

        fun detachStreamShelf() {
            boundStreamShelfKey?.let(onStreamShelfDetached ?: {})
            boundStreamShelfKey = null
        }

        fun detachVideoShelf() {
            boundVideoShelfKey?.let(onVideoShelfDetached ?: {})
            boundVideoShelfKey = null
        }

        private fun clearFeedSection() {
            // Cancel pending diffs before a recycled shelf can expose another section's cards.
            (binding.shelfRecyclerView.adapter as? OverviewStreamsAdapter)?.clearSection()
        }

        fun clearBoundSection() {
            boundSectionKey = null
        }
    }

    private enum class ShelfType { STREAM, FEATURED, VIDEO, UPCOMING, GAME }

    private companion object {
        val DIFF_CALLBACK = object : DiffUtil.ItemCallback<FollowingOverviewSection>() {
            override fun areItemsTheSame(oldItem: FollowingOverviewSection, newItem: FollowingOverviewSection): Boolean =
                oldItem.key == newItem.key

            override fun areContentsTheSame(oldItem: FollowingOverviewSection, newItem: FollowingOverviewSection): Boolean =
                followingOverviewSectionContentsSame(oldItem, newItem)
        }
    }
}

internal fun followingOverviewSectionsSame(
    old: List<FollowingOverviewSection>,
    new: List<FollowingOverviewSection>,
): Boolean {
    return old.size == new.size && old.indices.all { index ->
        old[index].key == new[index].key &&
            followingOverviewSectionContentsSame(old[index], new[index])
    }
}

internal fun followingOverviewSectionContentsSame(
    old: FollowingOverviewSection,
    new: FollowingOverviewSection,
): Boolean {
    if (old.titleRes != new.titleRes ||
        old.liveLabel != new.liveLabel ||
        old.emptyRes != new.emptyRes ||
        old.title != new.title ||
        old.isLoading != new.isLoading ||
        old.showSeeAll != new.showSeeAll ||
        old.isFeatured != new.isFeatured ||
        old.showingEarlierResults != new.showingEarlierResults ||
        old.status != new.status
    ) return false

    return streamListsSame(old.streams, new.streams) &&
        gameListsSame(old.games, new.games) &&
        old.videos == new.videos &&
        old.scheduledStreams == new.scheduledStreams
}

private fun streamListsSame(old: List<Stream>, new: List<Stream>): Boolean {
    if (old === new) return true
    return old.size == new.size && old.indices.all { index ->
        val oldStream = old[index]
        val newStream = new[index]
        // Contents already compare every field used by streamIdentity().
        oldStream === newStream || streamContentsSame(oldStream, newStream)
    }
}

private fun gameListsSame(old: List<Game>, new: List<Game>): Boolean {
    if (old === new) return true
    return old.size == new.size && old.indices.all { index ->
        val oldGame = old[index]
        val newGame = new[index]
        oldGame.id == newGame.id &&
            oldGame.slug == newGame.slug &&
            oldGame.name == newGame.name &&
            oldGame.boxArtURL == newGame.boxArtURL &&
            oldGame.viewerCount == newGame.viewerCount &&
            oldGame.broadcasterCount == newGame.broadcasterCount &&
            oldGame.followerCount == newGame.followerCount &&
            oldGame.vodPosition == newGame.vodPosition &&
            oldGame.vodDuration == newGame.vodDuration &&
            oldGame.accountFollow == newGame.accountFollow &&
            oldGame.localFollow == newGame.localFollow &&
            tagListsSame(oldGame.tags, newGame.tags)
    }
}

private fun tagListsSame(
    old: List<com.github.andreyasadchy.xtra.model.ui.Tag>?,
    new: List<com.github.andreyasadchy.xtra.model.ui.Tag>?,
): Boolean {
    if (old === new) return true
    val oldTags = old.orEmpty()
    val newTags = new.orEmpty()
    return oldTags.size == newTags.size && oldTags.indices.all { index ->
        oldTags[index].id == newTags[index].id && oldTags[index].name == newTags[index].name
    }
}

internal fun revealedSections(
    sections: List<FollowingOverviewSection>,
    previouslyShown: Int,
): List<FollowingOverviewSection> {
    val pending = sections.indexOfFirst { it.isLoading }
    if (pending < 0) return sections
    return sections.take(maxOf(previouslyShown, pending + 1))
}
