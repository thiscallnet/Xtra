package com.github.andreyasadchy.xtra.ui.player.hud

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.github.andreyasadchy.xtra.R
import com.google.android.material.button.MaterialButton
import kotlin.math.roundToInt

class HudTimelineContent @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : ViewGroup(context, attrs) {
    private val density = resources.displayMetrics.density
    // VOD labels stay in the fixed timeline chrome. The live/replay status is a
    // separate movable HUD element owned by PlayerHudLayout.
    private val labelWidth = (72f * density).roundToInt().coerceAtLeast(1)
    private val previewGap = (4f * density).roundToInt()
    // The whole 48dp timeline is the touch target. Media3 places the visible
    // bar at the bottom of that view; keeping the view full-height prevents
    // the old translated 18dp lane from lifting the purple line off the edge.
    private var liveRewindEnabled = false
    private var liveRewindPreviewFraction: Float? = null
    private var scrubPreview: TextView? = null
    private var mutedSegmentSkipButton: MaterialButton? = null
    private var mutedSegmentRange: MutedSegmentRange? = null
    private var skipMutedSegmentAction: ((MutedSegmentRange) -> Unit)? = null

    init {
        clipChildren = false
        clipToPadding = false
    }

    override fun onFinishInflate() {
        super.onFinishInflate()
        scrubPreview = TextView(context).apply {
            setTextColor(0xFFFFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            includeFontPadding = false
            isSingleLine = true
            setPadding(
                (8f * density).roundToInt(),
                (5f * density).roundToInt(),
                (8f * density).roundToInt(),
                (5f * density).roundToInt(),
            )
            background = GradientDrawable().apply {
                setColor(0xE61A1820.toInt())
                cornerRadius = 6f * density
            }
            elevation = 4f * density
            visibility = GONE
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        addView(scrubPreview)

        mutedSegmentSkipButton = MaterialButton(context).apply {
            text = context.getString(R.string.player_skip_muted_segment)
            contentDescription = context.getString(R.string.player_skip_muted_segment)
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(0xFFFFFFFF.toInt())
            backgroundTintList = ColorStateList.valueOf(0xFFB3261E.toInt())
            cornerRadius = (16f * density).roundToInt()
            insetTop = 0
            insetBottom = 0
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = (32f * density).roundToInt()
            setPadding(
                (12f * density).roundToInt(),
                0,
                (12f * density).roundToInt(),
                0,
            )
            visibility = GONE
            setOnClickListener {
                mutedSegmentRange?.let { range -> skipMutedSegmentAction?.invoke(range) }
            }
        }
        addView(mutedSegmentSkipButton)
    }

    /** Finite playback starts without labels until the duration is known. */
    fun setTimeLabels(finite: Boolean, durationMs: Long) {
        val visibility = if (finite && durationMs > 0L) VISIBLE else GONE
        findViewById<TextView>(R.id.position).visibility = visibility
        findViewById<TextView>(R.id.duration).visibility = visibility
    }

    fun setLiveRewindEnabled(enabled: Boolean): Boolean {
        if (liveRewindEnabled == enabled) return false
        liveRewindEnabled = enabled
        if (enabled) setMutedSegmentSkipRange(null)
        if (!enabled) clearLiveRewindPreview()
        findViewById<TextView>(com.github.andreyasadchy.xtra.R.id.position)?.let { position ->
            position.gravity = Gravity.CENTER
            position.setPadding(0, 0, 0, 0)
        }
        findViewById<TextView>(com.github.andreyasadchy.xtra.R.id.duration)?.let { duration ->
            duration.gravity = Gravity.CENTER
            duration.setPadding(0, 0, 0, 0)
        }
        requestLayout()
        return true
    }

    internal fun setMutedSegmentSkipRange(range: MutedSegmentRange?) {
        if (mutedSegmentRange == range &&
            mutedSegmentSkipButton?.visibility == if (range == null) GONE else VISIBLE
        ) return
        mutedSegmentRange = range
        mutedSegmentSkipButton?.visibility = if (range == null) GONE else VISIBLE
        requestLayout()
    }

    internal fun setOnSkipMutedSegment(action: ((MutedSegmentRange) -> Unit)?) {
        skipMutedSegmentAction = action
    }

    fun setLiveRewindPreview(text: CharSequence, fraction: Float) {
        val preview = scrubPreview ?: return
        val nextFraction = fraction.coerceIn(0f, 1f)
        if (preview.text != text) preview.text = text
        val changed = liveRewindPreviewFraction != nextFraction || preview.visibility != VISIBLE
        liveRewindPreviewFraction = nextFraction
        preview.visibility = VISIBLE
        if (changed) requestLayout() else invalidate()
    }

    fun clearLiveRewindPreview() {
        liveRewindPreviewFraction = null
        scrubPreview?.let { preview ->
            if (preview.visibility != GONE) {
                preview.visibility = GONE
                requestLayout()
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec).coerceAtLeast(1)
        val height = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
            MeasureSpec.getSize(heightMeasureSpec)
        } else {
            (HudDefaultLayout.TIMELINE_TOUCH_TARGET_HEIGHT * resources.displayMetrics.density)
                .roundToInt().coerceAtLeast(1)
        }
        val position = findViewById<View>(com.github.andreyasadchy.xtra.R.id.position)
        val duration = findViewById<View>(com.github.andreyasadchy.xtra.R.id.duration)
        val bottom = findViewById<View>(com.github.andreyasadchy.xtra.R.id.bottomLayout)
        val preview = scrubPreview
        val skipButton = mutedSegmentSkipButton
        // Labels and the time bar share the complete touch-height view. The
        // time bar itself owns the bottom drawable position through Media3's
        // bar_gravity attribute.
        val labelHeight = height

        if (liveRewindEnabled) {
            position?.measure(
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY),
            )
            duration?.measure(
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY),
            )
            bottom?.measure(
                MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY),
            )
        } else {
            val showLabels =
                position?.visibility == View.VISIBLE ||
                    duration?.visibility == View.VISIBLE
            val labelSlotWidth = if (showLabels) labelWidth else 0
            position?.measure(
                MeasureSpec.makeMeasureSpec(labelSlotWidth, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(labelHeight, MeasureSpec.EXACTLY),
            )
            duration?.measure(
                MeasureSpec.makeMeasureSpec(labelSlotWidth, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(labelHeight, MeasureSpec.EXACTLY),
            )
            bottom?.measure(
                MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY),
            )
        }
        if (preview?.visibility == VISIBLE) {
            preview.measure(
                MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.AT_MOST),
            )
        } else {
            preview?.measure(
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY),
            )
        }
        if (skipButton?.visibility == VISIBLE) {
            skipButton.measure(
                MeasureSpec.makeMeasureSpec((width - 16f * density).roundToInt().coerceAtLeast(1), MeasureSpec.AT_MOST),
                MeasureSpec.makeMeasureSpec((40f * density).roundToInt(), MeasureSpec.AT_MOST),
            )
        } else {
            skipButton?.measure(
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY),
            )
        }
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child !== position && child !== duration && child !== bottom && child !== preview && child !== skipButton) {
                measureChildWithMargins(child, widthMeasureSpec, 0, heightMeasureSpec, 0)
            }
        }
        setMeasuredDimension(resolveSize(width, widthMeasureSpec), resolveSize(height, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val position = findViewById<View>(com.github.andreyasadchy.xtra.R.id.position)
        val duration = findViewById<View>(com.github.andreyasadchy.xtra.R.id.duration)
        val timeline = findViewById<View>(com.github.andreyasadchy.xtra.R.id.bottomLayout)
        val preview = scrubPreview
        val skipButton = mutedSegmentSkipButton
        if (liveRewindEnabled) {
            timeline?.layout(0, 0, width, height)
            position?.layout(0, 0, 0, 0)
            duration?.layout(0, 0, 0, 0)
            preview?.let { bubble ->
                val fraction = liveRewindPreviewFraction ?: 0.5f
                val bubbleCenter = width * fraction
                val bubbleLeft = (bubbleCenter - bubble.measuredWidth / 2f)
                    .roundToInt()
                    .coerceIn(0, (width - bubble.measuredWidth).coerceAtLeast(0))
                val bubbleTop = height - bubble.measuredHeight - previewGap
                bubble.layout(
                    bubbleLeft,
                    bubbleTop,
                    bubbleLeft + bubble.measuredWidth,
                    bubbleTop + bubble.measuredHeight,
                )
            }
        } else {
            position?.layout(0, 0, position.measuredWidth, height)
            duration?.layout(width - duration.measuredWidth, 0, width, height)
            timeline?.layout(0, 0, width, height)
            preview?.layout(0, 0, 0, 0)
        }
        if (skipButton?.visibility == VISIBLE) {
            val fraction = mutedSegmentRange?.centerFraction ?: 0.5f
            val centerX = width * fraction
            val horizontalInset = (8f * density).roundToInt()
            val maxLeft = (width - skipButton.measuredWidth - horizontalInset).coerceAtLeast(horizontalInset)
            val left = (centerX - skipButton.measuredWidth / 2f)
                .roundToInt()
                .coerceIn(horizontalInset, maxLeft)
            skipButton.layout(
                left,
                0,
                left + skipButton.measuredWidth,
                skipButton.measuredHeight,
            )
        } else {
            skipButton?.layout(0, 0, 0, 0)
        }
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child !== position && child !== duration && child !== timeline && child !== preview && child !== skipButton) {
                child.layout(0, 0, child.measuredWidth, child.measuredHeight)
            }
        }
    }

    override fun generateDefaultLayoutParams(): LayoutParams =
        MarginLayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)

    override fun generateLayoutParams(attrs: AttributeSet): LayoutParams =
        MarginLayoutParams(context, attrs)

    override fun generateLayoutParams(params: ViewGroup.LayoutParams): LayoutParams =
        MarginLayoutParams(params)

    override fun checkLayoutParams(params: ViewGroup.LayoutParams): Boolean =
        params is MarginLayoutParams
}
