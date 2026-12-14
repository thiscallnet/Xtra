package com.github.andreyasadchy.xtra.ui.statistics

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.withStyledAttributes
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.util.viewingstats.TimelineWatchTotal
import com.google.android.material.color.MaterialColors
import java.text.DateFormat
import java.util.Date
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Small dependency-free interactive timeline. The repository supplies
 * explicit local-time buckets; this view only handles rendering and pointer
 * selection/scrubbing.
 */
@SuppressLint("ResourceType")
class ViewingActivityChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private val bars = Paint(Paint.ANTI_ALIAS_FLAG)
    private val selectedBar = Paint(Paint.ANTI_ALIAS_FLAG)
    private val baseline = Paint(Paint.ANTI_ALIAS_FLAG)
    private val marker = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val calloutText = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val calloutBackground = Paint(Paint.ANTI_ALIAS_FLAG)
    private val visibleChartBounds = Rect()
    private val bucketRect = RectF()
    private val calloutRect = RectF()
    private data class AxisTick(
        val text: String,
        val centerX: Float,
        val left: Float,
        val right: Float,
    )

    private var buckets: List<TimelineWatchTotal> = emptyList()
    private var selectedIndex = -1
    private var axisTicks: List<AxisTick>? = null
    private var shortDateFormat = DateFormat.getDateInstance(DateFormat.SHORT)
    private var selectedTitle = ""
    private var selectedValue = ""
    private var dragging = false
    private var horizontalGesture = false
    private var moved = false
    private var downX = 0f
    private var downY = 0f
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

    var onBucketSelected: ((index: Int, bucket: TimelineWatchTotal) -> Unit)? = null

    init {
        context.withStyledAttributes(attrs, intArrayOf(android.R.attr.colorAccent, android.R.attr.textColorSecondary)) {
            bars.color = getColor(0, 0xff6750a4.toInt())
            selectedBar.color = lighten(getColor(0, 0xff6750a4.toInt()))
            baseline.color = getColor(1, 0xff777777.toInt())
            marker.color = getColor(0, 0xff6750a4.toInt())
            label.color = baseline.color
        }
        calloutText.color = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface)
        calloutBackground.color = MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorSurfaceContainerHighest,
        )
        setWillNotDraw(false)
        isClickable = true
        isFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        minimumHeight = (148 * resources.displayMetrics.density).toInt()
    }

    fun setBuckets(value: List<TimelineWatchTotal>) {
        buckets = value
        axisTicks = null
        shortDateFormat = DateFormat.getDateInstance(DateFormat.SHORT)
        selectedIndex = selectedIndex.coerceIn(-1, value.lastIndex)
        updateContentDescription()
        invalidate()
    }

    fun setSelectedIndex(index: Int) {
        val next = index.coerceIn(-1, buckets.lastIndex)
        if (next == selectedIndex) return
        selectedIndex = next
        updateContentDescription()
        invalidate()
    }

    fun selectedBucket(): TimelineWatchTotal? = buckets.getOrNull(selectedIndex)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        axisTicks = null
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        axisTicks = null
        shortDateFormat = DateFormat.getDateInstance(DateFormat.SHORT)
        updateContentDescription()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (buckets.isEmpty() || width <= 0 || height <= 0) return

        val density = resources.displayMetrics.density
        val left = density * 8f
        val right = width - density * 8f
        val top = density * 28f
        val bottom = height - density * 26f
        val chartHeight = max(1f, bottom - top)
        val maxValue = buckets.maxOfOrNull { it.watchedMs } ?: 0L
        val bucketWidth = (right - left) / buckets.size.coerceAtLeast(1)
        val gap = minOf(density * 3f, bucketWidth * 0.25f)

        baseline.strokeWidth = density
        canvas.drawLine(left, bottom, right, bottom, baseline)
        label.textSize = spToPx(10f)
        val singleBucketBarWidth = if (buckets.size == 1) {
            minOf(bucketWidth - gap * 2f, density * 48f)
        } else {
            0f
        }
        buckets.forEachIndexed { index, bucket ->
            val xStart: Float
            val xEnd: Float
            if (buckets.size == 1) {
                val bucketCenter = left + (index + 0.5f) * bucketWidth
                xStart = bucketCenter - singleBucketBarWidth / 2f
                xEnd = bucketCenter + singleBucketBarWidth / 2f
            } else {
                xStart = left + index * bucketWidth + gap
                xEnd = left + (index + 1) * bucketWidth - gap
            }
            val ratio = if (maxValue > 0L) bucket.watchedMs.toDouble() / maxValue else 0.0
            val yStart = bottom - (chartHeight * ratio).toFloat()
            bucketRect.set(xStart, yStart, maxOf(xStart + 1f, xEnd), bottom)
            canvas.drawRoundRect(
                bucketRect,
                density * 2f,
                density * 2f,
                if (index == selectedIndex) selectedBar else bars,
            )
        }

        val ticks = axisTicks ?: buildAxisTicks(left, right, bucketWidth).also { axisTicks = it }
        val labelBaseline = height - density * 8f
        ticks.forEach { tick -> canvas.drawText(tick.text, tick.centerX, labelBaseline, label) }

        buckets.getOrNull(selectedIndex)?.let {
            val x = left + (selectedIndex + 0.5f) * bucketWidth
            marker.strokeWidth = density * 1.5f
            canvas.drawLine(x, top, x, bottom, marker)
            calloutText.textSize = spToPx(11f)
            val fontMetrics = calloutText.fontMetrics
            val lineHeight = fontMetrics.bottom - fontMetrics.top
            val verticalPadding = density * 4f
            val lineGap = density * 2f
            val boxHeight = verticalPadding * 2f + lineHeight * 2f + lineGap
            val hasVisibleChartBounds = getLocalVisibleRect(visibleChartBounds)
            val calloutMargin = density * 2f
            val desiredBoxTop = calloutMargin
            val minimumBoxTop = visibleChartBounds.top + calloutMargin
            val maximumBoxTop = visibleChartBounds.bottom - boxHeight - calloutMargin
            val boxTop = if (
                hasVisibleChartBounds && maximumBoxTop >= minimumBoxTop
            ) {
                desiredBoxTop.coerceIn(minimumBoxTop, maximumBoxTop)
            } else {
                desiredBoxTop
            }
            if (boxTop + boxHeight > height) return@let

            val availableWidth = (right - left).coerceAtLeast(0f)
            if (availableWidth <= 0f) return@let
            val horizontalPadding = density * 10f
            val availableTextWidth = (availableWidth - horizontalPadding * 2f).coerceAtLeast(0f)
            if (availableTextWidth <= 0f) return@let

            val displayTitle = TextUtils.ellipsize(
                selectedTitle,
                calloutText,
                availableTextWidth,
                TextUtils.TruncateAt.END,
            ).toString()
            val displayValue = TextUtils.ellipsize(
                selectedValue,
                calloutText,
                availableTextWidth,
                TextUtils.TruncateAt.END,
            ).toString()
            val textWidth = max(calloutText.measureText(displayTitle), calloutText.measureText(displayValue))
            val boxWidth = min(textWidth + horizontalPadding * 2f, availableWidth)
            val boxLeft = (x - boxWidth / 2f).coerceIn(left, right - boxWidth)
            val titleBaseline = boxTop + verticalPadding - fontMetrics.top
            val valueBaseline = titleBaseline + lineHeight + lineGap
            calloutRect.set(boxLeft, boxTop, boxLeft + boxWidth, boxTop + boxHeight)
            canvas.drawRoundRect(calloutRect, density * 6f, density * 6f, calloutBackground)
            canvas.drawText(displayTitle, boxLeft + boxWidth / 2f, titleBaseline, calloutText)
            canvas.drawText(displayValue, boxLeft + boxWidth / 2f, valueBaseline, calloutText)
        }
    }

    private fun buildAxisTicks(left: Float, right: Float, bucketWidth: Float): List<AxisTick> {
        val labelStep = max(1, ceil(buckets.size / 6f).toInt())
        val labelIndices = (0..buckets.lastIndex step labelStep).toMutableList()
        if (buckets.lastIndex !in labelIndices) labelIndices += buckets.lastIndex
        val axisTicks = mutableListOf<AxisTick>()
        val dateFormat = shortDateFormat
        val labelSpacing = resources.displayMetrics.density * 4f
        labelIndices.forEach { index ->
            val text = formatAxisDateLabel(buckets[index], dateFormat)
            val textWidth = label.measureText(text)
            if (textWidth > right - left) return@forEach
            val halfTextWidth = textWidth / 2f
            val bucketCenter = left + (index + 0.5f) * bucketWidth
            val centerX = bucketCenter.coerceIn(left + halfTextWidth, right - halfTextWidth)
            val tick = AxisTick(text, centerX, centerX - halfTextWidth, centerX + halfTextWidth)
            val terminalTick = index == buckets.lastIndex
            while (terminalTick && axisTicks.lastOrNull()?.let { tick.left < it.right + labelSpacing } == true) {
                axisTicks.removeAt(axisTicks.lastIndex)
            }
            if (axisTicks.lastOrNull()?.let { tick.left < it.right + labelSpacing } != true) {
                axisTicks += tick
            }
        }
        return axisTicks
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (buckets.isEmpty()) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = true
                horizontalGesture = false
                moved = false
                downX = event.x
                downY = event.y
                // Let the parent decide whether a vertical scroll should win.
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging) return false
                if (!horizontalGesture) {
                    val deltaX = event.x - downX
                    val deltaY = event.y - downY
                    if (kotlin.math.abs(deltaX) > touchSlop || kotlin.math.abs(deltaY) > touchSlop) {
                        moved = true
                        if (kotlin.math.abs(deltaX) > kotlin.math.abs(deltaY)) {
                            horizontalGesture = true
                            parent?.requestDisallowInterceptTouchEvent(true)
                        } else {
                            // A vertical gesture belongs to the scrolling page.
                            dragging = false
                            parent?.requestDisallowInterceptTouchEvent(false)
                            return false
                        }
                    }
                }
                if (horizontalGesture) selectAt(event.x)
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (dragging && (!moved || horizontalGesture)) {
                    selectAt(event.x)
                    performClick()
                }
                dragging = false
                horizontalGesture = false
                moved = false
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                dragging = false
                horizontalGesture = false
                moved = false
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return true
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (buckets.isNotEmpty()) {
            val index = when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> if (selectedIndex < 0) buckets.lastIndex else (selectedIndex - 1).coerceAtLeast(0)
                KeyEvent.KEYCODE_DPAD_RIGHT -> if (selectedIndex < 0) 0 else (selectedIndex + 1).coerceAtMost(buckets.lastIndex)
                else -> null
            }
            if (index != null) {
                selectIndex(index)
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean {
        val nextIndex = when (action) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ->
                (if (selectedIndex < 0) 0 else selectedIndex + 1).takeIf { it <= buckets.lastIndex }
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD ->
                (if (selectedIndex < 0) buckets.lastIndex else selectedIndex - 1).takeIf { it >= 0 }
            else -> null
        }
        return if (nextIndex != null) {
            selectIndex(nextIndex)
            true
        } else {
            super.performAccessibilityAction(action, arguments)
        }
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isScrollable = buckets.size > 1
        if (buckets.size > 1) {
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        }
    }

    override fun performClick(): Boolean {
        super.performClick()
        if (selectedIndex < 0 && buckets.isNotEmpty()) selectIndex(0)
        return true
    }

    private fun selectAt(x: Float) {
        val left = resources.displayMetrics.density * 8f
        val right = width - left
        val index = (((x - left) / ((right - left) / buckets.size))
            .toInt())
            .coerceIn(0, buckets.lastIndex)
        selectIndex(index)
    }

    private fun selectIndex(index: Int) {
        if (index == selectedIndex || buckets.isEmpty()) return
        selectedIndex = index
        updateContentDescription()
        invalidate()
        onBucketSelected?.invoke(index, buckets[index])
    }

    private fun updateContentDescription() {
        contentDescription = when (val selected = buckets.getOrNull(selectedIndex)) {
            null -> if (buckets.isEmpty()) {
                context.getString(R.string.statistics_chart_empty_description)
            } else {
                context.getString(R.string.statistics_chart_description, buckets.size, formatDuration(buckets.sumOf { it.watchedMs }))
            }
            else -> {
                val date = formatDateLabel(selected, shortDateFormat)
                val duration = formatDuration(selected.watchedMs)
                selectedTitle = date
                selectedValue = duration
                if (selected.sessionCount == 1 && resources.configuration.locales[0]?.language == "en") {
                    context.getString(R.string.statistics_chart_selected_description_singular, date, duration)
                } else {
                    context.getString(
                        R.string.statistics_chart_selected_description,
                        date,
                        duration,
                        selected.sessionCount,
                    )
                }
            }
        }
    }

    private fun formatDateLabel(
        bucket: TimelineWatchTotal,
        dateFormat: DateFormat,
    ): String {
        val first = dateFormat.format(Date(bucket.startAt))
        val last = dateFormat.format(Date((bucket.endAt - 1L).coerceAtLeast(bucket.startAt)))
        return if (first == last) first else context.getString(R.string.statistics_chart_date_range, first, last)
    }

    private fun formatAxisDateLabel(bucket: TimelineWatchTotal, dateFormat: DateFormat): String =
        dateFormat.format(Date(bucket.startAt))

    private fun spToPx(sizeSp: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sizeSp, resources.displayMetrics)

    private fun formatDuration(milliseconds: Long): String {
        val minutes = milliseconds.coerceAtLeast(0L) / 60_000L
        val hours = minutes / 60L
        return when {
            hours > 0L -> context.getString(R.string.statistics_duration_hours, hours, minutes % 60L)
            minutes > 0L -> context.getString(R.string.statistics_duration_minutes, minutes)
            else -> context.getString(R.string.statistics_duration_less_than_minute)
        }
    }

    private fun lighten(color: Int): Int {
        val red = ((color shr 16) and 0xff).coerceAtMost(255)
        val green = ((color shr 8) and 0xff).coerceAtMost(255)
        val blue = (color and 0xff).coerceAtMost(255)
        return android.graphics.Color.rgb(
            (red + 255) / 2,
            (green + 255) / 2,
            (blue + 255) / 2,
        )
    }
}
