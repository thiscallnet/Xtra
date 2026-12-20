package com.github.andreyasadchy.xtra.ui.player.hud

import android.content.Context
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import java.util.IdentityHashMap
import kotlin.math.roundToInt

class HudElementFrame @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {
    companion object {
        const val MIN_PRESENTATION_SCALE = 0.0001f
    }

    private var geometry: ResolvedHudElement? = null
    private var active = false
    private var interactionBlocked = false
    private var touchTarget: View? = null
    private var touchDownX = 0f
    private var touchDownY = 0f
    private var touchMoved = false
    private var longPressTriggered = false
    private var longPressTarget: View? = null
    private var compositeTouchTarget: View? = null
    private val baselineMetrics = IdentityHashMap<View, PresentationMetrics>()
    private val canonicalMetrics = IdentityHashMap<View, PresentationMetrics>()
    private val canonicalCompoundDrawableMetrics = IdentityHashMap<TextView, CompoundDrawableMetrics>()

    private data class CompoundDrawableMetrics(
        val drawables: Array<Drawable?>,
        val bounds: Array<Rect?>,
        val padding: Int,
    )

    private data class PresentationMetrics(
        val textSize: Float?,
        val maxWidth: Int?,
        val layoutWidth: Int?,
        val layoutHeight: Int?,
        val minimumWidth: Int,
        val minimumHeight: Int,
        val padding: IntArray,
        val margin: IntArray?,
        val iconSize: Int?,
        val iconPadding: Int?,
    )

    init {
        clipChildren = false
        clipToPadding = false
        isFocusable = false
    }

    fun setActive(value: Boolean) {
        active = value
        alpha = if (value) 1f else 0f
        updateAccessibilityImportance()
        // The frame owns hit geometry, but focus belongs to the actionable child.
        // Keeping the frame unfocusable also prevents Android's default focus
        // highlight from drawing a stray shape at the frame origin.
        isFocusable = false
        if (!value) {
            removeCallbacks(longPressAction)
            longPressTarget = null
            longPressTriggered = false
            touchTarget = null
            compositeTouchTarget = null
        }
    }

    fun isActive(): Boolean = active

    /** Hides every actionable descendant while the player interaction lock is on. */
    fun setInteractionBlocked(value: Boolean) {
        interactionBlocked = value
        updateAccessibilityImportance()
    }

    fun setGeometry(value: ResolvedHudElement?) {
        if (geometry == value) return
        geometry = value
        if (!isInLayout) requestLayout()
    }

    fun naturalVisualSize(): HudSize = HudSize(measuredContentWidth().toFloat(), measuredContentHeight().toFloat())

    fun measureNatural(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        getChildAt(0)?.let { child ->
            measureChildWithMargins(child, widthMeasureSpec, 0, heightMeasureSpec, 0)
        }
    }

    fun measureNaturalAtPresentationScale(
        scale: Float,
        widthMeasureSpec: Int,
        heightMeasureSpec: Int,
    ): HudSize {
        resetPresentationMetrics()
        return try {
            applyPresentationScale(scale)
            measureNatural(widthMeasureSpec, heightMeasureSpec)
            naturalVisualSize()
        } finally {
            resetPresentationMetrics()
        }
    }

    fun hitRect(): HudRect? = geometry?.hitRect

    fun visualRect(): HudRect? = geometry?.visualRect

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val resolved = geometry
        if (resolved == null) {
            val child = getChildAt(0)
            if (child != null) {
                measureChildWithMargins(child, widthMeasureSpec, 0, heightMeasureSpec, 0)
                setMeasuredDimension(
                    resolveSize(child.measuredWidth, widthMeasureSpec),
                    resolveSize(child.measuredHeight, heightMeasureSpec),
                )
            } else {
                setMeasuredDimension(0, 0)
            }
            return
        }

        val visualWidth = resolved.visualRect.width.roundToInt().coerceAtLeast(0)
        val visualHeight = resolved.visualRect.height.roundToInt().coerceAtLeast(0)
        val child = getChildAt(0)
        if (child != null) {
            child.measure(
                MeasureSpec.makeMeasureSpec(visualWidth, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(visualHeight, MeasureSpec.EXACTLY),
            )
        }
        setMeasuredDimension(
            resolved.hitRect.width.roundToInt().coerceAtLeast(1),
            resolved.hitRect.height.roundToInt().coerceAtLeast(1),
        )
    }

    /**
     * Restores the canonical XML presentation before natural measurement.
     *
     * Geometry is resolved from canonical content sizes. Presentation scale is
     * applied only after the engine has returned its visual rectangle, so a
     * previous slider change can never feed back into the next measurement.
     */
    fun resetPresentationMetrics() {
        val child = getChildAt(0) ?: return
        captureBaseline(child)
        captureCompoundDrawableMetrics(child)
        restoreCanonical(child)
    }

    /** Records the current unscaled, orientation-specific presentation state. */
    fun captureCanonicalPresentationMetrics() {
        val child = getChildAt(0) ?: return
        captureBaseline(child)
        captureCanonical(child)
    }

    /** Applies scale to the actual content metrics, without view transforms. */
    fun applyPresentationScale(scale: Float) {
        val child = getChildAt(0) ?: return
        captureBaseline(child)
        val effectiveScale = scale.coerceAtLeast(MIN_PRESENTATION_SCALE)
        applyScale(child, effectiveScale)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val child = getChildAt(0) ?: return
        val resolved = geometry
        val childLeft = if (resolved == null) 0 else {
            (resolved.visualRect.left - resolved.hitRect.left).roundToInt()
        }
        val childTop = if (resolved == null) 0 else {
            (resolved.visualRect.top - resolved.hitRect.top).roundToInt()
        }
        child.layout(childLeft, childTop, childLeft + child.measuredWidth, childTop + child.measuredHeight)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (!active) return false
        if (isCompositeFrame()) {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                compositeTouchTarget = findLocalTouchTarget(event.x, event.y)
            }
            compositeTouchTarget?.let { target ->
                val handled = dispatchToLocalTarget(target, event)
                if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    compositeTouchTarget = null
                }
                if (handled || event.actionMasked != MotionEvent.ACTION_DOWN) return true
                compositeTouchTarget = null
            }
        }
        return super.dispatchTouchEvent(event)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!active) return false
        val child = touchTarget ?: if (isCompositeFrame()) {
            null
        } else {
            getSingleClickableChild(getChildAt(0))
        }
        if (child == null) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchTarget = child
                touchDownX = event.x
                touchDownY = event.y
                touchMoved = false
                longPressTriggered = false
                longPressTarget = child
                removeCallbacks(longPressAction)
                if (child.isLongClickable) {
                    postDelayed(longPressAction, ViewConfiguration.getLongPressTimeout().toLong())
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
                if (!touchMoved &&
                    (event.x - touchDownX) * (event.x - touchDownX) +
                    (event.y - touchDownY) * (event.y - touchDownY) > slop * slop
                ) {
                    touchMoved = true
                    removeCallbacks(longPressAction)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPressAction)
                val shouldClick = !touchMoved &&
                    !longPressTriggered &&
                    event.x >= 0f && event.x <= width &&
                    event.y >= 0f && event.y <= height &&
                    child.isEnabled && child.isShown
                touchTarget = null
                longPressTarget = null
                touchMoved = false
                longPressTriggered = false
                if (shouldClick) child.performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPressAction)
                touchTarget = null
                longPressTarget = null
                touchMoved = false
                longPressTriggered = false
                return true
            }
        }
        return false
    }

    /** Invokes the actionable child when a control is reached from overflow. */
    fun performAction(): Boolean {
        if (interactionBlocked) return false
        return actionTarget()?.performClick() == true
    }

    fun actionContentDescription(): CharSequence? = clickableChildren()
        .firstOrNull()
        ?.contentDescription

    fun isActionEnabled(): Boolean = !interactionBlocked && actionTarget() != null

    private fun updateAccessibilityImportance() {
        importantForAccessibility = if (!active || interactionBlocked) {
            IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        } else {
            // The frame is only geometry. Its actionable child remains in the
            // accessibility tree and owns the label/action semantics.
            IMPORTANT_FOR_ACCESSIBILITY_NO
        }
    }

    private fun actionTarget(): View? = clickableChildren()
        // Overflow invokes controls omitted from the visible HUD. Child visibility
        // still defines availability, but the frame and HUD may be hidden.
        .firstOrNull { it.isEnabled }

    private val longPressAction = Runnable {
        val target = longPressTarget
        if (active && !touchMoved && target != null && target.isEnabled && target.isShown) {
            longPressTriggered = target.performLongClick()
        }
    }

    private fun clickableChildren(): List<View> = buildList {
        collectClickableChildren(getChildAt(0), this)
    }

    private fun getSingleClickableChild(view: View?): View? {
        val clickable = mutableListOf<View>()
        collectClickableChildren(view, clickable)
        return clickable.singleOrNull()
    }

    private fun isCompositeFrame(): Boolean = tag as? String == HudElementId.STREAM_INFO.name

    private fun findLocalTouchTarget(x: Float, y: Float): View? {
        val candidates = mutableListOf<View>()
        collectClickableChildren(getChildAt(0), candidates)
        return candidates
            .asSequence()
            .filter { it.isEnabled && it.isShown }
            .mapNotNull { target ->
                val rect = Rect()
                target.getDrawingRect(rect)
                offsetDescendantRectToMyCoords(target, rect)
                // Composite metadata targets are dispatched only inside their
                // actual visible rectangle. No neighboring text inherits an
                // invisible touch expansion.
                if (rect.contains(x.roundToInt(), y.roundToInt())) target else null
            }
            .minByOrNull { target ->
                val rect = Rect()
                target.getDrawingRect(rect)
                offsetDescendantRectToMyCoords(target, rect)
                (rect.centerX() - x).let { dx ->
                    val dy = rect.centerY() - y
                    dx * dx + dy * dy
                }
            }
    }

    private fun dispatchToLocalTarget(target: View, event: MotionEvent): Boolean {
        val location = descendantOffset(target)
        val copy = MotionEvent.obtain(event)
        copy.offsetLocation(-location.first, -location.second)
        val handled = target.dispatchTouchEvent(copy)
        copy.recycle()
        return handled
    }

    private fun descendantOffset(target: View): Pair<Float, Float> {
        var current: View = target
        var x = 0f
        var y = 0f
        while (current !== this) {
            x += current.left - current.scrollX
            y += current.top - current.scrollY
            current = current.parent as? View ?: break
        }
        return x to y
    }

    private fun collectClickableChildren(view: View?, result: MutableList<View>) {
        if (view == null || view.visibility != VISIBLE) return
        if (view.hasOnClickListeners() || view.isLongClickable || view is androidx.mediarouter.app.MediaRouteButton) {
            result += view
            return
        }
        if (view is android.view.ViewGroup) {
            for (index in 0 until view.childCount) {
                collectClickableChildren(view.getChildAt(index), result)
            }
        }
    }

    private fun measuredContentWidth(): Int = getChildAt(0)?.measuredWidth ?: 0

    private fun measuredContentHeight(): Int = getChildAt(0)?.measuredHeight ?: 0

    private fun captureBaseline(view: View) {
        if (!baselineMetrics.containsKey(view)) {
            val margins = (view.layoutParams as? MarginLayoutParams)?.let {
                intArrayOf(it.leftMargin, it.topMargin, it.rightMargin, it.bottomMargin)
            }
            baselineMetrics[view] = PresentationMetrics(
                textSize = (view as? TextView)?.textSize,
                maxWidth = (view as? TextView)?.maxWidth,
                layoutWidth = view.layoutParams?.width,
                layoutHeight = view.layoutParams?.height,
                minimumWidth = view.minimumWidth,
                minimumHeight = view.minimumHeight,
                padding = intArrayOf(view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom),
                margin = margins,
                iconSize = (view as? MaterialButton)?.iconSize,
                iconPadding = (view as? MaterialButton)?.iconPadding,
            )
        }
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) captureBaseline(view.getChildAt(index))
        }
    }

    private fun restoreBaseline(view: View) {
        val metrics = canonicalMetrics[view] ?: baselineMetrics[view]
        if (metrics != null) {
            (view as? TextView)?.let { text ->
                metrics.textSize?.let { text.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, it) }
                metrics.maxWidth?.let { if (text.maxWidth != it) text.maxWidth = it }
            }
            view.layoutParams?.let { params ->
                val width = metrics.layoutWidth ?: params.width
                val height = metrics.layoutHeight ?: params.height
                val sizeChanged = params.width != width || params.height != height
                val margins = metrics.margin
                val marginsChanged = params is MarginLayoutParams && margins != null &&
                    params.updateMargins(margins[0], margins[1], margins[2], margins[3])
                if (sizeChanged || marginsChanged) {
                    params.width = width
                    params.height = height
                    view.layoutParams = params
                }
            }
            if (view.minimumWidth != metrics.minimumWidth) view.minimumWidth = metrics.minimumWidth
            if (view.minimumHeight != metrics.minimumHeight) view.minimumHeight = metrics.minimumHeight
            view.setPadding(
                metrics.padding[0],
                metrics.padding[1],
                metrics.padding[2],
                metrics.padding[3],
            )
            (view as? MaterialButton)?.let { button ->
                metrics.iconSize?.let { button.iconSize = it }
                metrics.iconPadding?.let { button.iconPadding = it }
            }
        }
        restoreCompoundDrawableMetrics(view)
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) restoreBaseline(view.getChildAt(index))
        }
    }

    private fun restoreCanonical(view: View) = restoreBaseline(view)

    private fun captureCanonical(view: View) {
        canonicalMetrics[view] = metricsFor(view)
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) captureCanonical(view.getChildAt(index))
        }
    }

    private fun metricsFor(view: View): PresentationMetrics {
        val margins = (view.layoutParams as? MarginLayoutParams)?.let {
            intArrayOf(it.leftMargin, it.topMargin, it.rightMargin, it.bottomMargin)
        }
        return PresentationMetrics(
            textSize = (view as? TextView)?.textSize,
            maxWidth = (view as? TextView)?.maxWidth,
            layoutWidth = view.layoutParams?.width,
            layoutHeight = view.layoutParams?.height,
            minimumWidth = view.minimumWidth,
            minimumHeight = view.minimumHeight,
            padding = intArrayOf(view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom),
            margin = margins,
            iconSize = (view as? MaterialButton)?.iconSize,
            iconPadding = (view as? MaterialButton)?.iconPadding,
        )
    }

    private fun MarginLayoutParams.updateMargins(left: Int, top: Int, right: Int, bottom: Int): Boolean {
        if (leftMargin == left && topMargin == top && rightMargin == right && bottomMargin == bottom) return false
        setMargins(left, top, right, bottom)
        return true
    }

    private fun applyScale(view: View, scale: Float) {
        val metrics = canonicalMetrics[view] ?: baselineMetrics[view]
        if (metrics != null) {
            val width = (metrics.minimumWidth * scale).roundToInt().coerceAtLeast(0)
            val height = (metrics.minimumHeight * scale).roundToInt().coerceAtLeast(0)
            if (view.minimumWidth != width) view.minimumWidth = width
            if (view.minimumHeight != height) view.minimumHeight = height
        }
        val text = view as? TextView
        if (text != null) {
            text.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, text.textSize * scale)
            if (text.maxWidth != Int.MAX_VALUE) {
                val width = (text.maxWidth * scale).roundToInt().coerceAtLeast(1)
                if (text.maxWidth != width) text.maxWidth = width
            }
            val compoundMetrics = canonicalCompoundDrawableMetrics[text]
            val drawables = text.compoundDrawablesRelative
            if (compoundMetrics != null && sameCompoundDrawables(compoundMetrics.drawables, drawables)) {
                val scaledPadding = (compoundMetrics.padding * scale).roundToInt().coerceAtLeast(0)
                if (text.compoundDrawablePadding != scaledPadding) {
                    text.compoundDrawablePadding = scaledPadding
                }
                var boundsChanged = false
                drawables.forEachIndexed { index, drawable ->
                    val canonicalBounds = compoundMetrics.bounds[index]
                    if (drawable != null && canonicalBounds != null) {
                        val scaledBounds = Rect(
                            (canonicalBounds.left * scale).roundToInt(),
                            (canonicalBounds.top * scale).roundToInt(),
                            (canonicalBounds.right * scale).roundToInt(),
                            (canonicalBounds.bottom * scale).roundToInt(),
                        )
                        if (drawable.bounds != scaledBounds) {
                            drawable.bounds = scaledBounds
                            boundsChanged = true
                        }
                    }
                }
                if (boundsChanged) {
                    text.setCompoundDrawablesRelative(drawables[0], drawables[1], drawables[2], drawables[3])
                }
            }
        }
        view.setPadding(
            (view.paddingLeft * scale).roundToInt(),
            (view.paddingTop * scale).roundToInt(),
            (view.paddingRight * scale).roundToInt(),
            (view.paddingBottom * scale).roundToInt(),
        )
        (view as? MaterialButton)?.let { button ->
            button.iconSize = (button.iconSize * scale).roundToInt().coerceAtLeast(1)
            button.iconPadding = (button.iconPadding * scale).roundToInt().coerceAtLeast(0)
        }
        (view.layoutParams as? MarginLayoutParams)?.let { params ->
            var changed = params.updateMargins(
                (params.leftMargin * scale).roundToInt(),
                (params.topMargin * scale).roundToInt(),
                (params.rightMargin * scale).roundToInt(),
                (params.bottomMargin * scale).roundToInt(),
            )
            if (view.id == com.github.andreyasadchy.xtra.R.id.channelAvatar) {
                val width = (params.width * scale).roundToInt().coerceAtLeast(1)
                val height = (params.height * scale).roundToInt().coerceAtLeast(1)
                changed = changed || width != params.width || height != params.height
                params.width = width
                params.height = height
            }
            if (changed) view.layoutParams = params
        }
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) applyScale(view.getChildAt(index), scale)
        }
    }

    private fun captureCompoundDrawableMetrics(view: View) {
        if (view is TextView) {
            val drawables = view.compoundDrawablesRelative
            if (drawables.none { it != null }) {
                canonicalCompoundDrawableMetrics.remove(view)
            } else {
                val previous = canonicalCompoundDrawableMetrics[view]
                if (previous == null || !sameCompoundDrawables(previous.drawables, drawables)) {
                    val bounds = arrayOfNulls<Rect>(drawables.size)
                    drawables.forEachIndexed { index, drawable ->
                        if (drawable != null) {
                            val previousIndex = previous?.drawables?.indexOfFirst { it === drawable } ?: -1
                            bounds[index] = previous?.bounds?.getOrNull(previousIndex)?.let { Rect(it) }
                                ?: Rect(drawable.bounds)
                        }
                    }
                    canonicalCompoundDrawableMetrics[view] = CompoundDrawableMetrics(
                        drawables = drawables.copyOf(),
                        bounds = bounds,
                        padding = previous?.padding ?: view.compoundDrawablePadding,
                    )
                }
            }
        }
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) captureCompoundDrawableMetrics(view.getChildAt(index))
        }
    }

    private fun restoreCompoundDrawableMetrics(view: View) {
        val text = view as? TextView ?: return
        val metrics = canonicalCompoundDrawableMetrics[text] ?: return
        val drawables = text.compoundDrawablesRelative
        if (!sameCompoundDrawables(metrics.drawables, drawables)) return
        if (text.compoundDrawablePadding != metrics.padding) text.compoundDrawablePadding = metrics.padding
        var boundsChanged = false
        drawables.forEachIndexed { index, drawable ->
            val bounds = metrics.bounds[index]
            if (drawable != null && bounds != null && drawable.bounds != bounds) {
                drawable.bounds = Rect(bounds)
                boundsChanged = true
            }
        }
        if (boundsChanged) {
            text.setCompoundDrawablesRelative(drawables[0], drawables[1], drawables[2], drawables[3])
        }
    }

    private fun sameCompoundDrawables(
        first: Array<Drawable?>,
        second: Array<Drawable?>,
    ): Boolean = first.size == second.size && first.indices.all { first[it] === second[it] }
}
