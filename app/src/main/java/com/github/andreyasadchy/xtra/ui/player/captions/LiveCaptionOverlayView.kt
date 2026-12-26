package com.github.andreyasadchy.xtra.ui.player.captions

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.Gravity
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import android.util.Log
import com.github.andreyasadchy.xtra.BuildConfig
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * A fixed-width, two-row roll-up caption window. Rows are left-aligned inside the window so
 * words append without shifting earlier text, and each row carries its own tight background.
 * Complete rows roll upward one at a time.
 */
class LiveCaptionOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {
    private val preferences = context.prefs()
    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            C.PLAYER_LIVE_CAPTION_POSITION_CENTER_X,
            C.PLAYER_LIVE_CAPTION_POSITION_CENTER_Y,
            C.PLAYER_LIVE_CAPTION_POSITION_X,
            C.PLAYER_LIVE_CAPTION_POSITION_Y -> applySavedPosition()
            C.PLAYER_LIVE_CAPTION_BACKGROUND,
            C.PLAYER_LIVE_CAPTION_BACKGROUND_COLOR,
            C.PLAYER_LIVE_CAPTION_TEXT_COLOR,
            C.PLAYER_LIVE_CAPTION_FONT,
            C.PLAYER_LIVE_CAPTION_FONT_SIZE,
            C.PLAYER_LIVE_CAPTION_OPACITY -> {
                currentStyle = null
                applyStyle(LiveCaptionStyle.from(context))
                post { reflowVisibleLines() }
            }
            C.PLAYER_LIVE_CAPTION_WIDTH -> {
                requestLayout()
                post { reflowVisibleLines() }
            }
        }
    }
    private data class CaptionUpdate(
        val lines: List<String>,
        val lineShiftToken: Long,
        val style: LiveCaptionStyle,
    )

    private val topLine = createLineView()
    private val bottomLine = createLineView()
    private val incomingLine = createLineView().apply { visibility = View.INVISIBLE }
    private val lineViews = listOf(topLine, bottomLine, incomingLine)
    private var lineBackgrounds: List<GradientDrawable?> = listOf(null, null, null)

    /** Receives a pixel measurer so the caption text state breaks rows exactly where this view would. */
    var onLineMeasurerChanged: (((String) -> Boolean) -> Unit)? = null
        set(value) {
            field = value
            measurerKey = null
            post { publishMeasurer() }
        }
    private var measurerKey: String? = null
    private var textScale = 1f
    private var fadingOut = false
    private var rollTarget: CaptionUpdate? = null

    private var currentLines = listOf("", "")
    private var rawLines = listOf("", "")
    private var currentLineShiftToken = 0L
    private var currentStyle: LiveCaptionStyle? = null
    private var animationRunning = false
    private var pendingUpdate: CaptionUpdate? = null
    private var positioning = false
    private var positioningUpdate: CaptionUpdate? = null
    private var dragStartRawX = 0f
    private var dragStartRawY = 0f
    private var dragStartTranslationX = 0f
    private var dragStartTranslationY = 0f

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(event: MotionEvent): Boolean = true

            override fun onLongPress(event: MotionEvent) {
                beginPositioning(event.rawX, event.rawY)
            }
        },
    )

    init {
        clipChildren = true
        clipToPadding = true
        setPadding(0, dp(4), 0, dp(4))
        addView(topLine)
        addView(bottomLine)
        addView(incomingLine)
        isClickable = true
        isLongClickable = true
        setOnTouchListener { _, event ->
            gestureDetector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    if (positioning) {
                        updatePosition(event.rawX, event.rawY)
                    }
                }
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL -> {
                    if (positioning) {
                        finishPositioning(commit = event.actionMasked == MotionEvent.ACTION_UP)
                        return@setOnTouchListener true
                    }
                }
            }
            positioning || event.actionMasked != MotionEvent.ACTION_UP
        }
        visibility = View.GONE
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        preferences.registerOnSharedPreferenceChangeListener(preferenceListener)
        applySavedPosition()
    }

    fun submitCaption(text: String, lineShiftToken: Long) {
        val normalizedLines = text
            .lineSequence()
            .map(String::trim)
            .filter(String::isNotEmpty)
            .toList()
            .takeLast(2)
            .let { lines ->
                when (lines.size) {
                    0 -> listOf("", "")
                    1 -> listOf("", lines[0])
                    else -> lines
                }
            }
        val update = CaptionUpdate(
            lines = normalizedLines,
            lineShiftToken = lineShiftToken,
            style = LiveCaptionStyle.from(context),
        )
        if (BuildConfig.DEBUG) Log.d("LiveCaptionOverlay", "caption_received attached=${windowToken != null} size=${width}x$height visible=$visibility nonEmpty=${normalizedLines.any(String::isNotBlank)} parent=${(parent as? View)?.width}x${(parent as? View)?.height}")
        if (positioning) {
            // Keep the visible phrase stable while the user drags it. Apply only
            // the newest worker result when the gesture ends.
            positioningUpdate = update
        } else if (normalizedLines.all(String::isBlank)) {
            fadeOutAndClear()
        } else if (animationRunning) {
            if (!absorbIntoRoll(update)) pendingUpdate = update
        } else {
            applyUpdate(update)
        }
    }

    fun clearCaption() {
        pendingUpdate = null
        rollTarget = null
        animate().cancel()
        fadingOut = false
        alpha = 1f
        cancelLineAnimations()
        animationRunning = false
        currentLines = listOf("", "")
        rawLines = listOf("", "")
        topLine.text = ""
        bottomLine.text = ""
        incomingLine.text = ""
        incomingLine.visibility = View.INVISIBLE
        refreshLineBackgrounds()
        contentDescription = null
        visibility = View.GONE
    }

    private fun fadeOutAndClear() {
        if (visibility != View.VISIBLE) {
            clearCaption()
            return
        }
        if (fadingOut) return
        fadingOut = true
        pendingUpdate = null
        animate().cancel()
        animate().alpha(0f).setDuration(FADE_OUT_MS).withEndAction { clearCaption() }.start()
    }

    private fun showPanel() {
        if (fadingOut) {
            animate().cancel()
            fadingOut = false
            alpha = 1f
        }
        if (visibility != View.VISIBLE) {
            alpha = 0f
            visibility = View.VISIBLE
            animate().alpha(1f).setDuration(FADE_IN_MS).start()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        updateTextScale(widthMeasureSpec, heightMeasureSpec)
        val lineHeight = ceil(topLine.paint.fontMetrics.run { descent - ascent }).toInt()
        val desiredHeight = paddingTop + paddingBottom + lineHeight * 2
        val availableWidth = MeasureSpec.getSize(widthMeasureSpec)
        val widthFraction = captionWidthFraction(availableWidth)
        val desiredWidth = if (availableWidth > 0) {
            (availableWidth * widthFraction).toInt()
        } else {
            dp(320)
        }
        val resolvedWidth = resolveSize(desiredWidth, widthMeasureSpec)
        val resolvedHeight = resolveSize(desiredHeight, heightMeasureSpec)
        val rowHeight = ((resolvedHeight - paddingTop - paddingBottom) / 2).coerceAtLeast(1)
        lineViews.forEach { line ->
            line.layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, rowHeight).apply {
                gravity = Gravity.START
            }
        }
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(resolvedWidth, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(resolvedHeight, MeasureSpec.EXACTLY),
        )
        if (measurerKeyFor(resolvedWidth) != measurerKey) post { publishMeasurer() }
    }

    /** Text follows the video height, like YouTube: bigger in fullscreen, smaller in a portrait player. */
    private fun updateTextScale(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val availableWidth = MeasureSpec.getSize(widthMeasureSpec)
        val availableHeight = MeasureSpec.getSize(heightMeasureSpec)
        if (availableWidth <= 0 || availableHeight <= 0) return
        val videoHeight = minOf(availableHeight.toFloat(), availableWidth * 9f / 16f)
        val scale = (videoHeight / dp(REFERENCE_VIDEO_HEIGHT_DP)).coerceIn(MIN_TEXT_SCALE, MAX_TEXT_SCALE)
        if (scale != textScale) {
            textScale = scale
            currentStyle?.let(::applyTextSize)
        }
    }

    private fun applyTextSize(style: LiveCaptionStyle) {
        lineViews.forEach { it.textSize = style.fontSizeSp * textScale }
    }

    private fun measurerKeyFor(panelWidth: Int): String {
        val textWidth = panelWidth - paddingLeft - paddingRight - topLine.paddingLeft - topLine.paddingRight
        return "${topLine.textSize}|$textWidth|${currentStyle?.fontFamily}"
    }

    private fun publishMeasurer() {
        val listener = onLineMeasurerChanged ?: return
        if (width <= 0) return
        val key = measurerKeyFor(width)
        if (key == measurerKey) return
        measurerKey = key
        val maxWidth = captionContentWidth()
        // A private copy: the live paint is mutated on the main thread, the measurer runs on the worker.
        val paint = Paint(topLine.paint)
        listener { paint.measureText(it) <= maxWidth }
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        resetLinePositions()
        applySavedPosition()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (changed) applySavedPosition()
    }

    override fun onDetachedFromWindow() {
        preferences.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        cancelLineAnimations()
        super.onDetachedFromWindow()
    }

    private fun applyUpdate(update: CaptionUpdate) {
        applyStyle(update.style)
        val fittedUpdate = update.copy(lines = fitCaptionLines(update.lines))
        showPanel()
        if (BuildConfig.DEBUG) Log.d("LiveCaptionOverlay", "overlay_rendered attached=${windowToken != null} size=${width}x$height visible=$visibility")

        val shouldRoll = fittedUpdate.lineShiftToken != currentLineShiftToken &&
            currentLines[1].isNotBlank() &&
            currentLines[1] == fittedUpdate.lines[0] &&
            fittedUpdate.style.animationDurationMs > 0L &&
            height > 0

        if (shouldRoll) {
            rawLines = update.lines
            animateLineRoll(fittedUpdate)
        } else {
            rawLines = update.lines
            currentLines = fittedUpdate.lines
            currentLineShiftToken = fittedUpdate.lineShiftToken
            topLine.text = fittedUpdate.lines[0]
            bottomLine.text = fittedUpdate.lines[1]
            incomingLine.visibility = View.INVISIBLE
            refreshLineBackgrounds()
            resetLinePositions()
            updateAccessibilityText()
        }
    }

    /** A partial that only grows the incoming row is shown live instead of waiting for the roll to end. */
    private fun absorbIntoRoll(update: CaptionUpdate): Boolean {
        val target = rollTarget ?: return false
        if (update.style != currentStyle || update.lineShiftToken != target.lineShiftToken) return false
        val fitted = update.copy(lines = fitCaptionLines(update.lines))
        if (fitted.lines[0] != target.lines[0]) return false
        rollTarget = fitted
        rawLines = update.lines
        incomingLine.text = fitted.lines[1]
        refreshLineBackgrounds()
        return true
    }

    private fun animateLineRoll(update: CaptionUpdate) {
        animationRunning = true
        rollTarget = update
        val rowHeight = contentRowHeight().toFloat()
        incomingLine.text = update.lines[1]
        incomingLine.visibility = View.VISIBLE
        incomingLine.alpha = 0f
        refreshLineBackgrounds()
        incomingLine.translationY = rowHeight * 2f

        topLine.animate()
            .translationY(-rowHeight)
            .alpha(0f)
            .setDuration(update.style.animationDurationMs)
            .start()
        bottomLine.animate()
            .translationY(0f)
            .setDuration(update.style.animationDurationMs)
            .start()
        incomingLine.animate()
            .translationY(rowHeight)
            .alpha(1f)
            .setDuration(update.style.animationDurationMs)
            .withEndAction {
                val target = rollTarget ?: update
                rollTarget = null
                currentLines = target.lines
                currentLineShiftToken = target.lineShiftToken
                topLine.text = target.lines[0]
                bottomLine.text = target.lines[1]
                incomingLine.text = ""
                incomingLine.visibility = View.INVISIBLE
                refreshLineBackgrounds()
                animationRunning = false
                resetLinePositions()
                updateAccessibilityText()
                pendingUpdate?.also {
                    pendingUpdate = null
                    applyUpdate(it)
                }
            }
            .start()
    }

    private fun applyStyle(style: LiveCaptionStyle) {
        if (style == currentStyle) return
        currentStyle = style
        // Keep the panel itself transparent. YouTube-style captions have a
        // small background behind each rendered line, not a wide empty box.
        background = null
        val typeface = if (style.fontFamily == "system") {
            Typeface.DEFAULT
        } else {
            Typeface.create(style.fontFamily, Typeface.NORMAL)
        }
        lineViews.forEach { line ->
            line.typeface = typeface
            line.setTextColor(withOpacity(style.textColor, style.opacity))
        }
        applyTextSize(style)
        lineBackgrounds = lineViews.map {
            if (Color.alpha(style.backgroundColor) == 0) {
                null
            } else {
                GradientDrawable().apply {
                    setColor(withOpacity(style.backgroundColor, style.opacity))
                    cornerRadius = dp(2).toFloat()
                }
            }
        }
        refreshLineBackgrounds(style)
        requestLayout()
    }

    private fun applySavedPosition() {
        val parent = parent as? android.view.ViewGroup ?: return
        if (width == 0 || height == 0 || parent.width == 0 || parent.height == 0) {
            // The overlay starts GONE and can be measured before its parent has a
            // size. Retrying with post() here creates an unbounded main-thread loop
            // until captions become visible. onSizeChanged/onLayout call this again
            // once both dimensions are available.
            return
        }
        if (!preferences.contains(C.PLAYER_LIVE_CAPTION_POSITION_CENTER_X) ||
            !preferences.contains(C.PLAYER_LIVE_CAPTION_POSITION_CENTER_Y)
        ) {
            translationX = 0f
            translationY = 0f
            return
        }
        translationX = LiveCaptionPosition.translationForCenter(
            preferences.getFloat(C.PLAYER_LIVE_CAPTION_POSITION_CENTER_X, 0.5f),
            parent.width,
            left,
            width,
        ).coerceIn(-left.toFloat(), (parent.width - right).toFloat())
        translationY = LiveCaptionPosition.translationForCenter(
            preferences.getFloat(C.PLAYER_LIVE_CAPTION_POSITION_CENTER_Y, 0.5f),
            parent.height,
            top,
            height,
        ).coerceIn(-top.toFloat(), (parent.height - bottom).toFloat())
    }

    private fun beginPositioning(rawX: Float, rawY: Float) {
        if (positioning || visibility != View.VISIBLE) return
        parent?.requestDisallowInterceptTouchEvent(true)
        positioning = true
        positioningUpdate = null
        cancelLineAnimations()
        animationRunning = false
        rollTarget = null
        dragStartRawX = rawX
        dragStartRawY = rawY
        dragStartTranslationX = translationX
        dragStartTranslationY = translationY
        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        contentDescription = context.getString(R.string.live_caption_positioning)
    }

    private fun updatePosition(rawX: Float, rawY: Float) {
        val parent = parent as? android.view.ViewGroup ?: return
        translationX = (dragStartTranslationX + rawX - dragStartRawX).coerceIn(
            -left.toFloat(),
            (parent.width - right).toFloat(),
        )
        translationY = (dragStartTranslationY + rawY - dragStartRawY).coerceIn(
            -top.toFloat(),
            (parent.height - bottom).toFloat(),
        )
    }

    private fun finishPositioning(commit: Boolean) {
        parent?.requestDisallowInterceptTouchEvent(false)
        val parent = parent as? android.view.ViewGroup
        if (!commit) {
            applySavedPosition()
        } else if (parent != null && parent.width > 0 && parent.height > 0) {
            preferences.edit()
                .putFloat(
                    C.PLAYER_LIVE_CAPTION_POSITION_CENTER_X,
                    LiveCaptionPosition.normalizedCenterForTranslation(
                        translationX,
                        parent.width,
                        left,
                        width,
                    ),
                )
                .putFloat(
                    C.PLAYER_LIVE_CAPTION_POSITION_CENTER_Y,
                    LiveCaptionPosition.normalizedCenterForTranslation(
                        translationY,
                        parent.height,
                        top,
                        height,
                    ),
                )
                .apply()
        }
        positioning = false
        positioningUpdate?.also {
            positioningUpdate = null
            if (it.lines.all(String::isBlank)) clearCaption() else applyUpdate(it)
        }
        updateAccessibilityText()
    }

    private fun resetLinePositions() {
        val rowHeight = contentRowHeight()
        lineViews.forEach { line ->
            line.layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, rowHeight).apply {
                gravity = Gravity.START
            }
            line.alpha = 1f
        }
        topLine.translationY = 0f
        bottomLine.translationY = rowHeight.toFloat()
        incomingLine.translationY = rowHeight * 2f
    }

    private fun contentRowHeight(): Int = ((height - paddingTop - paddingBottom) / 2).coerceAtLeast(1)

    private fun cancelLineAnimations() {
        lineViews.forEach { it.animate().cancel() }
    }

    private fun updateAccessibilityText() {
        contentDescription = currentLines.filter(String::isNotBlank).joinToString(" ")
    }

    private fun createLineView(): TextView = TextView(context).apply {
        setTextColor(android.graphics.Color.WHITE)
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        includeFontPadding = false
        maxLines = 1
        // The caption state already constrains the rolling window by words.
        // TextView ellipsizing would replace the last spoken word with "…" on
        // narrow displays, which is especially confusing for live speech.
        ellipsize = null
        setPadding(dp(8), 0, dp(8), 0)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    /** "Auto" is a narrower window on wide (landscape) players, where full-width lines are hard to track. */
    private fun captionWidthFraction(parentWidth: Int): Float = preferences
        .getString(C.PLAYER_LIVE_CAPTION_WIDTH, "auto")
        ?.toFloatOrNull()
        ?.div(100f)
        ?.coerceIn(0.5f, 1f)
        ?: if (parentWidth > dp(WIDE_PLAYER_DP)) 0.7f else 0.92f

    private fun captionContentWidth(): Float {
        val parentWidth = (parent as? ViewGroup)?.width ?: width
        val panelWidth = if (parentWidth > 0) {
            parentWidth * captionWidthFraction(parentWidth)
        } else {
            width.toFloat()
        }
        val textPadding = topLine.paddingLeft + topLine.paddingRight
        return (panelWidth - textPadding).coerceAtLeast(1f)
    }

    /** Wraps all words in order and keeps only the last two complete display rows. */
    private fun fitCaptionLines(lines: List<String>): List<String> {
        val maxWidth = captionContentWidth()
        val wrapped = lines.flatMap { line -> fitCaptionLineRows(line, maxWidth) }

        return wrapped.takeLast(2).let { result ->
            when (result.size) {
                0 -> listOf("", "")
                1 -> listOf("", result[0])
                else -> result
            }
        }
    }

    /** Fits one state-machine row without borrowing space from the next row. */
    private fun fitCaptionLineRows(line: String, maxWidth: Float): List<String> {
        val wrapped = mutableListOf<String>()
        var current = ""

        fun flush() {
            if (current.isNotEmpty()) {
                wrapped += current
                current = ""
            }
        }

        line.trim().split(Regex("\\s+"))
            .filter(String::isNotEmpty)
            .forEach { word ->
                if (topLine.paint.measureText(word) <= maxWidth) {
                    val candidate = if (current.isEmpty()) word else "$current $word"
                    if (current.isNotEmpty() && topLine.paint.measureText(candidate) > maxWidth) {
                        flush()
                        current = word
                    } else {
                        current = candidate
                    }
                } else {
                    // A URL or other single long token must not be accepted as
                    // an unmeasurable line. Split it deterministically instead.
                    flush()
                    var remainder = word
                    while (remainder.isNotEmpty()) {
                        val count = topLine.paint.breakText(remainder, true, maxWidth, null)
                            .coerceAtLeast(1)
                        wrapped += remainder.take(count)
                        remainder = remainder.drop(count)
                    }
                }
            }
        flush()
        return wrapped
    }

    private fun reflowVisibleLines() {
        if (rawLines.all(String::isBlank)) return
        currentLines = fitCaptionLines(rawLines)
        topLine.text = currentLines[0]
        bottomLine.text = currentLines[1]
        refreshLineBackgrounds()
        requestLayout()
    }

    private fun withOpacity(color: Int, opacity: Float): Int = Color.argb(
        (Color.alpha(color) * opacity).roundToInt().coerceIn(0, 255),
        Color.red(color),
        Color.green(color),
        Color.blue(color),
    )

    private fun refreshLineBackgrounds(style: LiveCaptionStyle? = currentStyle) {
        if (style == null) return
        lineViews.forEachIndexed { index, line ->
            line.background = if (line.text.isNullOrBlank()) null else lineBackgrounds[index]
        }
    }

    private companion object {
        const val FADE_IN_MS = 120L
        const val FADE_OUT_MS = 200L
        const val REFERENCE_VIDEO_HEIGHT_DP = 280
        const val MIN_TEXT_SCALE = 0.9f
        const val MAX_TEXT_SCALE = 1.4f
        const val WIDE_PLAYER_DP = 600
    }
}
