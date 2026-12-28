package com.github.andreyasadchy.xtra.ui.saved.downloads

import android.content.ContentResolver
import android.content.Context
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.widget.PopupMenu
import androidx.core.net.toUri
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import androidx.paging.PagingDataAdapter
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import coil3.imageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.request.target
import coil3.request.transformations
import coil3.transform.CircleCropTransformation
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.FragmentDownloadsListItemBinding
import com.github.andreyasadchy.xtra.model.ui.DownloadProgress
import com.github.andreyasadchy.xtra.model.ui.OfflineVideo
import com.github.andreyasadchy.xtra.ui.channel.ChannelPagerFragmentDirections
import com.github.andreyasadchy.xtra.ui.common.thumbnailState
import com.github.andreyasadchy.xtra.ui.game.GamePagerFragmentDirections
import com.github.andreyasadchy.xtra.ui.saved.SavedItemSelection
import com.github.andreyasadchy.xtra.ui.saved.SavedSelectionCard
import com.github.andreyasadchy.xtra.ui.main.MainActivity
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.prefs
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlin.math.min

class DownloadsAdapter(
    private val fragment: Fragment,
    private val singleColumn: () -> Boolean,
    private val stopDownload: (OfflineVideo) -> Unit,
    private val resumeDownload: (OfflineVideo) -> Unit,
    private val convertVideo: (OfflineVideo) -> Unit,
    private val moveVideo: (OfflineVideo) -> Unit,
    private val updateChatUrl: (OfflineVideo) -> Unit,
    private val shareVideo: (OfflineVideo) -> Unit,
    private val deleteVideo: (OfflineVideo) -> Unit,
    private val selection: SavedItemSelection,
) : PagingDataAdapter<OfflineVideo, DownloadsAdapter.PagingViewHolder>(
    object : DiffUtil.ItemCallback<OfflineVideo>() {
        override fun areItemsTheSame(oldItem: OfflineVideo, newItem: OfflineVideo): Boolean {
            return oldItem.id == newItem.id
        }

        override fun areContentsTheSame(oldItem: OfflineVideo, newItem: OfflineVideo): Boolean {
            return false //bug, oldItem and newItem are sometimes the same
        }
    }) {

    override fun getItemViewType(position: Int): Int =
        if (singleColumn()) R.layout.fragment_downloads_list_item_compact else R.layout.fragment_downloads_list_item

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PagingViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(viewType, parent, false)
        val binding = FragmentDownloadsListItemBinding.bind(view)
        return PagingViewHolder(binding, fragment)
    }

    override fun onBindViewHolder(holder: PagingViewHolder, position: Int) {
        holder.bind(getItem(position))
        holder.bindSelection(peek(position))
    }

    override fun onBindViewHolder(holder: PagingViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isEmpty() || payloads.any { it !== SavedItemSelection.PAYLOAD && it !== ProgressPayload }) {
            super.onBindViewHolder(holder, position, payloads)
            return
        }
        val item = peek(position) ?: return
        if (payloads.any { it === ProgressPayload }) holder.bindStatus(item)
        if (payloads.any { it === SavedItemSelection.PAYLOAD }) holder.bindSelection(item)
    }

    private object ProgressPayload

    internal fun notifyProgressChanged(id: Int) {
        val position = loadedPositions[id] ?: return
        // A page can move or drop before the position index refreshes.
        if (position in 0 until itemCount && peek(position)?.id == id) {
            notifyItemChanged(position, ProgressPayload)
        }
    }

    fun canSelect(item: OfflineVideo): Boolean = DownloadsViewModel.canSelectForDeletion(item) &&
        activeVideoDownloads.orEmpty().none { it.id == item.id } && activeStreamDownloads.orEmpty().none { it.id == item.id }

    private var loadedPositions: Map<Int, Int> = emptyMap()

    init {
        addOnPagesUpdatedListener {
            val current = snapshot()
            loadedPositions = current.items.mapIndexed { index, item -> item.id to index + current.placeholdersBefore }.toMap()
            selection.refreshLoadedItems()
        }
    }

    fun notifySelectionChanged(id: String?) {
        if (id == null) notifyItemRangeChanged(0, itemCount, SavedItemSelection.PAYLOAD)
        else id.toIntOrNull()?.let(loadedPositions::get)?.let { notifyItemChanged(it, SavedItemSelection.PAYLOAD) }
    }

    var activeVideoDownloads: List<DownloadProgress>? = null
    var activeStreamDownloads: List<DownloadProgress>? = null

    fun updateStatus(binding: FragmentDownloadsListItemBinding, context: Context, item: OfflineVideo, progress: DownloadProgress?) {
        with(binding) {
            val itemStatus = if ((item.status == OfflineVideo.STATUS_DOWNLOADING || item.status == OfflineVideo.STATUS_QUEUED || item.status == OfflineVideo.STATUS_WAITING_FOR_STREAM) && progress == null) {
                OfflineVideo.STATUS_PENDING
            } else {
                item.status
            }
            val unverified = item.hasUnverifiedVodPartial() &&
                (itemStatus == OfflineVideo.STATUS_PENDING || item.hasDownloadFailure())
            options.setOnClickListener { it ->
                PopupMenu(context, it).apply {
                    inflate(R.menu.offline_item)
                    when (itemStatus) {
                        OfflineVideo.STATUS_DOWNLOADING, OfflineVideo.STATUS_QUEUED, OfflineVideo.STATUS_WAITING_FOR_NETWORK, OfflineVideo.STATUS_WAITING_FOR_WIFI, OfflineVideo.STATUS_WAITING_FOR_STREAM -> {
                            menu.findItem(R.id.stopDownload).isVisible = true
                        }
                        OfflineVideo.STATUS_PENDING, OfflineVideo.STATUS_FAILED, OfflineVideo.STATUS_VOD_RESTRICTED,
                        OfflineVideo.STATUS_VOD_UNAVAILABLE, OfflineVideo.STATUS_VOD_OFFLINE -> {
                            if (item.live) {
                                menu.findItem(R.id.stopDownload).isVisible = true
                            }
                            menu.findItem(R.id.resumeDownload).apply {
                                isVisible = !unverified
                                if (item.hasDownloadFailure()) setTitle(R.string.retry)
                            }
                        }
                        else -> {
                            menu.findItem(R.id.moveVideo).apply {
                                isVisible = true
                                title = context.getString(
                                    if (item.url?.toUri()?.scheme == ContentResolver.SCHEME_CONTENT) {
                                        R.string.move_to_app_storage
                                    } else {
                                        R.string.move_to_shared_storage
                                    }
                                )
                            }
                            if (item.url?.endsWith(".m3u8") == true) {
                                menu.findItem(R.id.convertVideo).isVisible = true
                            }
                            menu.findItem(R.id.updateChatUrl).isVisible = true
                            if (item.url?.toUri()?.scheme == ContentResolver.SCHEME_CONTENT) {
                                menu.findItem(R.id.shareVideo).isVisible = true
                            }
                        }
                    }
                    setOnMenuItemClickListener {
                        when (it.itemId) {
                            R.id.stopDownload -> stopDownload(item)
                            R.id.resumeDownload -> resumeDownload(item)
                            R.id.convertVideo -> convertVideo(item)
                            R.id.moveVideo -> moveVideo(item)
                            R.id.updateChatUrl -> updateChatUrl(item)
                            R.id.shareVideo -> shareVideo(item)
                            R.id.delete -> deleteVideo(item)
                            else -> menu.close()
                        }
                        true
                    }
                    show()
                }
            }
            if (itemStatus == OfflineVideo.STATUS_DOWNLOADED) {
                status.visibility = View.GONE
            } else {
                downloadProgress.text = if (unverified) {
                    context.getString(R.string.vod_cannot_resume)
                } else when (itemStatus) {
                    OfflineVideo.STATUS_DOWNLOADING -> {
                        if (item.live || progress == null) {
                            context.getString(R.string.downloading)
                        } else {
                            context.getString(R.string.downloading_progress, ((progress.progress.toFloat() / progress.maxProgress) * 100f).toInt())
                        }
                    }
                    OfflineVideo.STATUS_MOVING -> context.getString(R.string.download_moving, ((item.progress.toFloat() / item.maxProgress) * 100f).toInt())
                    OfflineVideo.STATUS_DELETING -> context.getString(R.string.download_deleting, ((item.progress.toFloat() / item.maxProgress) * 100f).toInt())
                    OfflineVideo.STATUS_CONVERTING -> context.getString(R.string.download_converting, ((item.progress.toFloat() / item.maxProgress) * 100f).toInt())
                    OfflineVideo.STATUS_QUEUED -> context.getString(R.string.download_queued)
                    OfflineVideo.STATUS_WAITING_FOR_NETWORK -> context.getString(R.string.download_blocked)
                    OfflineVideo.STATUS_WAITING_FOR_WIFI -> context.getString(R.string.download_blocked_wifi)
                    OfflineVideo.STATUS_WAITING_FOR_STREAM -> context.getString(R.string.download_waiting_for_stream)
                    OfflineVideo.STATUS_FAILED -> context.getString(R.string.download_failed)
                    OfflineVideo.STATUS_VOD_RESTRICTED -> context.getString(R.string.vod_access_restricted)
                    OfflineVideo.STATUS_VOD_UNAVAILABLE -> context.getString(R.string.vod_unavailable)
                    OfflineVideo.STATUS_VOD_OFFLINE -> context.getString(R.string.vod_offline)
                    else -> context.getString(R.string.download_pending)
                }
                if (item.downloadChat && itemStatus == OfflineVideo.STATUS_DOWNLOADING && progress != null && !item.live) {
                    chatDownloadProgress.visibility = View.VISIBLE
                    chatDownloadProgress.text = context.getString(R.string.chat_downloading_progress, min(((progress.chatProgress.toFloat() / progress.maxChatProgress) * 100f).toInt(), 100))
                } else {
                    chatDownloadProgress.visibility = View.GONE
                }
                status.visibility = View.VISIBLE
            }
            if (selection.active) {
                options.isClickable = false
                (root.getTag(R.id.saved_selection_card) as? SavedSelectionCard)?.bind(selection, item.id.toString(), canSelect(item))
                if (!canSelect(item) && item.id.toString() in selection.selectedIds) root.post {
                    if (selection.active && !canSelect(item)) selection.unselect(item.id.toString())
                }
            }
        }
    }

    inner class PagingViewHolder(
        private val binding: FragmentDownloadsListItemBinding,
        private val fragment: Fragment,
    ) : RecyclerView.ViewHolder(binding.root) {
        private val selectionCard = SavedSelectionCard(binding.root).also { binding.root.setTag(R.id.saved_selection_card, it) }

        fun bindStatus(item: OfflineVideo) {
            val downloads = if (item.live) activeStreamDownloads else activeVideoDownloads
            updateStatus(binding, binding.root.context, item, downloads?.find { it.id == item.id })
        }

        fun bindSelection(item: OfflineVideo?) {
            if (item != null) selectionCard.bind(selection, item.id.toString(), canSelect(item))
        }

        fun bind(item: OfflineVideo?) {
            selectionCard.prepareForBind()
            with(binding) {
                if (item != null) {
                    val context = fragment.requireContext()
                    val channelListener: (View) -> Unit = {
                        fragment.findNavController().navigate(
                            ChannelPagerFragmentDirections.actionGlobalChannelPagerFragment(
                                channelId = item.channelId,
                                channelLogin = item.channelLogin,
                                channelName = item.channelName,
                                channelImage = item.channelLogo,
                                updateLocal = true
                            )
                        )
                    }
                    val gameListener: (View) -> Unit = {
                                fragment.findNavController().navigate(GamePagerFragmentDirections.actionGlobalGamePagerFragment(
                                    gameId = item.gameId,
                                    gameSlug = item.gameSlug,
                                    gameName = item.gameName
                                ))
                    }
                    val videoDuration = item.duration
                    val position = item.lastWatchPosition
                    val startFromBeginning = position != null && videoDuration != null && videoDuration > 0 && position >= videoDuration
                    root.setOnClickListener {
                        if (selection.click(item.id.toString(), canSelect(item))) return@setOnClickListener
                        if (item.hasUnverifiedVodPartial() && item.status != OfflineVideo.STATUS_DOWNLOADED) {
                            MaterialAlertDialogBuilder(context)
                                .setTitle(R.string.vod_cannot_resume)
                                .setMessage(R.string.vod_legacy_partial)
                                .setPositiveButton(android.R.string.ok, null)
                                .show()
                        } else if (item.hasDownloadFailure()) {
                            resumeDownload(item)
                        } else {
                            (fragment.activity as MainActivity).startOfflineVideo(
                                item,
                                if (startFromBeginning) 0 else null,
                            )
                        }
                    }
                    root.setOnLongClickListener {
                        if (!selection.click(item.id.toString(), canSelect(item))) deleteVideo(item)
                        true
                    }
                    if (item.thumbnail?.toUri()?.scheme == ContentResolver.SCHEME_CONTENT) {
                        Glide.with(fragment)
                            .load(item.thumbnail)
                            .diskCacheStrategy(DiskCacheStrategy.NONE)
                            .placeholder(R.drawable.bg_thumbnail_placeholder)
                            .error(R.drawable.ic_thumbnail_error)
                            .transition(DrawableTransitionOptions.withCrossFade())
                            .into(thumbnail)
                    } else {
                        fragment.requireContext().imageLoader.enqueue(
                            ImageRequest.Builder(fragment.requireContext()).apply {
                                data(item.thumbnail)
                                diskCachePolicy(CachePolicy.DISABLED)
                                crossfade(true)
                                target(thumbnail)
                                thumbnailState()
                            }.build()
                        )
                    }
                    val uploadDate = item.uploadDate
                    if (uploadDate != null) {
                        date.visibility = View.VISIBLE
                        date.text = context.getString(R.string.uploaded_date, TwitchApiHelper.formatDate(context, uploadDate))
                    } else {
                        date.visibility = View.GONE
                    }
                    val downloadedAt = item.downloadDate
                    if (downloadedAt != null) {
                        downloadDate.visibility = View.VISIBLE
                        downloadDate.text = context.getString(R.string.downloaded_date, TwitchApiHelper.formatDate(context, downloadedAt))
                    } else {
                        downloadDate.visibility = View.GONE
                    }
                    if (item.type != null) {
                        val text = TwitchApiHelper.getType(context, item.type)
                        if (text != null) {
                            type.visibility = View.VISIBLE
                            type.text = text
                        } else {
                            type.visibility = View.GONE
                        }
                    } else {
                        type.visibility = View.GONE
                    }
                    if (item.channelLogo != null) {
                        userImage.visibility = View.VISIBLE
                        userImage.contentDescription = item.channelName?.let {
                            context.getString(R.string.player_open_channel, it)
                        }
                        fragment.requireContext().imageLoader.enqueue(
                            ImageRequest.Builder(fragment.requireContext()).apply {
                                data(item.channelLogo)
                                diskCachePolicy(CachePolicy.ENABLED)
                                if (context.prefs().getBoolean(C.UI_ROUND_USER_IMAGE, true)) {
                                    transformations(CircleCropTransformation())
                                }
                                crossfade(true)
                                target(userImage)
                            }.build()
                        )
                        userImage.setOnClickListener(channelListener)
                    } else {
                        userImage.visibility = View.GONE
                        userImage.contentDescription = null
                    }
                    if (item.channelName != null) {
                        username.visibility = View.VISIBLE
                        username.text = if (item.channelLogin != null && !item.channelLogin.equals(item.channelName, true)) {
                            when (context.prefs().getString(C.UI_NAME_DISPLAY, "0")) {
                                "0" -> "${item.channelName}(${item.channelLogin})"
                                "1" -> item.channelName
                                else -> item.channelLogin
                            }
                        } else {
                            item.channelName
                        }
                        username.setOnClickListener(channelListener)
                    } else {
                        username.visibility = View.GONE
                    }
                    val name = item.name
                    if (name != null) {
                        title.visibility = View.VISIBLE
                        title.text = name.trim()
                    } else {
                        title.visibility = View.GONE
                    }
                    if (item.gameName != null) {
                        gameName.visibility = View.VISIBLE
                        gameName.text = item.gameName
                        gameName.setOnClickListener(gameListener)
                    } else {
                        gameName.visibility = View.GONE
                    }
                    if (videoDuration != null) {
                        duration.visibility = View.VISIBLE
                        duration.text = DateUtils.formatElapsedTime(videoDuration / 1000L)
                        val startPosition = item.sourceStartPosition
                        if (startPosition != null) {
                            sourceStart.visibility = View.VISIBLE
                            sourceStart.text = context.getString(R.string.source_vod_start, DateUtils.formatElapsedTime(startPosition / 1000L))
                            sourceEnd.visibility = View.VISIBLE
                            sourceEnd.text = context.getString(R.string.source_vod_end, DateUtils.formatElapsedTime((startPosition + videoDuration) / 1000L))
                        } else {
                            sourceStart.visibility = View.GONE
                            sourceEnd.visibility = View.GONE
                        }
                        if (context.prefs().getBoolean(C.PLAYER_USE_VIDEO_POSITIONS, true) && position != null && videoDuration > 0L) {
                            progressBar.progress = ((position.toFloat() / videoDuration) * 100).toInt()
                            progressBar.visibility = View.VISIBLE
                        } else {
                            progressBar.visibility = View.GONE
                        }
                    } else {
                        duration.visibility = View.GONE
                        sourceStart.visibility = View.GONE
                        sourceEnd.visibility = View.GONE
                        progressBar.visibility = View.GONE
                    }
                    bindStatus(item)
                }
            }
        }
    }
}
