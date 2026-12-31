package com.github.andreyasadchy.xtra.ui.common

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.view.updateLayoutParams
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import androidx.paging.PagingDataAdapter
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.FragmentStreamsListItemBinding
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.ui.channel.ChannelPagerFragmentDirections
import com.github.andreyasadchy.xtra.ui.drops.StreamDropsBottomSheet
import com.github.andreyasadchy.xtra.ui.game.GamePagerFragmentDirections
import com.github.andreyasadchy.xtra.ui.main.MainActivity
import com.github.andreyasadchy.xtra.ui.search.SearchHistoryRecorder
import com.github.andreyasadchy.xtra.ui.multiview.MultiviewFragment
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.ui.tv.TvFocusHelper
import com.github.andreyasadchy.xtra.util.isTelevision
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

internal class StreamsAdapter(
    fragment: Fragment,
    selectTag: (String) -> Unit,
    showGame: Boolean = true,
    onStreamClick: ((Stream) -> Unit)? = null,
    recordSearchHistory: Boolean = false,
) : PagingDataAdapter<Stream, StreamCards.Holder>(StreamCardDiff) {
    private val cards = StreamCards(fragment, selectTag, showGame, onStreamClick, recordSearchHistory)
    private var presentationPrewarmJob: Job? = null

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        cards.attach(recyclerView)
        presentationPrewarmJob?.cancel()
        presentationPrewarmJob = CoroutineScope(Dispatchers.Main.immediate).launch {
            onPagesUpdatedFlow.collectLatest { cards.prewarm(itemCount, ::peek) }
        }
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        presentationPrewarmJob?.cancel()
        presentationPrewarmJob = null
        cards.detach()
        super.onDetachedFromRecyclerView(recyclerView)
    }

    private var horizontal = false

    fun setHorizontalCards(enabled: Boolean) {
        if (horizontal == enabled) return
        horizontal = enabled
        notifyItemRangeChanged(0, itemCount)
    }

    override fun getItemViewType(position: Int) = if (horizontal) 1 else 0
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = cards.create(parent, horizontal = viewType == 1)
    override fun onBindViewHolder(holder: StreamCards.Holder, position: Int) =
        cards.bind(holder, getItem(position))

    override fun onBindViewHolder(holder: StreamCards.Holder, position: Int, payloads: MutableList<Any>) =
        cards.bind(holder, getItem(position), payloads)

    override fun onViewRecycled(holder: StreamCards.Holder) = cards.recycle(holder)
}

/** Overview supplies complete snapshots. No paging presenter or page collection is needed. */
internal class OverviewStreamsAdapter(
    fragment: Fragment,
    selectTag: (String) -> Unit,
    private val featuredCarousel: Boolean = false,
) : ListAdapter<Stream, StreamCards.Holder>(StreamCardDiff) {
    private val cards = StreamCards(fragment, selectTag, shelfCardSizing = true)
    private var liveLabel = R.string.live
    private var featuredSnapHelper: PagerSnapHelper? = null
    private var featuredRecyclerView: RecyclerView? = null
    private var shouldCenterFeaturedCard = false
    private var initialFeaturedCardPositioned = false

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        cards.attach(recyclerView)
        recyclerView.addOnLayoutChangeListener(shelfLayoutChangeListener)
        if (featuredCarousel) {
            featuredRecyclerView = recyclerView
            recyclerView.clipToPadding = false
            featuredSnapHelper = PagerSnapHelper().also { it.attachToRecyclerView(recyclerView) }
        }
        recyclerView.post { updateShelfCardSizing(recyclerView) }
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        cards.detach()
        recyclerView.removeOnLayoutChangeListener(shelfLayoutChangeListener)
        featuredSnapHelper?.attachToRecyclerView(null)
        featuredSnapHelper = null
        featuredRecyclerView = null
        super.onDetachedFromRecyclerView(recyclerView)
    }

    override fun onCurrentListChanged(previousList: List<Stream>, currentList: List<Stream>) {
        if (hasObservers()) cards.prewarm(currentList.size, currentList::get)
        centerFeaturedCardIfReady()
    }

    fun clearSection() {
        shouldCenterFeaturedCard = false
        initialFeaturedCardPositioned = false
        submitList(null)
    }

    fun updateLiveLabel(label: Int) {
        if (liveLabel == label) return
        liveLabel = label
        notifyItemRangeChanged(0, itemCount, StreamLiveStatsPayload)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): StreamCards.Holder =
        cards.create(parent).also { holder ->
            if (parent is RecyclerView) {
                holder.itemView.layoutParams.width = shelfCardWidth(parent)
                updateShelfCardSizing(parent)
            }
        }

    override fun onBindViewHolder(holder: StreamCards.Holder, position: Int) =
        bindCard(holder, position, emptyList())

    override fun onBindViewHolder(holder: StreamCards.Holder, position: Int, payloads: MutableList<Any>) =
        bindCard(holder, position, payloads)

    private fun bindCard(holder: StreamCards.Holder, position: Int, payloads: List<Any>) {
        if (payloads.isNotEmpty() && payloads.all { it === StreamLiveStatsPayload }) {
            return cards.bind(holder, getItem(position), payloads, liveLabel)
        }
        (holder.itemView.parent as? RecyclerView)?.let { recyclerView ->
            val params = holder.itemView.layoutParams
            val cardWidth = shelfCardWidth(recyclerView)
            if (params.width != cardWidth) {
                params.width = cardWidth
                holder.itemView.layoutParams = params
            }
        }
        cards.bind(holder, getItem(position), payloads, liveLabel)
    }

    override fun onViewRecycled(holder: StreamCards.Holder) = cards.recycle(holder)

    private val shelfLayoutChangeListener = View.OnLayoutChangeListener { view, left, _, right, _, oldLeft, _, oldRight, _ ->
        if (right - left != oldRight - oldLeft) {
            val recyclerView = view as RecyclerView
            recyclerView.post { updateShelfCardSizing(recyclerView) }
        }
    }

    private fun updateShelfCardSizing(recyclerView: RecyclerView) {
        if (recyclerView.adapter !== this || recyclerView.width <= 0) return
        val cardWidth = shelfCardWidth(recyclerView)
        if (featuredCarousel) {
            val sidePadding = ((recyclerView.width - cardWidth) / 2).coerceAtLeast(0)
            if (recyclerView.paddingLeft != sidePadding || recyclerView.paddingRight != sidePadding) {
                recyclerView.setPadding(sidePadding, recyclerView.paddingTop, sidePadding, recyclerView.paddingBottom)
            }
        }
        repeat(recyclerView.childCount) { index ->
            val item = recyclerView.getChildAt(index)
            val params = item.layoutParams ?: return@repeat
            if (params.width != cardWidth) {
                params.width = cardWidth
                item.layoutParams = params
            }
        }
    }

    private fun shelfCardWidth(recyclerView: RecyclerView): Int {
        val measuredWidth = recyclerView.width.takeIf { it > 0 }
            ?: recyclerView.rootView.width.takeIf { it > 0 }
            ?: recyclerView.resources.displayMetrics.widthPixels
        val availableWidth = if (featuredCarousel) {
            measuredWidth
        } else {
            (measuredWidth - recyclerView.paddingLeft - recyclerView.paddingRight).coerceAtLeast(1)
        }
        val density = recyclerView.resources.displayMetrics.density
        val widthDp = availableWidth / density
        val narrowPhone = recyclerView.resources.configuration.smallestScreenWidthDp < 600
        val portrait = recyclerView.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
        return when {
            narrowPhone && portrait -> (availableWidth * 0.95f).toInt().coerceAtMost(availableWidth)
            narrowPhone -> ((widthDp / 2f).coerceIn(260f, 360f) * density).toInt()
            widthDp < 840f -> ((widthDp / 1.9f).coerceIn(290f, 360f) * density).toInt()
            else -> ((widthDp / 2f).coerceIn(320f, 380f) * density).toInt()
        }
    }

    fun scrollBy(recyclerView: RecyclerView, direction: Int) {
        if (!featuredCarousel || itemCount == 0) return
        val layoutManager = recyclerView.layoutManager as? androidx.recyclerview.widget.LinearLayoutManager ?: return
        val currentPosition = layoutManager.findFirstCompletelyVisibleItemPosition()
            .takeIf { it != RecyclerView.NO_POSITION }
            ?: layoutManager.findFirstVisibleItemPosition()
        if (currentPosition == RecyclerView.NO_POSITION) return
        recyclerView.smoothScrollToPosition((currentPosition + direction).coerceIn(0, itemCount - 1))
    }

    fun centerInitialCard(recyclerView: RecyclerView) {
        if (!featuredCarousel || initialFeaturedCardPositioned) return
        shouldCenterFeaturedCard = true
        featuredRecyclerView = recyclerView
        centerFeaturedCardIfReady()
    }

    private fun centerFeaturedCardIfReady() {
        val recyclerView = featuredRecyclerView ?: return
        if (!shouldCenterFeaturedCard || initialFeaturedCardPositioned || itemCount < 2) return
        recyclerView.post {
            if (featuredRecyclerView === recyclerView && shouldCenterFeaturedCard &&
                !initialFeaturedCardPositioned && itemCount > 1
            ) {
                shouldCenterFeaturedCard = false
                initialFeaturedCardPositioned = true
                recyclerView.smoothScrollToPosition(1)
            }
        }
    }
}

internal class StreamCards(
    private val fragment: Fragment,
    private val selectTag: (String) -> Unit,
    private val showGame: Boolean = true,
    private val onStreamClick: ((Stream) -> Unit)? = null,
    private val recordSearchHistory: Boolean = false,
    private val shelfCardSizing: Boolean = false,
) {
    private val thumbnailLoadScheduler = StreamThumbnailIdleScheduler()

    fun attach(recyclerView: RecyclerView) = thumbnailLoadScheduler.attachTo(recyclerView)
    fun detach() = thumbnailLoadScheduler.detach()

    fun prewarm(count: Int, itemAt: (Int) -> Stream?) {
        val context = fragment.context ?: return
        StreamViewerLabels.prewarm(context, count, itemAt, FeedUiPreferencesStore.current(context))
    }

    fun create(parent: ViewGroup, horizontal: Boolean = false): Holder {
        val binding = FragmentStreamsListItemBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        if (horizontal) with(binding) {
            // Keep the 16:9 preview and all controls, with the channel alongside it.
            thumbnail.updateLayoutParams<ConstraintLayout.LayoutParams> {
                width = (156 * parent.resources.displayMetrics.density).toInt()
                endToEnd = ConstraintLayout.LayoutParams.UNSET
            }
            userImageTarget.updateLayoutParams<ConstraintLayout.LayoutParams> {
                startToStart = ConstraintLayout.LayoutParams.UNSET
                startToEnd = thumbnail.id
                topToBottom = ConstraintLayout.LayoutParams.UNSET
                topToTop = ConstraintLayout.LayoutParams.PARENT_ID
                verticalBias = 0.5f
            }
            streamMetadata.updateLayoutParams<ConstraintLayout.LayoutParams> {
                topToBottom = ConstraintLayout.LayoutParams.UNSET
                topToTop = ConstraintLayout.LayoutParams.PARENT_ID
            }
        }
        return Holder(binding, createStreamTagViews(binding.tagsLayout))
    }

    fun bind(holder: Holder, item: Stream?, payloads: List<Any> = emptyList(), label: Int = R.string.live) {
        if (payloads.isNotEmpty() && payloads.all { it === StreamLiveStatsPayload }) {
            holder.updateLiveStats(item)
        } else {
            holder.beginImageBind(item)
            holder.bind(item)
        }
        holder.applyLiveLabel(label)
    }

    fun recycle(holder: Holder) {
        (fragment.requireContext().applicationContext as XtraApp).xtraModule.streamPreviewCoordinator
            .detachSurface(holder.previewSurface)
        holder.boundPreviewIdentity = null
        thumbnailLoadScheduler.clear(holder)
        holder.cancelImageWork()
    }

    inner class Holder internal constructor(
        private val binding: FragmentStreamsListItemBinding,
        private val tagViews: StreamTagViews,
    ) : RecyclerView.ViewHolder(binding.root), FeedImageRequestOwner {
        val previewSurface get() = binding.previewHost
        var boundPreviewIdentity: String? = null
        private val imageRequests = FeedImageRequestBag()
        private var boundImageIdentity: String? = null
        private var boundThumbnailKey: String? = null
        private var boundStream: Stream? = null
        private val uptimeBinder = StreamCardUptimeBinder(binding.uptime)
        private val dropsBadgeBinder = StreamDropsBadgeBinder(
            badge = binding.dropsBadge,
            onClick = { stream -> StreamDropsBottomSheet.show(fragment, stream) },
            touchTarget = if (shelfCardSizing) binding.dropsBadgeTarget else null,
        )

        init {
            if (shelfCardSizing) {
                val density = binding.root.resources.displayMetrics.density
                val targetSize = (48 * density + 0.5f).toInt()
                val avatarParams = binding.userImageTarget.layoutParams as ConstraintLayout.LayoutParams
                avatarParams.width = targetSize
                avatarParams.height = targetSize
                avatarParams.topMargin = (4 * density + 0.5f).toInt()
                avatarParams.bottomMargin = avatarParams.topMargin
                binding.userImageTarget.layoutParams = avatarParams
                binding.root.touchDelegate = ExpandedStreamCardTouchDelegate(
                    card = binding.root,
                    detailTargets = listOf(
                        binding.userImageTarget,
                        binding.username,
                        binding.gameName,
                        binding.dropsBadgeTarget,
                    ),
                    tagTargets = { tagViews.touchTargets },
                    titleScroll = binding.titleScroll,
                    targetSizePx = targetSize,
                )
            }
        }

        init {
            binding.root.setOnClickListener { boundStream?.let(::openStream) }
            TvFocusHelper.install(binding.root)
            if (binding.root.context.isTelevision()) {
                binding.root.setOnLongClickListener {
                    boundStream?.let(::openChannel)
                    boundStream != null
                }
            }
            binding.userImageTarget.setOnClickListener { boundStream?.let(::openChannel) }
            binding.username.setOnClickListener { boundStream?.let(::openChannel) }
            binding.gameName.setOnClickListener { boundStream?.let(::openGame) }
            binding.multiview.setOnClickListener { boundStream?.let(::openMultiview) }
            tagViews.setOnTagClickListener { tag ->
                boundStream?.let { stream ->
                    if (onStreamClick != null) onStreamClick.invoke(stream) else selectTag(tag)
                }
            }
        }

        fun beginImageBind(item: Stream?) {
            thumbnailLoadScheduler.clear(this)
            imageRequests.cancel()
            boundImageIdentity = item?.streamIdentity()
            boundThumbnailKey = null
        }

        fun applyLiveLabel(liveLabel: Int) = with(binding) {
            bindLiveStatus(liveBadge, viewers, uptime, liveLabel)
        }

        fun updateLiveStats(item: Stream?) {
            val stream = item ?: return
            val previous = boundStream
            boundStream = stream
            dropsBadgeBinder.updateStream(stream)
            if (previous?.viewerCount != stream.viewerCount) {
                StreamViewerLabels.update(binding.viewers, uptimeBinder, stream)
            }
            if (previous?.thumbnailGeneration != stream.thumbnailGeneration && stream.thumbnailURL != null) {
                imageRequests.cancel(binding.thumbnail)
                bindThumbnail(stream)
            }
        }

        override fun cancelImageRequests() {
            imageRequests.cancel()
        }

        override fun pauseImageRequests() {
            imageRequests.cancel(preserveRegistrations = true)
        }

        fun cancelImageWork() {
            cancelImageRequests()
            boundImageIdentity = null
            boundThumbnailKey = null
            dropsBadgeBinder.clear()
            uptimeBinder.clear()
        }

        fun bindThumbnail(item: Stream?) {
            val stream = item ?: return
            prepareStreamThumbnailImage(binding.thumbnail, stream)
            restoreWarmStreamThumbnail(stream, binding.thumbnail)
            val key = "${stream.thumbnailIdentity()}|generation=${stream.thumbnailGeneration}"
            boundThumbnailKey = key
            thumbnailLoadScheduler.runOrDefer(this@Holder, binding.thumbnail) {
                if (!binding.root.isAttachedToWindow ||
                    boundImageIdentity != stream.streamIdentity() ||
                    boundThumbnailKey != key
                ) return@runOrDefer
                loadStreamThumbnail(
                    context = fragment.requireContext(),
                    imageView = binding.thumbnail,
                    stream = stream,
                    scheduleFreshRequest = { freshRequest ->
                        thumbnailLoadScheduler.scheduleFresh(this@Holder, binding.thumbnail, freshRequest)
                    },
                )
                    ?.let { imageRequests.replace(binding.thumbnail, it) }
            }
        }

        fun bind(item: Stream?) {
            boundStream = item
            // Fresh and recycled holders have no previous video target. Only
            // detach when a bound surface changes identity, including a placeholder.
            if (boundPreviewIdentity != null && boundPreviewIdentity != boundImageIdentity) {
                (fragment.requireContext().applicationContext as XtraApp).xtraModule.streamPreviewCoordinator
                    .detachSurface(previewSurface)
            }
            boundPreviewIdentity = boundImageIdentity
            with(binding) {
                if (item != null) {
                    val context = fragment.requireContext()
                    dropsBadgeBinder.bind(item)
                    val uiPreferences = FeedUiPreferencesStore.current(context)
                    uptimeBinder.bind(item.createdAt, uiPreferences.showUptime)

                    val selectionMode = onStreamClick != null
                    multiview.visibility = if (selectionMode || item.channelLogin.isNullOrBlank() || context.isTelevision()) View.GONE else View.VISIBLE
                    if (item.channelImageURL != null) {
                        userImageTarget.visibility = View.VISIBLE
                        userImage.visibility = View.VISIBLE
                        userImageTarget.contentDescription = item.channelName?.let {
                            context.getString(R.string.player_open_channel, it)
                        }
                        prepareStreamProfileImage(userImage, item)
                        val profileRestored = restoreWarmStreamProfileImage(context, userImage, item)
                        if (!profileRestored) thumbnailLoadScheduler.runOrDefer(this@Holder, binding.userImage) {
                            if (binding.root.isAttachedToWindow && boundImageIdentity == item.streamIdentity()) {
                                loadStreamProfileImage(context, userImage, item)?.let {
                                    imageRequests.replace(binding.userImage, it)
                                }
                            }
                        }
                    } else {
                        userImageTarget.visibility = View.GONE
                        userImageTarget.contentDescription = null
                        userImage.visibility = View.GONE
                        userImage.setImageDrawable(null)
                        userImage.tag = null
                    }
                    if (item.channelName != null) {
                        username.visibility = View.VISIBLE
                        username.setVerifiedPartnerName(
                            item.displayName(uiPreferences),
                            item.broadcasterType,
                        )
                    } else {
                        username.visibility = View.GONE
                        username.setVerifiedPartnerName(null, null)
                    }
                    val streamTitle = item.title?.trim()
                    if (!streamTitle.isNullOrBlank()) {
                        title.visibility = View.VISIBLE
                        title.text = streamTitle
                    } else {
                        title.visibility = View.GONE
                    }
                    titleScroll.scrollTo(0, 0)
                    if (showGame && item.gameName != null) {
                        gameName.visibility = View.VISIBLE
                        gameName.text = item.gameName
                    } else {
                        gameName.visibility = View.GONE
                    }
                    if (item.thumbnailURL != null) {
                        thumbnail.visibility = View.VISIBLE
                        liveBadge.visibility = View.VISIBLE
                        bindThumbnail(item)
                    } else {
                        thumbnail.visibility = View.GONE
                        liveBadge.visibility = View.GONE
                        thumbnail.setImageDrawable(null)
                        thumbnail.tag = null
                    }
                    StreamViewerLabels.bind(viewers, item.viewerCount, uiPreferences)
                    val tags = if (uiPreferences.showTags) item.tags.orEmpty() else emptyList()
                    if (tags.isNotEmpty()) {
                        bindStreamTags(tagViews, tags)
                    } else {
                        clearStreamTags(tagViews)
                    }
                } else {
                    boundStream = null
                    dropsBadgeBinder.clear()
                    uptimeBinder.clear()
                    userImage.setImageDrawable(null)
                    userImage.tag = null
                    userImageTarget.visibility = View.GONE
                    userImageTarget.contentDescription = null
                    thumbnail.setImageDrawable(null)
                    thumbnail.tag = null
                    username.visibility = View.GONE
                    title.visibility = View.GONE
                    gameName.visibility = View.GONE
                    username.setVerifiedPartnerName(null, null)
                    titleScroll.scrollTo(0, 0)
                    viewers.visibility = View.GONE
                    clearStreamTags(tagViews)
                    tagsLayout.visibility = View.GONE
                    liveBadge.visibility = View.GONE
                }
            }
        }

        private fun openStream(stream: Stream) {
            if (recordSearchHistory) SearchHistoryRecorder.channel(fragment.requireContext(), stream)
            if (onStreamClick != null) {
                onStreamClick.invoke(stream)
            } else {
                (fragment.activity as? MainActivity)?.startStream(stream)
            }
        }

        private fun openChannel(stream: Stream) {
            if (recordSearchHistory) SearchHistoryRecorder.channel(fragment.requireContext(), stream)
            if (onStreamClick != null) {
                onStreamClick.invoke(stream)
            } else {
                fragment.findNavController().navigate(
                    ChannelPagerFragmentDirections.actionGlobalChannelPagerFragment(
                        channelId = stream.channelId,
                        channelLogin = stream.channelLogin,
                        channelName = stream.channelName,
                        channelImage = stream.channelImage,
                        streamId = stream.id,
                    ),
                )
            }
        }

        private fun openGame(stream: Stream) {
            if (showGame && !stream.gameName.isNullOrBlank()) {
                if (recordSearchHistory) SearchHistoryRecorder.game(fragment.requireContext(), stream)
                if (onStreamClick != null) {
                    onStreamClick.invoke(stream)
                } else {
                    fragment.findNavController().navigate(
                        GamePagerFragmentDirections.actionGlobalGamePagerFragment(
                            gameId = stream.gameId,
                            gameSlug = stream.gameSlug,
                            gameName = stream.gameName,
                        ),
                    )
                }
            }
        }

        private fun openMultiview(stream: Stream) {
            (fragment.activity as? MainActivity)?.let { activity ->
                if (activity.playerFragment != null) activity.closePlayer()
            }
            fragment.findNavController().navigate(R.id.multiviewFragment, MultiviewFragment.arguments(stream))
        }
    }
}
