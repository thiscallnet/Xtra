package com.github.andreyasadchy.xtra.ui.chat.v2.ui

import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.DiffUtil
import com.github.andreyasadchy.xtra.ui.chat.ChatStripes
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.ChatAssetRepository
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatEmoteInteraction
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatGifInteraction
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessageId
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatRowUiModel

class ChatTimelineAdapter(
    private val assets: ChatAssetRepository,
    private var textSizeSp: Float,
    private var animateGifs: Boolean,
    private val onMessageLongClick: ((ChatMessageId) -> Unit)? = null,
    private val onEmoteClick: ((ChatEmoteInteraction) -> Unit)? = null,
    private val onGifClick: ((ChatGifInteraction) -> Unit)? = null,
    private val onReplyClick: ((ChatMessageId) -> Unit)? = null,
    private val onMessageClick: ((ChatMessageId) -> Unit)? = null,
    private val onEmoteLongClick: ((ChatEmoteInteraction) -> Unit)? = null,
    private val onEmoteMessageClick: ((ChatMessageId) -> Unit)? = null,
    private val onEmoteMessageLongClick: ((ChatMessageId) -> Unit)? = null,
    private val messageTextColor: Int? = null,
    private val useGesturePreferences: Boolean = false,
    private val swipeReplyAction: ((ChatMessageId) -> (() -> Unit)?)? = null,
    private var edgePaddingDp: Int? = null,
    private var lineHeightPx: Int = 0,
    private val timelineSurface: Int? = null,
) : RecyclerView.Adapter<ChatTimelineAdapter.Holder>() {
    private val rows = ArrayDeque<ChatRowUiModel>()
    internal var stripes: ChatStripes? = null
    var renderingActive = true
    internal val spriteFrames = if (android.os.Build.VERSION.SDK_INT >= 31) SharedSpriteFrames() else null
    private var replayPaused = false
    internal val animationsEnabled get() = animateGifs && !replayPaused

    // Keep bound content, image observers and scroll anchors. Cached holders also
    // pick up the latest state on attachment, even when RecyclerView skips binding.
    internal fun setReplayAnimationsPaused(list: RecyclerView, paused: Boolean) {
        if (replayPaused == paused) return
        replayPaused = paused
        for (index in 0 until list.childCount) {
            (list.getChildAt(index) as? ChatMessageTextView)?.setAnimateGifs(animationsEnabled)
        }
    }

    val currentList: List<ChatRowUiModel>
        get() = rows

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        // Keep roughly one screen of measured rows for scroll reversals. Detached views
        // stop animations and release their asset observers until reattached.
        recyclerView.setItemViewCacheSize(28)
    }

    override fun onViewAttachedToWindow(holder: Holder) {
        holder.view.setAnimateGifs(animationsEnabled)
        holder.view.setRenderingActive(renderingActive)
    }

    override fun getItemCount(): Int = rows.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder = Holder(
        ChatMessageTextView(parent.context, assets).also {
            it.sharedSpriteFrames = spriteFrames
            it.timelineSurface = timelineSurface
            it.useGesturePreferences = useGesturePreferences
            it.swipeReplyAction = swipeReplyAction
            edgePaddingDp?.let(it::setEdgePaddingDp)
            it.setMessageTextSizeSp(textSizeSp)
            it.setAnimateGifs(animationsEnabled)
            it.setInteractionCallbacks(
                onMessageLongClick = onMessageLongClick,
                onEmoteClick = onEmoteClick,
                onGifClick = onGifClick,
                onEmoteLongClick = onEmoteLongClick,
                onEmoteMessageClick = onEmoteMessageClick,
                onEmoteMessageLongClick = onEmoteMessageLongClick,
            )
            it.setMessageClickCallback(onMessageClick)
            it.setReplyClickCallback(onReplyClick)
            messageTextColor?.let(it::setTextColor)
            it.layoutParams = ViewGroup.LayoutParams(-1, -2)
        },
    )
    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.view.setRenderingActive(renderingActive)
        edgePaddingDp?.let(holder.view::setEdgePaddingDp)
        messageTextColor
            ?.takeIf { it != holder.view.currentTextColor }
            ?.let(holder.view::setTextColor)
        holder.view.alternatingRows = stripes?.attached == true
        holder.view.timelineLineHeightPx = lineHeightPx
        holder.view.setMessageTextSizeSp(textSizeSp)
        holder.view.setAnimateGifs(animationsEnabled)
        holder.bind(rows[position])
    }

    internal fun replaceRow(position: Int, row: ChatRowUiModel) {
        check(rows[position].id == row.id)
        rows[position] = row
        notifyItemChanged(position)
    }

    /** Replaces the complete snapshot for reconciliation and presentation-wide updates. */
    fun replaceAll(newRows: List<ChatRowUiModel>, commitCallback: (() -> Unit)? = null) {
        val nextRows = newRows.toList()
        val changes = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = rows.size
            override fun getNewListSize() = nextRows.size
            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int) =
                rows[oldItemPosition].id == nextRows[newItemPosition].id
            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int) =
                rows[oldItemPosition] == nextRows[newItemPosition]
        }, false)
        rows.clear()
        rows.addAll(nextRows)
        changes.dispatchUpdatesTo(this)
        commitCallback?.invoke()
    }

    /**
     * Applies a stable head eviction followed by a tail append. The complete new snapshot is
     * used for validation, but only the known changed ranges are sent to RecyclerView.
     */
    fun append(
        newRows: List<ChatRowUiModel>,
        evictedHeadCount: Int,
        appendedCount: Int,
    ): Boolean {
        if (evictedHeadCount < 0 || appendedCount < 0 || appendedCount > newRows.size) return false
        val retainedCount = newRows.size - appendedCount
        if (rows.size != retainedCount + evictedHeadCount || evictedHeadCount > rows.size) return false
        for (index in 0 until retainedCount) {
            if (rows[index + evictedHeadCount] != newRows[index]) return false
        }

        return appendDelta(newRows.subList(retainedCount, newRows.size), evictedHeadCount, newRows.size)
    }

    /** Applies a known tail append without validating or traversing the retained rows. */
    fun appendDelta(
        appendedRows: List<ChatRowUiModel>,
        evictedHeadCount: Int,
        expectedSize: Int,
    ): Boolean {
        if (evictedHeadCount < 0 || evictedHeadCount > rows.size) return false
        if (rows.size - evictedHeadCount + appendedRows.size != expectedSize) return false

        if (evictedHeadCount > 0) {
            repeat(evictedHeadCount) { rows.removeFirst() }
            notifyItemRangeRemoved(0, evictedHeadCount)
        }
        if (appendedRows.isNotEmpty()) {
            val insertionPosition = rows.size
            rows.addAll(appendedRows)
            notifyItemRangeInserted(insertionPosition, appendedRows.size)
        }
        return true
    }

    /** Clears the adapter synchronously when its RecyclerView is being detached. */
    fun clear() {
        if (rows.isEmpty()) return
        val oldSize = rows.size
        rows.clear()
        notifyItemRangeRemoved(0, oldSize)
    }

    fun dispose() {
        clear()
    }

    /** Publish one range change even when a style update touches several fields. */
    internal fun updateStyle(
        sizeSp: Float = textSizeSp,
        gifs: Boolean = animateGifs,
        paddingDp: Int? = edgePaddingDp,
        heightPx: Int = lineHeightPx,
    ) {
        if (textSizeSp == sizeSp && animateGifs == gifs && edgePaddingDp == paddingDp && heightPx == lineHeightPx) return
        lineHeightPx = heightPx
        textSizeSp = sizeSp
        animateGifs = gifs
        edgePaddingDp = paddingDp
        if (itemCount > 0) notifyItemRangeChanged(0, itemCount)
    }

    fun setAnimateGifs(value: Boolean) = updateStyle(gifs = value)

    override fun onViewRecycled(holder: Holder) {
        holder.view.recycle()
        super.onViewRecycled(holder)
    }

    class Holder(val view: ChatMessageTextView) : RecyclerView.ViewHolder(view) {
        fun bind(row: ChatRowUiModel) = view.bind(row)
    }

}
