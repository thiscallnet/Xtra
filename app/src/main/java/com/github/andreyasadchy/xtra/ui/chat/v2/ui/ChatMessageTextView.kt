package com.github.andreyasadchy.xtra.ui.chat.v2.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Animatable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.TextUtils
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.text.style.URLSpan
import android.text.style.CharacterStyle
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.RelativeSizeSpan
import android.text.style.ReplacementSpan
import android.text.style.StyleSpan
import android.text.style.StrikethroughSpan
import android.text.util.Linkify
import com.github.andreyasadchy.xtra.ui.chat.openClipInApp
import android.text.format.DateUtils
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.os.Handler
import android.os.Looper
import android.os.Trace
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.TextView
import android.util.TypedValue
import android.util.AttributeSet
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.appcompat.widget.AppCompatTextView
import com.github.andreyasadchy.xtra.ui.chat.ChatEmotePopoutMode
import com.github.andreyasadchy.xtra.ui.chat.ChatProfilePopoutGesture
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.BuildConfig
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.AtlasSprite
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.ChatAssetRepository
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.ChatAssetState
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.ChatImageHandle
import com.github.andreyasadchy.xtra.util.ChatRenderDiagnostics
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetKey
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetDimensionsResolver
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetSpec
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.FfzEffects
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatEmoteInteraction
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatGifInteraction
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessageId
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatPiece
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatRowUiModel
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatRowBackground
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.chatEventSurface
import com.github.andreyasadchy.xtra.ui.chat.v2.preview.ChatClipPreviewLink
import com.github.andreyasadchy.xtra.ui.chat.v2.preview.ChatClipPreview
import com.github.andreyasadchy.xtra.ui.chat.v2.preview.ChatClipPreviewRepository
import com.github.andreyasadchy.xtra.ui.chat.chatEdgePaddingDp
import com.github.andreyasadchy.xtra.ui.chat.v2.preview.ChatClipPreviewState
import com.github.andreyasadchy.xtra.ui.chat.v2.preview.formatClipDuration
import com.github.andreyasadchy.xtra.ui.chat.v2.preview.parseClipTimestamp
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatNamePaint
import com.github.andreyasadchy.xtra.ui.view.CenteredImageSpan
import java.util.Collections
import java.util.IdentityHashMap
import java.util.WeakHashMap
import kotlin.math.min
import kotlin.math.roundToInt

private const val REPLY_TEXT_SCALE = 0.9f
private const val REPLY_ICON_SIZE_DP = 15
private const val CUSTOM_BACKGROUND_ROW_ALPHA = 0x80
private const val INLINE_OBJECT_CHAR = '\uFFFC'

private data class ChatRowBindAssets(
    val assetKeys: Set<ChatAssetKey>,
    val animatedPieceAssetKeys: Set<ChatAssetKey>,
    val initialAssetSpecs: Set<ChatAssetSpec>,
    val geometryChangingCompositionKeys: Set<String>,
    val initialDirectAssetKeys: Set<ChatAssetKey>,
)

private val noRowAssets = ChatRowBindAssets(emptySet(), emptySet(), emptySet(), emptySet(), emptySet())

open class ChatMessageTextView private constructor(
    context: Context,
    private val assets: ChatAssetRepository,
    private val clipPreviews: ChatClipPreviewRepository?,
    attrs: AttributeSet?,
    private val displayOnly: Boolean = false,
) : AppCompatTextView(context, attrs) {
    constructor(context: Context, assets: ChatAssetRepository, displayOnly: Boolean = false) : this(
        context,
        assets,
        (context.applicationContext as? XtraApp)?.xtraModule?.chatClipPreviewRepository,
        null,
        displayOnly,
    )

    constructor(context: Context, assets: ChatAssetRepository, clipPreviews: ChatClipPreviewRepository?) : this(
        context,
        assets,
        clipPreviews,
        null,
    )

    constructor(context: Context, attrs: AttributeSet?) : this(
        context,
        (context.applicationContext as? XtraApp)?.xtraModule?.chatAssetRepository
            ?: error("ChatMessageTextView requires an Xtra application context"),
        (context.applicationContext as? XtraApp)?.xtraModule?.chatClipPreviewRepository,
        attrs,
    )

    // The renderer supplies the resolved style so PiP can force edge-to-edge rows.
    // Until the first style update, keep the saved preference as the default.
    private var edgePaddingDpOverride: Int? = null

    private fun edgePaddingPx(): Int =
        ((edgePaddingDpOverride ?: chatEdgePaddingDp(context)) * resources.displayMetrics.density).roundToInt()

    fun setEdgePaddingDp(value: Int) {
        edgePaddingDpOverride = value
    }

    private var boundEdgePaddingPx = -1
    private val layoutPaddingStart = paddingStart
    private val layoutPaddingEnd = paddingEnd
    private var initialPaddingStart = layoutPaddingStart + edgePaddingPx()
    private val initialPaddingTop = paddingTop
    private var initialPaddingEnd = layoutPaddingEnd + edgePaddingPx()
    private val initialPaddingBottom = paddingBottom
    private var keys = emptySet<ChatAssetKey>()
    private class RowDrawable(val handle: ChatImageHandle, val drawable: Drawable) {
        var drawnIn = -1L
    }

    private val drawables = HashMap<ChatAssetKey, RowDrawable>()
    private var animationPeers: IdentityHashMap<Drawable, MutableSet<ChatMessageTextView>>? = null
    private val assetObservers = HashMap<ChatAssetKey, ChatObserverRegistration>()
    private val stagedAssetObservers = HashMap<ChatAssetKey, ChatObserverRegistration>()
    private val clipMetadataObservers = HashMap<String, ChatObserverRegistration>()
    private val clipThumbnailObservers = HashMap<ChatAssetKey, ChatObserverRegistration>()
    private val visualRefreshes = ChatVisualRefreshCoalescer(
        scheduleFrame = { runnable -> postOnAnimation(runnable) },
        currentGeneration = { externalBindGeneration },
        onRefresh = ::applyVisualRefresh,
        onCoalesced = ChatRenderDiagnostics::recordAssetCallbackCoalesced,
        onStale = ChatRenderDiagnostics::recordStaleCallbackDiscarded,
    )
    private var renderingActive = true
    private var animateGifs = true
    private var windowAttached = false
    private var aggregatedVisible = false
    private var animatedPieceAssetKeys = emptySet<ChatAssetKey>()
    private var animatedAssetKeys = emptySet<ChatAssetKey>()
    private var boundMessageId: ChatMessageId? = null
    private var longPressConsumed = false
    internal var swipeReplyAction: ((ChatMessageId) -> (() -> Unit)?)? = null
    private var replyOffset = 0f
    private var draggingReply = false
    private val replyThreshold = 56f * resources.displayMetrics.density
    private val replyIcon by lazy { context.getDrawable(R.drawable.ic_chat_reply)!!.mutate() }
    private var touchDownX = 0f
    private var touchDownY = 0f
    /** True while TextView is dispatching a pointer gesture that belongs to a span. */
    private var touchStartedOnClickableSpan = false
    private var touchStartedOnEmote: ChatEmoteInteraction? = null
    private var longPressRunnable: Runnable? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var onMessageLongClick: ((ChatMessageId) -> Unit)? = null
    private var onMessageClick: ((ChatMessageId) -> Unit)? = null
    private var onReplyClick: ((ChatMessageId) -> Unit)? = null
    private var onEmoteClick: ((ChatEmoteInteraction) -> Unit)? = null
    private var onEmoteLongClick: ((ChatEmoteInteraction) -> Unit)? = null
    private var onEmoteMessageClick: ((ChatMessageId) -> Unit)? = null
    private var onEmoteMessageLongClick: ((ChatMessageId) -> Unit)? = null
    private var onGifClick: ((ChatGifInteraction) -> Unit)? = null
    private var onClipPreviewClick: ((String) -> Unit)? = null
    internal val canStripe: Boolean
        get() = boundRow?.backgroundStyle == ChatRowBackground.NORMAL && boundRow?.eventPresentation == null
    // The full timeline paints its surface once underneath the list. Other
    // consumers (cards, previews and independent rows) still need their own fill.
    internal var timelineSurface: Int? = null

    private fun normalRowColor(color: Int): Int =
        if (alternatingRows || (Color.alpha(color) == 255 && color == timelineSurface)) Color.TRANSPARENT else color

    internal var alternatingRows = false
        set(value) {
            if (field == value) return
            field = value
            if (canStripe) {
                restoreInteractionBackground()
                setBackgroundColor(normalRowColor(boundRow!!.background))
                if (interactionSelected) applyInteractionSelectionBackground()
            }
        }
    private var boundRow: ChatRowUiModel? = null
    internal var interactionSelectionColor: Int? = null
    private var interactionSelected = false
    private var interactionBaseBackground: Drawable? = null
    private var hasInteractionBaseBackground = false
    internal var timelineLineHeightPx = 0
    private var boundLineHeightPx = 0
    private var boundTextSizePx = Float.NaN
    private var bindingRow = false
    /** Live timelines resolve the saved gesture policy at DOWN; interaction dialogs keep their own callbacks. */
    var useGesturePreferences = false
    private var profileGesture = ChatProfilePopoutGesture.TAP
    private var emoteMode = ChatEmotePopoutMode.EMOTE_DETAILS
    private var touchSpan: ClickableSpan? = null
    private var touchActive = false
    private var touchMoved = false
    private var clipPreviewSlugs = emptySet<String>()
    private var clipPreviewAssetKeys = emptySet<ChatAssetKey>()
    private var stagedRow: ChatRowUiModel? = null
    private var stagedBindAssets: ChatRowBindAssets? = null
    private var stagedBindGeneration = 0L
    private var stagedObservedAssetKeys = emptySet<ChatAssetKey>()
    private var externalBindGeneration = 0L
    private val reboundDimensionKeys = HashSet<ChatAssetKey>()
    private var initialAssetSpecs = emptySet<ChatAssetSpec>()
    private var geometryChangingCompositionKeys = emptySet<String>()
    private var initialDirectAssetKeys = emptySet<ChatAssetKey>()
    private val latchedFailedCompositionKeys = HashSet<String>()
    private val latchedFailedDirectKeys = HashSet<ChatAssetKey>()
    private val latchedFailedClipMetadataSlugs = HashSet<String>()
    private val assetFallbackPaint = TextPaint()
    private val clipFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clipAccentPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clipTitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val clipSecondaryPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val clipCardRect = RectF()
    private val clipAccentRect = RectF()
    private var clipDrawCards = emptyList<ClipDrawCard>()
    private var clipDrawCacheWidth = -1
    private var clipDrawCacheTimeBucket = Long.MIN_VALUE
    private var clipRelativeTimeRefresh: Runnable? = null

    fun setInteractionCallbacks(
        onMessageLongClick: ((ChatMessageId) -> Unit)?,
        onEmoteClick: ((ChatEmoteInteraction) -> Unit)?,
        onEmoteLongClick: ((ChatEmoteInteraction) -> Unit)? = null,
        onEmoteMessageClick: ((ChatMessageId) -> Unit)? = null,
        onEmoteMessageLongClick: ((ChatMessageId) -> Unit)? = null,
        onGifClick: ((ChatGifInteraction) -> Unit)? = null,
    ) {
        this.onMessageLongClick = onMessageLongClick
        this.onEmoteClick = onEmoteClick
        this.onEmoteLongClick = onEmoteLongClick
        this.onEmoteMessageClick = onEmoteMessageClick
        this.onEmoteMessageLongClick = onEmoteMessageLongClick
        this.onGifClick = onGifClick
    }

    fun setMessageClickCallback(callback: ((ChatMessageId) -> Unit)?) {
        onMessageClick = callback
        isClickable = onMessageClick != null
    }

    fun setReplyClickCallback(callback: ((ChatMessageId) -> Unit)?) {
        onReplyClick = callback
    }

    fun setClipPreviewClickCallback(callback: ((String) -> Unit)?) {
        onClipPreviewClick = callback
    }

    fun setMessageTextSizeSp(value: Float) {
        val sizePx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)
        if (textSize == sizePx) return
        setTextSize(TypedValue.COMPLEX_UNIT_SP, value)
        invalidateClipDrawCache()
    }

    fun setAnimateGifs(value: Boolean) {
        if (animateGifs == value) return
        animateGifs = value
        updateDrawableAnimations()
        invalidate()
    }

    fun setInteractionSelected(selected: Boolean) {
        interactionSelected = selected
        if (selected) {
            applyInteractionSelectionBackground()
        } else {
            restoreInteractionBackground()
        }
    }

    fun bind(row: ChatRowUiModel) {
        if (boundRow === row && stagedRow == null && boundTextSizePx == textSize &&
            boundLineHeightPx == timelineLineHeightPx && boundEdgePaddingPx == edgePaddingPx()
        ) return
        externalBindGeneration++
        reboundDimensionKeys.clear()
        clearStagedRow()
        bindInternal(row, stagePendingCandidate = true)
    }

    private fun bindInternal(row: ChatRowUiModel, stagePendingCandidate: Boolean) {
        bindingRow = true
        if (BuildConfig.PERF_DIAGNOSTICS) {
            ChatRenderDiagnostics.recordBind()
            Trace.beginSection("Xtra.ChatV2.bind")
        }
        try {
            val bindAssets = collectRowBindAssets(row)
            if (stagePendingCandidate && shouldStageRow(row, bindAssets)) stageRow(row, bindAssets)
            else bindRow(row, bindAssets)
        } finally {
            if (BuildConfig.PERF_DIAGNOSTICS) Trace.endSection()
            bindingRow = false
        }
    }

    private fun shouldStageRow(row: ChatRowUiModel, bindAssets: ChatRowBindAssets): Boolean =
        boundMessageId == row.id &&
            hasPendingAssets(bindAssets)

    private fun stageRow(row: ChatRowUiModel, bindAssets: ChatRowBindAssets) {
        val nextKeys = bindAssets.observedKeys()
        val previousObservedKeys = stagedObservedAssetKeys
        previousObservedKeys
            .filterNot(nextKeys::contains)
            .filterNot(keys::contains)
            .forEach(::removeStagedAssetObserver)

        stagedRow = row
        stagedBindAssets = bindAssets
        stagedBindGeneration = externalBindGeneration
        stagedObservedAssetKeys = nextKeys - keys
        stagedObservedAssetKeys
            .filter(previousObservedKeys::contains)
            .forEach { stagedAssetObservers[it]?.rebind(externalBindGeneration) }
        stagedObservedAssetKeys
            .filterNot(previousObservedKeys::contains)
            .forEach(::observeStagedAsset)
        maybeApplyStagedRow()
    }

    private fun maybeApplyStagedRow(): Boolean {
        val row = stagedRow ?: return false
        if (stagedBindGeneration != externalBindGeneration) {
            clearStagedRow()
            return false
        }
        val bindAssets = stagedBindAssets ?: collectRowBindAssets(row)
        if (hasPendingAssets(bindAssets)) return false
        // Transfer observation before dropping the staged listeners. Otherwise the last
        // observer leaving can cancel a queued animation or evict its decoded handle.
        bindRow(row, bindAssets)
        clearStagedRow()
        return true
    }

    private fun clearStagedRow() {
        stagedObservedAssetKeys.forEach(::removeStagedAssetObserver)
        stagedRow = null
        stagedBindAssets = null
        stagedBindGeneration = 0L
        stagedObservedAssetKeys = emptySet()
    }

    private fun bindRow(row: ChatRowUiModel, bindAssets: ChatRowBindAssets) {
        restoreInteractionBackground()
        invalidateClipDrawCache()
        val sameMessage = boundMessageId == row.id
        if (!sameMessage) {
            cancelTouchGesture()
            latchedFailedCompositionKeys.clear()
            latchedFailedDirectKeys.clear()
            latchedFailedClipMetadataSlugs.clear()
        }
        alpha = 1f
        boundRow = row
        boundTextSizePx = textSize
        boundLineHeightPx = timelineLineHeightPx
        boundMessageId = row.id
        isLongClickable = onMessageLongClick != null || onEmoteLongClick != null || onEmoteMessageLongClick != null
        val oldKeys = keys
        val oldClipPreviewSlugs = clipPreviewSlugs
        // A decoded dimension or style refresh rebuilds the spans. Keep unchanged
        // animations in phase, but never carry a preview, changed handle or removed
        // composition across the bind.
        if (drawables.isNotEmpty()) {
            val sameAssets = sameMessage && initialAssetSpecs == bindAssets.initialAssetSpecs
            drawables.entries.removeAll { (key, entry) ->
                val keep = sameAssets && key in bindAssets.animatedPieceAssetKeys &&
                    key in animatedPieceAssetKeys && (assets.peek(key) as? ChatAssetState.Ready)?.image === entry.handle
                if (!keep) entry.drawable.disconnectAndStopIfNeeded()
                !keep
            }
        }
        val newKeys = bindAssets.observedKeys()
        oldKeys.forEach { if (it !in newKeys) removeAssetObserver(it) }
        keys = newKeys
        newKeys.forEach {
            if (it in oldKeys) {
                republishCachedAssetDimensions(it)
                assetObservers[it]?.rebind(externalBindGeneration)
            } else observeAsset(it)
        }
        animatedPieceAssetKeys = bindAssets.animatedPieceAssetKeys
        animatedAssetKeys = animatedPieceAssetKeys
        initialAssetSpecs = bindAssets.initialAssetSpecs
        geometryChangingCompositionKeys = bindAssets.geometryChangingCompositionKeys
        initialDirectAssetKeys = bindAssets.initialDirectAssetKeys
        if (row.clipPreviews.isNotEmpty() || oldClipPreviewSlugs.isNotEmpty()) {
            val next = row.clipPreviews.mapTo(linkedSetOf()) { it.slug }
            clipPreviewSlugs = next
            oldClipPreviewSlugs.forEach { if (it !in next) removeClipMetadataObserver(it) }
            next.forEach {
                if (it in oldClipPreviewSlugs) clipMetadataObservers[it]?.rebind(externalBindGeneration)
                else observeClipMetadata(it)
            }
            refreshClipPreviewAssets()
        }
        latchTerminalAssetFailures()
        val edgePadding = edgePaddingPx()
        boundEdgePaddingPx = edgePadding
        initialPaddingStart = layoutPaddingStart + edgePadding
        initialPaddingEnd = layoutPaddingEnd + edgePadding
        val event = row.eventPresentation
        val edgeColor = event?.leadingEdgeColor
        val verticalInset = if (edgeColor != null) (4 * resources.displayMetrics.density).roundToInt() else 0
        if (event != null) {
            val usesCustomBackground = row.background == Color.TRANSPARENT
            val baseColor = row.background.takeIf { it != 0 } ?:
                com.google.android.material.color.MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurface)
            val surface = chatEventSurface(
                baseColor,
                com.google.android.material.color.MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface),
            )
            val surfaceColor = if (usesCustomBackground) {
                ColorUtils.setAlphaComponent(surface, CUSTOM_BACKGROUND_ROW_ALPHA)
            } else {
                surface
            }
            if (edgeColor == null) {
                setBackgroundColor(surfaceColor)
            } else {
                val density = resources.displayMetrics.density
                initialPaddingStart = maxOf(initialPaddingStart, (10 * density).roundToInt())
                background = LayerDrawable(arrayOf(ColorDrawable(surfaceColor), ColorDrawable(edgeColor))).apply {
                    setLayerWidth(1, (3 * density).roundToInt())
                    setLayerGravity(1, Gravity.START or Gravity.FILL_VERTICAL)
                    setLayerInset(1, 0, verticalInset / 2, 0, verticalInset / 2)
                }
            }
        } else {
            when (row.backgroundStyle) {
                ChatRowBackground.NORMAL -> setBackgroundColor(normalRowColor(row.background))
                ChatRowBackground.PERSONAL_HIGHLIGHT,
                ChatRowBackground.EVENT,
                -> setBackgroundColor(row.background)
                ChatRowBackground.FIRST_CHATTER_TINT -> setBackgroundColor(
                    chatRowBackgroundColor(
                        com.google.android.material.color.MaterialColors.getColor(this, R.attr.chatMessageFirstColor),
                        row,
                    ),
                )
                ChatRowBackground.REWARD -> setBackgroundColor(
                    chatRowBackgroundColor(
                        com.google.android.material.color.MaterialColors.getColor(this, R.attr.chatMessageRewardColor),
                        row,
                    ),
                )
                ChatRowBackground.NOTICE -> setBackgroundColor(
                    chatRowBackgroundColor(
                        com.google.android.material.color.MaterialColors.getColor(this, R.attr.chatMessageNoticeColor),
                        row,
                    ),
                )
            }
        }
        setPaddingRelative(initialPaddingStart, initialPaddingTop + verticalInset, initialPaddingEnd, initialPaddingBottom + verticalInset)
        gravity = Gravity.TOP or Gravity.START
        movementMethod = LinkMovementMethod.getInstance()
        linksClickable = true
        highlightColor = Color.TRANSPARENT
        val output = SpannableStringBuilder()
        row.timestampText?.let { timestamp ->
            output.append(timestamp).append(' ')
            output.setSpan(
                ForegroundColorSpan(row.timestampColor),
                0,
                timestamp.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        var moderationStart: Int? = null
        var moderationEnd: Int? = null
        row.pieces.forEachIndexed { index, piece ->
            val pieceStart = output.length
            when (piece) {
                is ChatPiece.Text -> appendStyled(output, piece.value, piece.color, piece.bold, piece.italic)
                is ChatPiece.Reply -> appendReply(output, piece, row.timestampText)
                is ChatPiece.Username -> appendUsername(output, piece)
                is ChatPiece.Source -> appendStyled(output, "[${piece.value}] ", piece.color)
                is ChatPiece.Icon -> appendIcon(output, piece)
                is ChatPiece.Mention -> appendStyled(output, piece.value, null)
                is ChatPiece.Badge -> {
                    if (row.pieces.getOrNull(index - 1) is ChatPiece.Badge) {
                        val gapStart = output.length
                        output.append('�')
                        output.setSpan(
                            BadgeGapSpan((2f * resources.displayMetrics.density).roundToInt()),
                            gapStart,
                            output.length,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                        )
                    }
                    appendAsset(
                        output,
                        piece.asset,
                        fallback = "",
                        fallbackMode = ChatAssetFallbackMode.NONE,
                        interaction = piece.interaction,
                    )
                }
                is ChatPiece.RewardIcon -> appendAsset(
                    output,
                    piece.asset,
                    piece.fallback,
                    fallbackMode = ChatAssetFallbackMode.NONE,
                )
                is ChatPiece.Emote -> appendAsset(
                    output,
                    piece.asset,
                    piece.fallback,
                    fallbackMode = ChatAssetFallbackMode.TEXT_WHILE_LOADING,
                    interaction = piece.interaction,
                )
                is ChatPiece.Gif -> appendAsset(
                    output,
                    piece.asset,
                    piece.fallback,
                    fallbackMode = ChatAssetFallbackMode.TEXT_WHILE_LOADING,
                    gifInteraction = piece.interaction,
                )
                is ChatPiece.Cheermote -> {
                    appendAsset(
                        output,
                        piece.asset,
                        piece.bits.toString(),
                        fallbackMode = ChatAssetFallbackMode.NONE,
                        interaction = piece.interaction,
                    )
                    appendStyled(output, " ${piece.bits}", piece.color)
                }
            }
            if (row.moderationPieceRange?.contains(index) == true) {
                moderationStart = moderationStart ?: pieceStart
                moderationEnd = output.length
            }
        }
        if (edgeColor != null && event.icon is ChatPiece.Icon) {
            // Wrap the status and its message under the label, leaving the badge in its own column.
            val indent = (event.icon.sizeDp * resources.displayMetrics.density + paint.measureText(" ")).roundToInt()
            val start = if (row.reply != null) output.indexOf('\n') + 1 else 0
            val end = output.indexOf('\n', start).let { if (it < 0) output.length else it + 1 }
            output.setSpan(LeadingMarginSpan.Standard(0, indent), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (end < output.length) {
                output.setSpan(LeadingMarginSpan.Standard(indent), end, output.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        // URL spans must be added after all pieces are assembled so offsets remain correct
        // around badges, emotes, GIFs, and timestamp text.
        // Android WEB_URLS requires a dotted host or a scheme with //. Timestamps,
        // name separators and emoji alone should not run the URL regex on every rebind.
        if (displayOnly) {
            // Accessibility can activate clickable spans without dispatching a touch.
            output.getSpans(0, output.length, ClickableSpan::class.java).forEach(output::removeSpan)
        } else if (output.any { it == '.' || it == '/' } && Linkify.addLinks(output, Linkify.WEB_URLS)) {
            redirectClipUrlSpans(output)
        }
        row.moderation?.let {
            val start = moderationStart
            val end = moderationEnd
            if (start != null && end != null && end > start) {
                output.setSpan(StrikethroughSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                row.moderationColor?.let { color ->
                    output.setSpan(ForegroundColorSpan(color), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
        }
        if (row.isAction) output.setSpan(StyleSpan(android.graphics.Typeface.ITALIC), 0, output.length, 0)
        if (timelineLineHeightPx > 0 && event == null && output.isNotEmpty()) {
            val bodyStart = if (row.pieces.any { it is ChatPiece.Reply }) output.indexOf('\n') + 1 else 0
            if (bodyStart < output.length) {
                output.setSpan(TimelineLineHeight(timelineLineHeightPx), bodyStart, output.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        contentDescription = row.accessibilityText
        clipSource = output.takeIf { row.clipPreviews.isNotEmpty() && !displayOnly }
        renderedSlugs = emptySet()
        if (!updateClipText()) text = output
        if (interactionSelected) applyInteractionSelectionBackground()
    }

    private fun applyInteractionSelectionBackground() {
        if (!hasInteractionBaseBackground) {
            interactionBaseBackground = background
            hasInteractionBaseBackground = true
        }
        // setBackgroundColor may mutate the ColorDrawable saved for deselection.
        background = ColorDrawable(
            interactionSelectionColor ?: com.google.android.material.color.MaterialColors.getColor(this, R.attr.chatMessageSelectedColor),
        )
    }

    private fun restoreInteractionBackground() {
        if (!hasInteractionBaseBackground) return
        setBackground(interactionBaseBackground)
        interactionBaseBackground = null
        hasInteractionBaseBackground = false
    }

    private fun ChatRowBindAssets.observedKeys(): Set<ChatAssetKey> {
        if (initialAssetSpecs.isEmpty()) return assetKeys
        return assetKeys.toMutableSet().also { observed ->
            initialAssetSpecs.forEach { it.addPendingPreviews(observed) }
        }
    }

    private fun hasPendingAssets(candidate: ChatRowBindAssets): Boolean =
        candidate.initialDirectAssetKeys.any(::isPending) || candidate.initialAssetSpecs.any { it.isPendingLayer() }

    private fun ChatAssetSpec.isPendingLayer(): Boolean =
        (isPending(key) && !hasPreview()) || overlays.any { it.isPendingLayer() }

    private fun isPending(key: ChatAssetKey): Boolean =
        when (val state = assets.peek(key)) {
            ChatAssetState.Missing,
            ChatAssetState.Loading -> true

            is ChatAssetState.Ready -> false
            is ChatAssetState.Failed -> !state.isPresentationTerminal
        }

    private fun collectRowBindAssets(row: ChatRowUiModel): ChatRowBindAssets {
        if (row.pieces.none { it.assetSpecOrNull() != null || (it is ChatPiece.Username && it.paint?.imageUrl != null) }) {
            return noRowAssets
        }
        val assetKeys = linkedSetOf<ChatAssetKey>()
        val animatedPieceAssetKeys = linkedSetOf<ChatAssetKey>()
        val initialAssetSpecs = linkedSetOf<ChatAssetSpec>()
        val geometryChangingCompositionKeys = linkedSetOf<String>()
        val initialDirectAssetKeys = linkedSetOf<ChatAssetKey>()

        row.pieces.forEach { piece ->
            piece.assetSpecOrNull()?.let { spec ->
                if (initialAssetSpecs.add(spec)) spec.addKeysTo(assetKeys)
            }
            val animatedSpec = when (piece) {
                is ChatPiece.Emote -> piece.asset.takeIf { piece.animated }
                is ChatPiece.Gif -> piece.asset
                is ChatPiece.Badge -> piece.asset.takeIf { piece.interaction?.animated == true }
                is ChatPiece.Cheermote -> piece.asset.takeIf { piece.interaction?.animated == true }
                else -> null
            }
            animatedSpec?.addKeysTo(animatedPieceAssetKeys)

            when (piece) {
                is ChatPiece.Emote -> geometryChangingCompositionKeys += piece.asset.compositionKey
                is ChatPiece.Gif -> geometryChangingCompositionKeys += piece.asset.compositionKey
                is ChatPiece.Username -> piece.paint?.imageUrl
                    ?.takeIf(String::isNotBlank)
                    ?.let(::ChatAssetKey)
                    ?.let { key ->
                        assetKeys += key
                        initialDirectAssetKeys += key
                    }
                else -> Unit
            }
        }

        return ChatRowBindAssets(
            assetKeys = assetKeys,
            animatedPieceAssetKeys = animatedPieceAssetKeys,
            initialAssetSpecs = initialAssetSpecs,
            geometryChangingCompositionKeys = geometryChangingCompositionKeys,
            initialDirectAssetKeys = initialDirectAssetKeys,
        )
    }

    private fun latchTerminalAssetFailures(): Boolean {
        var geometryChanged = false
        initialAssetSpecs.forEach { spec ->
            if (assetRenderState(spec) != ChatAssetRenderState.FAILED) return@forEach
            val key = spec.compositionKey
            if (latchedFailedCompositionKeys.add(key) && key in geometryChangingCompositionKeys) geometryChanged = true
        }
        fun latchDirectFailure(key: ChatAssetKey) {
            val state = assets.peek(key)
            if (state is ChatAssetState.Failed && state.isPresentationTerminal) {
                latchedFailedDirectKeys += key
            }
        }
        initialDirectAssetKeys.forEach(::latchDirectFailure)
        clipPreviewAssetKeys.forEach(::latchDirectFailure)
        return geometryChanged
    }

    private fun latchFailedClipMetadata(): Boolean {
        val before = latchedFailedClipMetadataSlugs.size
        clipPreviewSlugs.filterTo(latchedFailedClipMetadataSlugs) { slug ->
            clipPreviews?.peekState(slug) == ChatClipPreviewState.Ready(null)
        }
        return latchedFailedClipMetadataSlugs.size != before
    }

    private fun refreshClipPreviewAssets() {
        if (clipPreviewSlugs.isEmpty() && clipPreviewAssetKeys.isEmpty()) return
        val nextKeys = boundRow?.clipPreviews.orEmpty().mapNotNull { link ->
            clipPreviews?.peek(link.slug)?.thumbnailUrl?.takeIf { it.isNotBlank() }?.let(::ChatAssetKey)
        }.toSet()
        initialDirectAssetKeys = (initialDirectAssetKeys - clipPreviewAssetKeys) + nextKeys
        val previousKeys = clipPreviewAssetKeys
        previousKeys.filterNot(nextKeys::contains).forEach(::removeClipThumbnailObserver)
        clipPreviewAssetKeys = nextKeys
        animatedAssetKeys = animatedPieceAssetKeys + nextKeys
        updateDrawableAnimations()
        nextKeys
            .filter(previousKeys::contains)
            .forEach { clipThumbnailObservers[it]?.rebind(externalBindGeneration) }
        if (isAttachedToWindow && renderingActive) {
            nextKeys.filterNot(previousKeys::contains).forEach(::observeClipThumbnail)
        }
    }

    private fun applyVisualRefresh(kind: ChatVisualRefreshKind) {
        if (!renderingActive || !isAttachedToWindow || boundRow == null) return
        var requiresLayout = kind == ChatVisualRefreshKind.LAYOUT_AND_DRAW
        if (kind == ChatVisualRefreshKind.LAYOUT_AND_DRAW) {
            requiresLayout = rebindResolvedAssetDimensions() || requiresLayout
        }
        requiresLayout = latchTerminalAssetFailures() || requiresLayout
        requiresLayout = maybeApplyStagedRow() || requiresLayout
        requiresLayout = latchFailedClipMetadata() || requiresLayout
        requiresLayout = updateClipText() || requiresLayout
        refreshClipPreviewAssets()
        invalidateClipDrawCache()
        if (requiresLayout) {
            ChatRenderDiagnostics.recordLayoutAndDrawInvalidation()
            requestLayout()
        } else {
            ChatRenderDiagnostics.recordDrawOnlyInvalidation()
        }
        // The coalescer already dispatched in the animation phase. Include this
        // refresh in the same traversal as requestLayout and any incoming rows.
        invalidate()
    }

    private fun observeAsset(key: ChatAssetKey) {
        observeAsset(key, staged = false)
    }

    private fun observeStagedAsset(key: ChatAssetKey) {
        observeAsset(key, staged = true)
    }

    private fun observeAsset(key: ChatAssetKey, staged: Boolean) {
        val observers = if (staged) stagedAssetObservers else assetObservers
        val registration = ChatObserverRegistration(
            initialGeneration = externalBindGeneration,
            onValid = { generation ->
                ChatRenderDiagnostics.recordAssetCallbackReceived()
                val kind = if (boundRowNeedsLayoutForAssetChange(key)) {
                    ChatVisualRefreshKind.LAYOUT_AND_DRAW
                } else {
                    ChatVisualRefreshKind.DRAW
                }
                visualRefreshes.request(kind, generation)
            },
            onStale = ChatRenderDiagnostics::recordStaleCallbackDiscarded,
        )
        synchronized(observers) {
            if (observers.containsKey(key)) return
            observers[key] = registration
        }
        assets.observe(key, registration.listener)
    }

    private fun removeAssetObserver(key: ChatAssetKey) {
        removeObserver(assetObservers, key) { listener -> assets.removeObserver(key, listener) }
        removeStagedAssetObserver(key)
    }

    private fun removeStagedAssetObserver(key: ChatAssetKey) {
        removeObserver(stagedAssetObservers, key) { listener -> assets.removeObserver(key, listener) }
    }

    private fun observeClipMetadata(slug: String) {
        val repository = clipPreviews ?: return
        val registration = ChatObserverRegistration(
            initialGeneration = externalBindGeneration,
            onValid = { generation ->
                ChatRenderDiagnostics.recordAssetCallbackReceived()
                val kind = if (repository.peekState(slug) == ChatClipPreviewState.Ready(null)) {
                    ChatVisualRefreshKind.LAYOUT_AND_DRAW
                } else {
                    ChatVisualRefreshKind.DRAW
                }
                visualRefreshes.request(kind, generation)
            },
            onStale = ChatRenderDiagnostics::recordStaleCallbackDiscarded,
        )
        synchronized(clipMetadataObservers) {
            if (clipMetadataObservers.containsKey(slug)) return
            clipMetadataObservers[slug] = registration
        }
        repository.observe(slug, registration.listener)
    }

    private fun removeClipMetadataObserver(slug: String) {
        val registration = synchronized(clipMetadataObservers) {
            clipMetadataObservers.remove(slug)
        } ?: return
        registration.deactivate()
        clipPreviews?.removeObserver(slug, registration.listener)
    }

    private fun observeClipThumbnail(key: ChatAssetKey) {
        val registration = ChatObserverRegistration(
            initialGeneration = externalBindGeneration,
            onValid = { generation ->
                ChatRenderDiagnostics.recordAssetCallbackReceived()
                visualRefreshes.request(ChatVisualRefreshKind.DRAW, generation)
            },
            onStale = ChatRenderDiagnostics::recordStaleCallbackDiscarded,
        )
        synchronized(clipThumbnailObservers) {
            if (clipThumbnailObservers.containsKey(key)) return
            clipThumbnailObservers[key] = registration
        }
        assets.observe(key, registration.listener)
    }

    private fun removeClipThumbnailObserver(key: ChatAssetKey) {
        removeObserver(clipThumbnailObservers, key) { listener -> assets.removeObserver(key, listener) }
    }

    private fun removeObserver(
        observers: MutableMap<ChatAssetKey, ChatObserverRegistration>,
        key: ChatAssetKey,
        remove: (() -> Unit) -> Unit,
    ) {
        val registration = synchronized(observers) { observers.remove(key) } ?: return
        registration.deactivate()
        remove(registration.listener)
    }

    private fun resolvedClipPreviews(): List<Pair<ChatClipPreviewLink, ChatClipPreview>> =
        boundRow?.clipPreviews.orEmpty().mapNotNull { link ->
            if (link.slug in latchedFailedClipMetadataSlugs) return@mapNotNull null
            clipPreviews?.peek(link.slug)?.let { preview -> link to preview }
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        // Reserve parsed clip-card geometry before metadata arrives. The row remains hidden until
        // metadata and its thumbnail reach a terminal state, so metadata cannot reflow a visible row.
        val count = boundRow?.clipPreviews?.count { it.slug !in latchedFailedClipMetadataSlugs } ?: 0
        if (count == 0) return
        val extra = count * clipPreviewBlockHeight() + count * clipPreviewGap()
        setMeasuredDimension(measuredWidth, measuredHeight + extra)
    }

    private var effectFrameTime: Long? = null
    // Repeated emotes share a drawable. Only reuse a successful lookup inside one
    // draw pass so eviction, retries and animation visibility are checked next frame.
    private var drawingRow = false
    private var drawPass = 0L
    private var spriteLayer: ChatSpriteLayer? = null
    internal var allowSpriteReuse = true
    internal var groupSpriteTextures = true

    private fun placeSprite(sprite: AtlasSprite, left: Int, top: Int): Boolean {
        if (android.os.Build.VERSION.SDK_INT < 31 || !drawingRow || !sprite.isRunning ||
            replyOffset != 0f || scrollX != 0 || scrollY != 0 ||
            gravity and Gravity.VERTICAL_GRAVITY_MASK != Gravity.TOP
        ) return false
        val layer = spriteLayer ?: ChatSpriteLayer().also {
            spriteLayer = it
            it.begin()
        }
        layer.add(sprite, left + totalPaddingLeft, top + extendedPaddingTop, groupSpriteTextures)
        return true
    }

    override fun onDraw(canvas: Canvas) {
        effectFrameTime = null
        if (BuildConfig.PERF_DIAGNOSTICS) {
            ChatRenderDiagnostics.recordDraw()
            Trace.beginSection("Xtra.ChatV2.onDraw")
        }
        val swiping = replyOffset != 0f
        if (swiping) {
            val distance = kotlin.math.abs(replyOffset)
            val size = minOf(height, (24 * resources.displayMetrics.density).toInt())
            val center = if (replyOffset > 0) distance / 2 else width - distance / 2
            val left = center.toInt() - size / 2
            val top = (height - size) / 2
            replyIcon.setBounds(left, top, left + size, top + size)
            replyIcon.setTint(currentTextColor)
            replyIcon.alpha = (255 * distance / replyThreshold).toInt()
            replyIcon.draw(canvas)
            canvas.save()
            canvas.translate(replyOffset, 0f)
        }
        try {
            drawPass++
            drawingRow = true
            if (android.os.Build.VERSION.SDK_INT >= 31 && canvas.isHardwareAccelerated) {
                spriteLayer?.begin()
            }
            super.onDraw(canvas)
            ensureClipDrawCache()
            if (clipDrawCards.isEmpty()) return
            val left = totalPaddingLeft.toFloat()
            val right = (width - totalPaddingRight).toFloat()
            var top = (paddingTop + layout?.height.orZero() + clipPreviewGap()).toFloat()
            clipDrawCards.forEach { card ->
                drawClipPreview(canvas, left, top, right, card)
                top += clipPreviewBlockHeight() + clipPreviewGap()
            }
        } finally {
            drawingRow = false
            if (android.os.Build.VERSION.SDK_INT >= 31 && canvas.isHardwareAccelerated) {
                spriteLayer?.finish(canvas, width, height, allowSpriteReuse)
            }
            if (swiping) canvas.restore()
            if (BuildConfig.PERF_DIAGNOSTICS) Trace.endSection()
        }
    }

    private data class ClipDrawCard(
        val thumbnailSpec: ChatAssetSpec?,
        val title: String,
        val subtitle: String,
        val attribution: String,
        val hasRelativeTime: Boolean,
    )

    private fun invalidateClipDrawCache() {
        clipDrawCacheWidth = -1
        clipDrawCacheTimeBucket = Long.MIN_VALUE
        clipDrawCards = emptyList()
    }

    private fun ensureClipDrawCache() {
        if (boundRow?.clipPreviews.isNullOrEmpty()) return
        val width = width
        val timeBucket = System.currentTimeMillis() / DateUtils.MINUTE_IN_MILLIS
        if (width <= 0 || (clipDrawCacheWidth == width && clipDrawCacheTimeBucket == timeBucket)) return
        val density = resources.displayMetrics.density
        val left = totalPaddingLeft.toFloat()
        val right = (width - totalPaddingEnd).toFloat()
        val thumbRight = left + 6 * density + 72 * density
        val textLeft = thumbRight + 6 * density
        val textRight = right - 9 * density
        clipFillPaint.color = com.google.android.material.color.MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorSurfaceContainerHigh,
        )
        clipAccentPaint.color = com.google.android.material.color.MaterialColors.getColor(this, R.attr.chatMessageSpecialAccentColor)
        clipTitlePaint.color = com.google.android.material.color.MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorOnSurface,
        )
        clipTitlePaint.textSize = paint.textSize
        clipTitlePaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        clipSecondaryPaint.color = com.google.android.material.color.MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorOnSurfaceVariant,
        )
        clipSecondaryPaint.textSize = paint.textSize
        val availableTextWidth = (textRight - textLeft).coerceAtLeast(0f)
        clipDrawCards = buildList {
            boundRow?.clipPreviews.orEmpty().forEach { link ->
                if (link.slug in latchedFailedClipMetadataSlugs) return@forEach
                val preview = clipPreviews?.peek(link.slug) ?: return@forEach
                val imageUrl = preview.thumbnailUrl?.takeIf { it.isNotBlank() }
                val thumbnailSpec = imageUrl?.let { url ->
                    ChatAssetSpec(ChatAssetKey(url), 16, 9, (clipPreviewCardHeight() - 12 * density).toInt())
                }
                val title = preview.title?.takeIf { it.isNotBlank() } ?: link.slug
                val subtitle = clipSubtitle(preview)
                val attribution = clipAttribution(preview)
                add(
                    ClipDrawCard(
                        thumbnailSpec = thumbnailSpec,
                        title = TextUtils.ellipsize(title, clipTitlePaint, availableTextWidth, TextUtils.TruncateAt.END).toString(),
                        subtitle = TextUtils.ellipsize(subtitle, clipSecondaryPaint, availableTextWidth, TextUtils.TruncateAt.END).toString(),
                        attribution = TextUtils.ellipsize(attribution, clipSecondaryPaint, availableTextWidth, TextUtils.TruncateAt.END).toString(),
                        hasRelativeTime = parseClipTimestamp(preview.createdAt) != null,
                    ),
                )
            }
        }
        clipDrawCacheWidth = width
        clipDrawCacheTimeBucket = timeBucket
        scheduleClipRelativeTimeRefresh()
    }

    private fun scheduleClipRelativeTimeRefresh() {
        clipRelativeTimeRefresh?.let(mainHandler::removeCallbacks)
        clipRelativeTimeRefresh = null
        if (!windowAttached || !renderingActive || !aggregatedVisible || clipDrawCards.none { it.hasRelativeTime }) return
        val now = System.currentTimeMillis()
        val delayMs = (DateUtils.MINUTE_IN_MILLIS - (now % DateUtils.MINUTE_IN_MILLIS) + 50L)
        clipRelativeTimeRefresh = Runnable {
            clipRelativeTimeRefresh = null
            invalidateClipDrawCache()
            postInvalidateOnAnimation()
        }.also { mainHandler.postDelayed(it, delayMs) }
    }

    private fun drawClipPreview(
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        card: ClipDrawCard,
    ) {
        val density = resources.displayMetrics.density
        val height = clipPreviewCardHeight().toFloat()
        val radius = (3 * density)
        clipCardRect.set(left, top, right, top + height)
        canvas.drawRoundRect(clipCardRect, radius, radius, clipFillPaint)
        clipAccentRect.set(right - 4 * density, top, right, top + height)
        canvas.drawRoundRect(clipAccentRect, radius, radius, clipAccentPaint)

        val thumbLeft = left + 6 * density
        val thumbTop = top + 6 * density
        val thumbRight = thumbLeft + 72 * density
        val thumbBottom = top + height - 6 * density
        card.thumbnailSpec?.let { spec ->
            if (!isDirectAssetFailureLatched(spec.key)) drawableFor(spec.key)?.let { drawable ->
                drawable.setChatBounds(thumbRight.toInt() - thumbLeft.toInt(), thumbBottom.toInt() - thumbTop.toInt())
                val saveCount = canvas.save()
                canvas.translate(thumbLeft.toInt().toFloat(), thumbTop.toInt().toFloat())
                drawable.draw(canvas)
                canvas.restoreToCount(saveCount)
            }
        }

        val textLeft = thumbRight + 6 * density
        drawClipLine(canvas, card.title, clipTitlePaint, textLeft, top + 18 * density)
        drawClipLine(canvas, card.subtitle, clipSecondaryPaint, textLeft, top + 36 * density)
        drawClipLine(canvas, card.attribution, clipSecondaryPaint, textLeft, top + 54 * density)
    }

    private fun clipSubtitle(preview: ChatClipPreview): String {
        val broadcaster = preview.broadcasterName?.takeIf { it.isNotBlank() } ?: "Twitch"
        val base = preview.gameName?.takeIf { it.isNotBlank() }?.let { game ->
            context.getString(R.string.chat_clip_playing, broadcaster, game)
        } ?: broadcaster
        return formatClipDuration(preview.durationSeconds)?.let { "$base — $it" } ?: base
    }

    private fun clipAttribution(preview: ChatClipPreview): String {
        val creator = preview.creatorName?.takeIf { it.isNotBlank() } ?: "unknown"
        val base = context.getString(R.string.chat_clip_clipped_by, creator)
        return clipRelativeTime(preview.createdAt)?.let { "$base — $it" } ?: base
    }

    private fun clipRelativeTime(createdAt: String?): String? {
        val epochMs = parseClipTimestamp(createdAt) ?: return null
        if (epochMs > System.currentTimeMillis()) return null
        return DateUtils.getRelativeTimeSpanString(epochMs, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()
    }

    private fun drawClipLine(canvas: Canvas, value: String, paint: TextPaint, left: Float, baseline: Float) {
        canvas.drawText(value, left, baseline, paint)
    }

    private fun clipPreviewCardHeight() = (68 * resources.displayMetrics.density).roundToInt()
    private fun clipPreviewGap() = (4 * resources.displayMetrics.density).roundToInt()
    private fun clipPreviewBlockHeight() = clipPreviewCardHeight()

    private fun hasClipPreviewAt(event: MotionEvent): String? {
        val previews = resolvedClipPreviews()
        if (previews.isEmpty()) return null
        val start = paddingTop + layout?.height.orZero() + clipPreviewGap()
        val index = ((event.y - start) / (clipPreviewBlockHeight() + clipPreviewGap())).toInt()
        if (index !in previews.indices) return null
        val top = start + index * (clipPreviewBlockHeight() + clipPreviewGap())
        return previews[index].first.url.takeIf { event.y >= top && event.y <= top + clipPreviewBlockHeight() && event.x >= totalPaddingLeft && event.x <= width - totalPaddingRight }
    }

    // Keep an unmodified copy with all spans for fallback and late metadata changes.
    private var clipSource: SpannableStringBuilder? = null
    private var renderedSlugs = emptySet<String>()

    private fun updateClipText(): Boolean {
        val source = clipSource ?: return false
        val slugs = resolvedClipPreviews().mapTo(mutableSetOf()) { it.first.slug }
        if (slugs == renderedSlugs) return false
        renderedSlugs = slugs
        val result = SpannableStringBuilder(source)
        result.getSpans(0, result.length, ClipLinkSpan::class.java)
            .sortedByDescending { result.getSpanStart(it) }
            .forEach { span ->
                val start = result.getSpanStart(span)
                val end = result.getSpanEnd(span)
                val range = collapsedClipRange(result, start, end, slugs) ?: return@forEach
                result.delete(range.first, range.last + 1)
            }
        text = result
        return true
    }

    private inner class ClipLinkSpan(val url: String) : ClickableSpan() {
        override fun onClick(widget: android.view.View) = openClipUrl(url)
    }

    private fun redirectClipUrlSpans(output: SpannableStringBuilder) {
        output.getSpans(0, output.length, URLSpan::class.java).forEach { span ->
            val url = span.url ?: return@forEach
            if (!ChatClipPreviewLink.isClipUrl(url)) return@forEach
            val start = output.getSpanStart(span)
            val end = output.getSpanEnd(span)
            val flags = output.getSpanFlags(span)
            output.removeSpan(span)
            output.setSpan(ClipLinkSpan(url), start, end, flags)
        }
    }

    private fun openClipUrl(url: String) {
        val normalizedUrl = if (url.startsWith("http://", ignoreCase = true) ||
            url.startsWith("https://", ignoreCase = true)
        ) url else "https://$url"
        onClipPreviewClick?.invoke(normalizedUrl) ?: openClipInApp(context, normalizedUrl)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != oldw) invalidateClipDrawCache()
        if (w != oldw && !bindingRow && boundRow?.pieces?.any { it is ChatPiece.Reply } == true) {
            boundRow?.let { bindInternal(it, stagePendingCandidate = false) }
        }
    }

    override fun performClick(): Boolean {
        if (!touchActive) refreshGesturePreferences()
        val handled = super.performClick()
        // LinkMovementMethod can reach performClick while it is finishing a pointer
        // gesture.  A span owns that gesture; never turn it into a row/profile click.
        if (touchStartedOnClickableSpan || (useGesturePreferences && !profileGesture.allowsTap)) return handled
        val id = boundMessageId ?: return handled
        val callback = onMessageClick ?: return handled
        callback(id)
        return true
    }

    override fun performLongClick(): Boolean {
        if (!touchActive) refreshGesturePreferences()
        if (longPressConsumed) return true
        if (touchActive && touchMoved) return false
        val emote = touchStartedOnEmote
        val id = boundMessageId
        if (useGesturePreferences) {
            if (emote != null) {
                return when (emoteMode) {
                    ChatEmotePopoutMode.EMOTE_DETAILS -> onEmoteClick?.let {
                        longPressConsumed = true
                        it(emote)
                        true
                    } ?: false
                    ChatEmotePopoutMode.EMOTE_TAP_PROFILE_HOLD -> openHeldProfile(id)
                    ChatEmotePopoutMode.PROFILE_GESTURE ->
                        if (profileGesture.allowsHold) openHeldProfile(id) else false
                }
            }
            if (touchStartedOnClickableSpan || !profileGesture.allowsHold) return false
            return openHeldProfile(id)
        }
        if (emote != null) {
            onEmoteLongClick?.let {
                longPressConsumed = true
                it(emote)
                return true
            }
            val callback = onEmoteMessageLongClick ?: onMessageLongClick
            if (id != null && callback != null) {
                longPressConsumed = true
                callback(id)
                return true
            }
            return false
        }
        if (touchStartedOnClickableSpan) return false
        return openHeldProfile(id)
    }

    private fun openHeldProfile(id: ChatMessageId?): Boolean {
        val callback = onMessageLongClick ?: return false
        if (id == null) return false
        longPressConsumed = true
        callback(id)
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        // Leave the entire gesture to the scrolling quote, including holds on clip cards.
        if (displayOnly) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelTouchGesture()
                touchActive = true
                touchMoved = false
                longPressConsumed = false
                refreshGesturePreferences()
                touchSpan = clickableSpansAt(event).firstOrNull()
                touchStartedOnClickableSpan = touchSpan != null
                touchStartedOnEmote = (touchSpan as? EmoteClickableSpan)?.interaction
                touchDownX = event.x
                touchDownY = event.y
                longPressRunnable = Runnable {
                    if (touchActive && !touchMoved) performLongClick()
                }.also { mainHandler.postDelayed(it, ViewConfiguration.getLongPressTimeout().toLong()) }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!touchActive) return false
                val slop = ViewConfiguration.get(context).scaledTouchSlop
                val dx = event.x - touchDownX
                val dy = event.y - touchDownY
                if (!touchMoved && !longPressConsumed && kotlin.math.abs(dx) > slop &&
                    kotlin.math.abs(dx) > 1.5f * kotlin.math.abs(dy) &&
                    event.eventTime - event.downTime < ViewConfiguration.getLongPressTimeout() &&
                    boundMessageId?.let { swipeReplyAction?.invoke(it) } != null
                ) {
                    draggingReply = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (draggingReply) {
                    val ready = kotlin.math.abs(replyOffset) >= replyThreshold
                    replyOffset = dx.coerceIn(-replyThreshold, replyThreshold)
                    if (!ready && kotlin.math.abs(replyOffset) >= replyThreshold) {
                        performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                    }
                    invalidate()
                }
                if (kotlin.math.abs(dx) > slop ||
                    kotlin.math.abs(dy) > slop
                ) {
                    touchMoved = true
                    longPressRunnable?.let(mainHandler::removeCallbacks)
                    longPressRunnable = null
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!touchActive) return false
                longPressRunnable?.let(mainHandler::removeCallbacks)
                longPressRunnable = null
                if (draggingReply) {
                    // Resolve again in case moderation or a session change removed the row.
                    val id = boundMessageId
                    val commit = kotlin.math.abs(event.x - touchDownX) >= replyThreshold
                    cancelTouchGesture()
                    if (commit && id != null) swipeReplyAction?.invoke(id)?.invoke()
                    return true
                }
                val held = event.eventTime - event.downTime >= ViewConfiguration.getLongPressTimeout()
                if (held && !touchMoved && !longPressConsumed) performLongClick()
                // Only profile/emote policy suppresses an unassigned hold. Other spans
                // and interaction dialogs retain their existing release action.
                val allowsRelease = !held || !useGesturePreferences ||
                    (touchSpan != null && touchStartedOnEmote == null)
                if (!touchMoved && !longPressConsumed && allowsRelease) {
                    val span = touchSpan
                    val id = boundMessageId
                    val emote = touchStartedOnEmote
                    val upSpans = clickableSpansAt(event)
                    val sameEmote = upSpans.filterIsInstance<EmoteClickableSpan>().any { it.interaction == emote }
                    val clip = hasClipPreviewAt(event)
                    when {
                        clip != null -> openClipUrl(clip)
                        emote != null && sameEmote && useGesturePreferences -> when (emoteMode) {
                            ChatEmotePopoutMode.PROFILE_GESTURE ->
                                if (profileGesture.allowsTap && id != null) onMessageClick?.invoke(id)
                            else -> onEmoteClick?.invoke(emote)
                        }
                        emote != null && sameEmote && id != null && onEmoteMessageClick != null -> onEmoteMessageClick?.invoke(id)
                        span != null && span in upSpans -> span.onClick(this)
                        span == null && upSpans.isEmpty() && (!useGesturePreferences || profileGesture.allowsTap) -> performClick()
                    }
                }
                cancelTouchGesture()
                return true
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                cancelTouchGesture()
                return true
            }
        }
        return touchActive
    }

    private fun refreshGesturePreferences() {
        if (!useGesturePreferences) return
        val preferences = context.prefs()
        profileGesture = ChatProfilePopoutGesture.fromPreference(
            preferences.getString(C.CHAT_PROFILE_POPOUT_GESTURE, "tap"),
        )
        emoteMode = ChatEmotePopoutMode.fromPreference(
            preferences.getString(C.CHAT_EMOTE_POPOUT_MODE, "emote_details"),
        )
    }

    private fun cancelTouchGesture() {
        if (draggingReply) {
            draggingReply = false
            replyOffset = 0f
            parent?.requestDisallowInterceptTouchEvent(false)
            invalidate()
        }
        longPressRunnable?.let(mainHandler::removeCallbacks)
        longPressRunnable = null
        touchActive = false
        touchSpan = null
        touchStartedOnClickableSpan = false
        touchStartedOnEmote = null
        longPressConsumed = false
    }

    private fun appendStyled(
        output: SpannableStringBuilder,
        value: String,
        color: Int?,
        bold: Boolean = false,
        italic: Boolean = false,
    ) {
        val start = output.length
        output.append(value)
        if (color != null) output.setSpan(ForegroundColorSpan(color), start, output.length, 0)
        if (bold || italic) {
            val style = when {
                bold && italic -> Typeface.BOLD_ITALIC
                bold -> Typeface.BOLD
                else -> Typeface.ITALIC
            }
            output.setSpan(StyleSpan(style), start, output.length, 0)
        }
    }

    private fun appendUsername(output: SpannableStringBuilder, piece: ChatPiece.Username) {
        val start = output.length
        appendStyled(output, piece.value + piece.separator, piece.color, piece.bold)
        piece.paint?.let { paintSpec ->
            output.setSpan(
                ChatNamePaintSpan(paintSpec, assets, ::isDirectAssetFailureLatched),
                start,
                start + piece.value.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
    }

    private fun appendReply(output: SpannableStringBuilder, piece: ChatPiece.Reply, timestampText: String?) {
        val replyPaint = TextPaint(paint).apply {
            textSize *= REPLY_TEXT_SCALE
        }
        val availableWidth = if (width > 0) {
            val lineStart = output.lastIndexOf('\n') + 1
            val prefix = output.substring(lineStart)
            val iconCorrection = (REPLY_ICON_SIZE_DP * resources.displayMetrics.density).roundToInt() - replyPaint.measureText(".")
            val timestampWidth = timestampText?.let { paint.measureText("$it ") } ?: 0f
            (width - totalPaddingLeft - totalPaddingRight - timestampWidth - replyPaint.measureText(prefix) - iconCorrection)
                .coerceAtLeast(replyPaint.measureText("…"))
        } else {
            Float.POSITIVE_INFINITY
        }
        // Keep the full localized reply in the accessibility text. Measure the bold
        // parent and the excerpt together so even a long name fits one line.
        val preview = piece.parentUser?.let { user ->
            SpannableStringBuilder(" @").apply {
                append(user)
                setSpan(StyleSpan(Typeface.BOLD), 2, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                piece.parentMessage?.takeIf { it.isNotBlank() }?.let { append(": ").append(it.replace('\n', ' ')) }
            }
        } ?: piece.value
        val rendered = if (availableWidth.isFinite()) {
            TextUtils.ellipsize(preview, replyPaint, availableWidth, TextUtils.TruncateAt.END)
        } else preview

        val start = output.length
        output.append(rendered)
        if (output.length == start) return
        output.setSpan(ForegroundColorSpan(piece.color), start, output.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        output.setSpan(
            RelativeSizeSpan(REPLY_TEXT_SCALE),
            start,
            output.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
        val replyMessageId = boundMessageId
        val replyClick = onReplyClick
        if (!piece.parentMessage.isNullOrBlank() && replyMessageId != null && replyClick != null && output.length > start) {
            output.setSpan(
                ReplyClickableSpan { replyClick(replyMessageId) },
                start,
                output.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
    }

    private fun clickableSpansAt(event: MotionEvent): List<ClickableSpan> {
        val content = text as? Spanned ?: return emptyList()
        val textLayout = layout ?: return emptyList()
        if (content.isEmpty()) return emptyList()
        val x = event.x - totalPaddingLeft + scrollX
        val y = event.y - totalPaddingTop + scrollY
        if (x < 0f || y < 0f) return emptyList()
        val line = textLayout.getLineForVertical(y.toInt())
        if (y < textLayout.getLineTop(line) || y > textLayout.getLineBottom(line)) return emptyList()
        if (x < textLayout.getLineLeft(line) || x > textLayout.getLineRight(line)) return emptyList()
        val offset = textLayout.getOffsetForHorizontal(line, x)
        val end = (offset + 1).coerceAtMost(content.length)
        return content.getSpans(offset.coerceAtMost(content.length - 1), end, ClickableSpan::class.java).toList()
    }

    // A fixed gap between badges, independent of the message font size.
    private class BadgeGapSpan(private val width: Int) : ReplacementSpan() {
        override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int = width

        override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) = Unit
    }

    private class EmoteClickableSpan(
        val interaction: ChatEmoteInteraction,
        private val onClick: (ChatEmoteInteraction) -> Unit,
    ) : ClickableSpan() {
        override fun onClick(widget: View) = onClick(interaction)
        override fun updateDrawState(ds: TextPaint) = Unit
    }

    private class ReplyClickableSpan(private val onClick: () -> Unit) : ClickableSpan() {
        override fun onClick(widget: View) = onClick()
        override fun updateDrawState(ds: TextPaint) = Unit
    }

    private class GifClickableSpan(
        private val interaction: ChatGifInteraction,
        private val onClick: (ChatGifInteraction) -> Unit,
    ) : ClickableSpan() {
        override fun onClick(widget: View) = onClick(interaction)
        override fun updateDrawState(ds: TextPaint) = Unit
    }

    private fun appendIcon(output: SpannableStringBuilder, piece: ChatPiece.Icon) {
        val drawable = ContextCompat.getDrawable(context, piece.drawableRes)?.mutate() ?: return
        piece.tint?.let(drawable::setTint)
        val size = (piece.sizeDp * resources.displayMetrics.density).roundToInt().coerceAtLeast(1)
        drawable.setBounds(0, 0, size, size)
        val start = output.length
        output.append('.')
        output.setSpan(ForegroundColorSpan(Color.TRANSPARENT), start, output.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        output.setSpan(CenteredImageSpan(drawable, size, size), start, output.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    private fun appendAsset(
        output: SpannableStringBuilder,
        spec: ChatAssetSpec,
        fallback: String,
        fallbackMode: ChatAssetFallbackMode,
        interaction: ChatEmoteInteraction? = null,
        gifInteraction: ChatGifInteraction? = null,
    ) {
        val resolvedSpec = resolveAssetSpec(spec)
        val layerSpecs = resolvedSpec.flatten()
        val compositionKey = resolvedSpec.compositionKey
        val start = output.length
        // A normal space is breakable and Android may trim it at a line boundary. That can
        // remove the carrier for a ReplacementSpan even though its width was measured.
        output.append(INLINE_OBJECT_CHAR)
        val end = output.length
        output.setSpan(
            ChatAssetSpan(
                resolvedSpec,
                fallback,
                layerSpecs,
                { layer -> drawableFor(layer.key) ?: layer.previewKey?.let(::drawableFor) },
                { assetRenderState(compositionKey, layerSpecs) },
                fallbackMode,
                assetFallbackPaint,
                if (resolvedSpec.effects and FfzEffects.MOTION != 0) ::effectTime else null,
                ::placeSprite,
            ),
            start,
            end,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
        interaction?.let { value ->
            val emoteClick: (ChatEmoteInteraction) -> Unit = { clicked ->
                if (onEmoteClick != null) {
                    onEmoteClick?.invoke(clicked)
                } else {
                    boundMessageId?.let { id -> onEmoteMessageClick?.invoke(id) }
                }
            }
            output.setSpan(
                EmoteClickableSpan(value, emoteClick),
                start,
                end,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        gifInteraction?.let { value ->
            output.setSpan(
                GifClickableSpan(value) { onGifClick?.invoke(it) },
                start,
                end,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
    }

    private fun rebindResolvedAssetDimensions(): Boolean {
        val row = boundRow ?: return false
        val previousSize = reboundDimensionKeys.size
        initialAssetSpecs.forEach { it.recordDimensionChanges() }
        if (previousSize == reboundDimensionKeys.size) return false
        bindInternal(row, stagePendingCandidate = false)
        return true
    }

    private fun boundRowNeedsLayoutForAssetChange(key: ChatAssetKey): Boolean =
        initialAssetSpecs.any { spec ->
            if (spec.containsResolvedDimensionChange(key)) return@any true
            if (latchedFailedCompositionKeys.isEmpty() || spec.compositionKey !in latchedFailedCompositionKeys) return@any false
            val layers = spec.flatten()
            layers.any { it.key == key || it.previewKey == key } &&
                layers.all { assets.peek(it.key) is ChatAssetState.Ready || it.hasPreview() }
        }

    private fun republishCachedAssetDimensions(key: ChatAssetKey) {
        (assets.peek(key) as? ChatAssetState.Ready)?.image?.intrinsicDimensions()?.let { dimensions ->
            ChatAssetDimensionsResolver.recordDecoded(key, dimensions.width, dimensions.height)
        }
    }

    private fun resolveAssetSpec(spec: ChatAssetSpec): ChatAssetSpec {
        val dimensions = if (spec.dimensionsAreAuthoritative) {
            null
        } else {
            ChatAssetDimensionsResolver.peek(spec.key)
        }
        val resolved = dimensions?.let {
            spec.copy(
                sourceWidth = it.width,
                sourceHeight = it.height,
                dimensionsAreAuthoritative = true,
            )
        } ?: spec
        if (resolved.overlays.isEmpty()) return resolved
        val resolvedOverlays = resolved.overlays.map(::resolveAssetSpec)
        return if (resolvedOverlays == resolved.overlays) resolved else resolved.copy(overlays = resolvedOverlays)
    }

    private fun ChatAssetSpec.dimensionsChanged(): Boolean {
        if (dimensionsAreAuthoritative) return false
        val dimensions = ChatAssetDimensionsResolver.peek(key) ?: return false
        return dimensions.width != sourceWidth || dimensions.height != sourceHeight
    }

    private fun ChatAssetSpec.recordDimensionChanges() {
        if (dimensionsChanged()) reboundDimensionKeys.add(key)
        overlays.forEach { it.recordDimensionChanges() }
    }

    private fun ChatAssetSpec.containsResolvedDimensionChange(changed: ChatAssetKey): Boolean =
        (key == changed && dimensionsChanged()) || overlays.any { it.containsResolvedDimensionChange(changed) }

    private fun ChatAssetSpec.addPendingPreviews(keys: MutableSet<ChatAssetKey>) {
        if (previewKey != null && assets.peek(key) !is ChatAssetState.Ready) keys += previewKey
        overlays.forEach { it.addPendingPreviews(keys) }
    }

    private fun ChatAssetSpec.hasPreview() =
        previewKey != null && assets.peek(previewKey) is ChatAssetState.Ready

    private fun drawableFor(key: ChatAssetKey): Drawable? {
        val cached = drawables[key]
        if (drawingRow && cached?.drawnIn == drawPass) return cached.drawable
        val handle = (assets.peek(key) as? ChatAssetState.Ready)?.image ?: return null
        val entry = if (cached != null && cached.handle === handle) cached else {
            cached?.drawable?.disconnectAndStopIfNeeded()
            val created = handle.newDrawable()
            if (created == null) {
                drawables.remove(key)
                assets.retryIfDrawableUnavailable(key)
                return null
            }
            RowDrawable(handle, created).also { drawables[key] = it }
        }
        updateAnimationState(key, entry.drawable)
        if (drawingRow) entry.drawnIn = drawPass
        return entry.drawable
    }

    fun recycle() {
        spriteLayer = null
        cancelTouchGesture()
        touchMoved = true
        touchDownX = 0f
        touchDownY = 0f
        clearStagedRow()
        assetObservers.keys.toList().forEach(::removeAssetObserver)
        stagedAssetObservers.keys.toList().forEach(::removeStagedAssetObserver)
        clipMetadataObservers.keys.toList().forEach(::removeClipMetadataObserver)
        clipThumbnailObservers.keys.toList().forEach(::removeClipThumbnailObserver)
        drawables.values.forEach { it.drawable.disconnectAndStopIfNeeded() }
        drawables.clear()
        keys = emptySet()
        animatedPieceAssetKeys = emptySet()
        animatedAssetKeys = emptySet()
        clipSource = null
        clipPreviewSlugs = emptySet()
        clipPreviewAssetKeys = emptySet()
        clipRelativeTimeRefresh?.let(mainHandler::removeCallbacks)
        clipRelativeTimeRefresh = null
        invalidateClipDrawCache()
        stagedRow = null
        stagedBindAssets = null
        stagedBindGeneration = 0L
        stagedObservedAssetKeys = emptySet()
        externalBindGeneration++
        initialAssetSpecs = emptySet()
        geometryChangingCompositionKeys = emptySet()
        initialDirectAssetKeys = emptySet()
        latchedFailedCompositionKeys.clear()
        latchedFailedDirectKeys.clear()
        latchedFailedClipMetadataSlugs.clear()
        reboundDimensionKeys.clear()
        text = null
        boundMessageId = null
        boundRow = null
        touchStartedOnClickableSpan = false
        touchStartedOnEmote = null
        alpha = 1f
    }

    private fun assetRenderState(spec: ChatAssetSpec): ChatAssetRenderState {
        val flattened = spec.flatten()
        return assetRenderState(spec.compositionKey, flattened)
    }

    private fun assetRenderState(
        compositionKey: String,
        flattened: List<ChatAssetSpec>,
    ): ChatAssetRenderState {
        for (layer in flattened) {
            if (drawingRow && drawables[layer.key]?.drawnIn == drawPass) continue
            val state = assets.peek(layer.key)
            if (state is ChatAssetState.Ready || layer.hasPreview()) continue
            if (compositionKey in latchedFailedCompositionKeys ||
                (state is ChatAssetState.Failed && state.isPresentationTerminal)
            ) return ChatAssetRenderState.FAILED
            return ChatAssetRenderState.PENDING
        }
        // Keep the compact fallback during retries until every layer has recovered.
        latchedFailedCompositionKeys.remove(compositionKey)
        return ChatAssetRenderState.READY
    }

    private fun effectTime(): Long? {
        if (!animateGifs || !renderingActive || !windowAttached || !aggregatedVisible) return null
        if (effectFrameTime == null) {
            effectFrameTime = android.view.animation.AnimationUtils.currentAnimationTimeMillis()
            postInvalidateOnAnimation()
        }
        return effectFrameTime
    }

    private fun updateDrawableAnimations() {
        drawables.forEach { (key, entry) ->
            updateAnimationState(key, entry.drawable)
        }
    }

    private fun updateAnimationState(key: ChatAssetKey, drawable: Drawable) {
        val animatable = drawable as? Animatable ?: return
        val shouldRun = animateGifs && renderingActive && windowAttached && aggregatedVisible && key in animatedAssetKeys
        if (shouldRun) {
            val owner = drawable.callback
            if (owner !== this) {
                if (owner is ChatMessageTextView) {
                    owner.peerMap().getOrPut(drawable) { Collections.newSetFromMap(WeakHashMap()) }.add(this)
                } else {
                    drawable.callback = this
                }
            }
            if (!animatable.isRunning) {
                animatable.start()
                ChatRenderDiagnostics.recordAnimationStarted()
            }
        } else {
            drawable.disconnectAndStopIfNeeded()
        }
    }

    // Coil's ScaleDrawable has no ConstantState. Only allocate a peer set when two
    // visible rows actually receive the same instance. Its callback owns the set.
    private fun peerMap(): IdentityHashMap<Drawable, MutableSet<ChatMessageTextView>> =
        animationPeers ?: IdentityHashMap<Drawable, MutableSet<ChatMessageTextView>>().also {
            animationPeers = it
        }

    private fun Drawable.disconnectAndStopIfNeeded() {
        val row = this@ChatMessageTextView
        val peers = row.animationPeers?.remove(this)
        val owner = callback
        if (owner is ChatMessageTextView && owner !== row) {
            owner.animationPeers?.get(this)?.remove(row)
            return
        }
        val next = peers?.firstOrNull()
        if (peers != null && next != null) {
            peers.remove(next)
            if (peers.isNotEmpty()) next.peerMap()[this] = peers
            callback = next
            return
        }
        callback = null
        if (this is Animatable && isRunning) {
            stop()
            ChatRenderDiagnostics.recordAnimationStopped()
        }
    }

    internal fun isDirectAssetFailureLatched(key: ChatAssetKey): Boolean = key in latchedFailedDirectKeys

    /** Stops asset callbacks while the containing chat surface is hidden. */
    fun setRenderingActive(active: Boolean) {
        if (renderingActive == active) return
        renderingActive = active
        if (active) {
            if (isAttachedToWindow) keys.forEach(::observeAsset)
            if (isAttachedToWindow) stagedObservedAssetKeys.forEach(::observeStagedAsset)
            if (isAttachedToWindow) clipPreviewSlugs.forEach(::observeClipMetadata)
            if (isAttachedToWindow) clipPreviewAssetKeys.forEach(::observeClipThumbnail)
            if (isAttachedToWindow) {
                refreshClipPreviewAssets()
                updateClipText()
                maybeApplyStagedRow()
            }
            if (isAttachedToWindow) updateDrawableAnimations()
            invalidateClipDrawCache()
            invalidate()
        } else {
            clipRelativeTimeRefresh?.let(mainHandler::removeCallbacks)
            clipRelativeTimeRefresh = null
            assetObservers.keys.toList().forEach(::removeAssetObserver)
            stagedAssetObservers.keys.toList().forEach(::removeStagedAssetObserver)
            clipMetadataObservers.keys.toList().forEach(::removeClipMetadataObserver)
            clipThumbnailObservers.keys.toList().forEach(::removeClipThumbnailObserver)
            updateDrawableAnimations()
        }
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        aggregatedVisible = isVisible
        updateDrawableAnimations()
        if (isVisible) {
            invalidateClipDrawCache()
            invalidate()
        } else {
            clipRelativeTimeRefresh?.let(mainHandler::removeCallbacks)
            clipRelativeTimeRefresh = null
            cancelTouchGesture()
            touchMoved = true
            touchDownX = 0f
            touchDownY = 0f
        }
    }

    override fun onDetachedFromWindow() {
        windowAttached = false
        aggregatedVisible = false
        clipRelativeTimeRefresh?.let(mainHandler::removeCallbacks)
        clipRelativeTimeRefresh = null
        // Detach only unregisters callbacks. Keep the bind generation so a staged row can survive
        // a detach/reattach cycle and still be applied when its assets finish loading.
        cancelTouchGesture()
        touchMoved = true
        touchDownX = 0f
        touchDownY = 0f
        assetObservers.keys.toList().forEach(::removeAssetObserver)
        stagedAssetObservers.keys.toList().forEach(::removeStagedAssetObserver)
        clipMetadataObservers.keys.toList().forEach(::removeClipMetadataObserver)
        clipThumbnailObservers.keys.toList().forEach(::removeClipThumbnailObserver)
        drawables.values.forEach { it.drawable.disconnectAndStopIfNeeded() }
        super.onDetachedFromWindow()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        windowAttached = true
        invalidateClipDrawCache()
        if (renderingActive) {
            keys.forEach(::observeAsset)
            stagedObservedAssetKeys.forEach(::observeStagedAsset)
            clipPreviewSlugs.forEach(::observeClipMetadata)
            clipPreviewAssetKeys.forEach(::observeClipThumbnail)
            refreshClipPreviewAssets()
            updateClipText()
            maybeApplyStagedRow()
            updateDrawableAnimations()
        }
    }

    override fun verifyDrawable(who: Drawable): Boolean =
        super.verifyDrawable(who) || drawables.values.any { it.drawable === who }

    override fun invalidateDrawable(drawable: Drawable) {
        animationPeers?.get(drawable)?.forEach { it.invalidate() }
        if (BuildConfig.PERF_DIAGNOSTICS && drawable is Animatable) {
            ChatRenderDiagnostics.recordAnimationInvalidation((drawable as Animatable).isRunning)
        }
        if (android.os.Build.VERSION.SDK_INT >= 31 && drawable is AtlasSprite && drawable.layerOnly) {
            if (spriteLayer?.update(drawable, this) == true) return
        }
        super.invalidateDrawable(drawable)
    }
}

private fun chatRowBackgroundColor(color: Int, row: ChatRowUiModel): Int =
    if (row.background == Color.TRANSPARENT) {
        ColorUtils.setAlphaComponent(color, min(Color.alpha(color), CUSTOM_BACKGROUND_ROW_ALPHA))
    } else {
        color
    }

private fun Int?.orZero(): Int = this ?: 0

private fun Drawable.setChatBounds(width: Int, height: Int) {
    val old = bounds
    if (old.left == 0 && old.top == 0 && old.right == width && old.bottom == height) return
    // setBounds invalidates the previous rectangle synchronously. Two rows using
    // different sizes would continually invalidate each other while drawing.
    val owner = callback
    if (owner !is ChatMessageTextView || old.isEmpty) {
        setBounds(0, 0, width, height)
        return
    }
    callback = null
    try {
        setBounds(0, 0, width, height)
    } finally {
        callback = owner
    }
}

private fun ChatAssetSpec.addKeysTo(destination: MutableSet<ChatAssetKey>) {
    destination += key
    overlays.forEach { it.addKeysTo(destination) }
}

private fun ChatPiece.assetSpecOrNull(): ChatAssetSpec? = when (this) {
    is ChatPiece.Badge -> asset
    is ChatPiece.RewardIcon -> asset
    is ChatPiece.Emote -> asset
    is ChatPiece.Cheermote -> asset
    is ChatPiece.Gif -> asset
    else -> null
}

private fun ChatAssetSpec.flatten(): List<ChatAssetSpec> = if (overlays.isEmpty()) listOf(this) else buildList {
    add(this@flatten)
    overlays.forEach { addAll(it.flatten()) }
}

private enum class ChatAssetRenderState {
    PENDING,
    READY,
    FAILED,
}

private enum class ChatAssetFallbackMode {
    NONE,
    TEXT_WHILE_LOADING,
}

private class ChatNamePaintSpan(
    private val paintSpec: ChatNamePaint,
    private val assets: ChatAssetRepository,
    private val isFailureLatched: (ChatAssetKey) -> Boolean,
) : CharacterStyle() {
    private var imageHandle: Any? = null
    private var imageShader: Shader? = null
    private val gradientShader: Shader? by lazy(LazyThreadSafetyMode.NONE, ::createGradientShader)

    override fun updateDrawState(textPaint: TextPaint) {
        textPaint.clearShadowLayer()
        val imageUrl = paintSpec.imageUrl?.takeIf { it.isNotBlank() }
        if (imageUrl != null) {
            val key = ChatAssetKey(imageUrl)
            val handle = if (isFailureLatched(key)) {
                null
            } else {
                (assets.peek(key) as? ChatAssetState.Ready)?.image
            }
            if (handle !== imageHandle) {
                imageHandle = handle
                val drawable = handle?.newDrawable()
                if (handle != null && drawable == null) assets.retryIfDrawableUnavailable(key)
                imageShader = (drawable as? BitmapDrawable)?.bitmap?.let { bitmap ->
                    android.graphics.BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                }
            }
            imageShader?.let {
                textPaint.shader = it
                applyShadow(textPaint)
                return
            }
        }
        textPaint.shader = gradientShader
        if (paintSpec.colors.size == 1) textPaint.color = paintSpec.colors.single()
        applyShadow(textPaint)
    }

    private fun createGradientShader(): Shader? = when {
        paintSpec.colors.size >= 2 -> {
            val shader = if (paintSpec.type == "RADIAL_GRADIENT") {
                android.graphics.RadialGradient(
                    140f,
                    14f,
                    140f,
                    paintSpec.colors.toIntArray(),
                    paintSpec.colorPositions.takeIf { it.size == paintSpec.colors.size }?.toFloatArray(),
                    if (paintSpec.repeat) Shader.TileMode.REPEAT else Shader.TileMode.CLAMP,
                )
            } else {
                LinearGradient(
                    0f,
                    0f,
                    280f,
                    0f,
                    paintSpec.colors.toIntArray(),
                    paintSpec.colorPositions.takeIf { it.size == paintSpec.colors.size }?.toFloatArray(),
                    if (paintSpec.repeat) Shader.TileMode.REPEAT else Shader.TileMode.CLAMP,
                ).also { value ->
                    paintSpec.angle?.let { angle ->
                        value.setLocalMatrix(android.graphics.Matrix().apply {
                            setRotate((angle - 90).toFloat(), 140f, 14f)
                        })
                    }
                }
            }
            shader
        }
        else -> null
    }

    private fun applyShadow(textPaint: TextPaint) {
        paintSpec.shadows.lastOrNull()?.let { shadow ->
            textPaint.setShadowLayer(shadow.radius, shadow.xOffset, shadow.yOffset, shadow.color)
        }
    }
}

private class ChatAssetSpan(
    private val spec: ChatAssetSpec,
    private val fallback: String,
    private val layerSpecs: List<ChatAssetSpec>,
    private val drawableFor: (ChatAssetSpec) -> Drawable?,
    private val renderState: () -> ChatAssetRenderState,
    private val fallbackMode: ChatAssetFallbackMode,
    private val scratch: TextPaint,
    private val effectTime: (() -> Long?)?,
    private val placeSprite: (AtlasSprite, Int, Int) -> Boolean,
) : ReplacementSpan() {
    private val compositionWidth = spec.compositionWidth
    private val compositionHeight = spec.compositionHeight
    private val resolvedDrawables = arrayOfNulls<Drawable>(layerSpecs.size)

    override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        val failedWithFallback = fallbackMode != ChatAssetFallbackMode.NONE &&
            renderState() == ChatAssetRenderState.FAILED
        if (fm != null && !failedWithFallback) {
            val height = compositionHeight
            val currentHeight = fm.descent - fm.ascent
            if (height > currentHeight) {
                val extra = height - currentHeight
                val above = extra / 2
                val below = extra - above
                fm.ascent -= above
                fm.top = fm.ascent
                fm.descent += below
                fm.bottom = fm.descent
            }
        }
        return if (failedWithFallback) {
            fallbackWidth(paint)
        } else {
            compositionWidth
        }
    }

    override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        when (renderState()) {
            ChatAssetRenderState.PENDING -> {
                if (fallbackMode == ChatAssetFallbackMode.TEXT_WHILE_LOADING) {
                    drawPendingFallback(canvas, x, top, bottom, paint)
                }
            }
            ChatAssetRenderState.FAILED if fallbackMode == ChatAssetFallbackMode.NONE -> return
            ChatAssetRenderState.READY -> drawReady(canvas, x, top, bottom)
            ChatAssetRenderState.FAILED -> drawFallback(canvas, x, top, bottom, paint)
        }
    }

    /** Keeps a pending image readable without changing its final reserved width. */
    private fun drawPendingFallback(canvas: Canvas, x: Float, top: Int, bottom: Int, paint: Paint) {
        val pendingPaint = fallbackPaint(paint).apply {
            alpha = (paint.alpha * PENDING_FALLBACK_ALPHA).roundToInt()
            textAlign = Paint.Align.CENTER
        }
        val label = TextUtils.ellipsize(
            fallback.trim().ifEmpty { "…" },
            pendingPaint,
            compositionWidth.toFloat(),
            TextUtils.TruncateAt.END,
        )
        val baseline = (top + bottom) / 2f - (pendingPaint.ascent() + pendingPaint.descent()) / 2f
        canvas.drawText(label.toString(), x + compositionWidth / 2f, baseline, pendingPaint)
    }

    private fun drawReady(canvas: Canvas, x: Float, top: Int, bottom: Int) {
        for (index in layerSpecs.indices) {
            resolvedDrawables[index] = drawableFor(layerSpecs[index]) ?: return
        }
        val centerX = x + compositionWidth / 2f
        val centerY = (top + bottom) / 2f
        for (index in layerSpecs.indices) {
            val layerSpec = layerSpecs[index]
            val drawable = resolvedDrawables[index] ?: return
            val width = layerSpec.displayWidth
            val height = if (layerSpec.effects and FfzEffects.SPIN != 0 && width < layerSpec.computedWidth) {
                (layerSpec.targetHeight * width / layerSpec.computedWidth).coerceAtLeast(1)
            } else layerSpec.targetHeight
            val left = (centerX - width / 2f).roundToInt()
            val layerTop = (centerY - height / 2f).roundToInt()
            // Repeated emotes share a drawable within the row. Move the canvas instead
            // of invalidating its bounds at every occurrence on every animation frame.
            drawable.setChatBounds(layerSpec.computedWidth, layerSpec.targetHeight)
            if (drawable is AtlasSprite && canvas.isHardwareAccelerated) {
                if (layerSpecs.size == 1 && layerSpec.effects == 0) {
                    if (placeSprite(drawable, left, layerTop)) continue
                    // A swipe temporarily draws the whole row inline. The empty sprite
                    // layer already falls back to row invalidation until the next draw.
                } else {
                    // This sprite may also occur standalone in the same row.
                    drawable.layerOnly = false
                }
            }
            val saveCount = canvas.save()
            canvas.translate(left.toFloat(), layerTop.toFloat())
            if (layerSpec.effects == 0) {
                drawable.draw(canvas)
            } else {
                canvas.scale(1f, height.toFloat() / layerSpec.targetHeight)
                FfzEffectRenderer.draw(canvas, drawable, layerSpec.effects, width, layerSpec.targetHeight, effectTime?.invoke())
            }
            canvas.restoreToCount(saveCount)
        }
    }

    private fun drawFallback(canvas: Canvas, x: Float, top: Int, bottom: Int, paint: Paint) {
        val centerY = (top + bottom) / 2f
        val label = fallback.trim().ifEmpty { "?" }
        val fallbackPaint = fallbackPaint(paint)
        val reservedWidth = fallbackPaint.measureText(label).roundToInt()
        fallbackPaint.style = Paint.Style.FILL
        fallbackPaint.textAlign = Paint.Align.CENTER
        val baseline = centerY - (fallbackPaint.ascent() + fallbackPaint.descent()) / 2f
        canvas.drawText(label, x + reservedWidth / 2f, baseline, fallbackPaint)
    }

    private fun fallbackWidth(paint: Paint): Int = fallbackPaint(paint)
        .measureText(fallback.trim().ifEmpty { "?" })
        .roundToInt()

    private fun fallbackPaint(paint: Paint): TextPaint = scratch.apply {
        set(paint)
        textSize = min(
            paint.textSize.takeIf { it > 0f } ?: Float.MAX_VALUE,
            (compositionHeight * 0.5f).coerceAtLeast(8f),
        )
    }

    private companion object {
        const val PENDING_FALLBACK_ALPHA = 0.62f
    }
}

/** Match the space reserved by inline emotes without clipping taller fonts or media. */
private class TimelineLineHeight(private val minimum: Int) : android.text.style.LineHeightSpan {
    override fun chooseHeight(text: CharSequence, start: Int, end: Int, spanstartv: Int, v: Int, fm: Paint.FontMetricsInt) {
        val extra = minimum - (fm.descent - fm.ascent)
        if (extra <= 0) return
        fm.ascent -= extra / 2
        fm.descent += extra - extra / 2
        fm.top = minOf(fm.top, fm.ascent)
        fm.bottom = maxOf(fm.bottom, fm.descent)
    }
}
