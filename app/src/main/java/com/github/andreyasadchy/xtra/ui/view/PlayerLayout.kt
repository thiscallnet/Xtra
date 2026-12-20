package com.github.andreyasadchy.xtra.ui.view

import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import kotlin.math.roundToInt

class PlayerLayout : FrameLayout {

    constructor(context: Context) : super(context)
    constructor(context: Context, attrs: AttributeSet) : super(context, attrs)
    constructor(context: Context, attrs: AttributeSet, defStyleAttr: Int) : super(context, attrs, defStyleAttr)

    var isPortrait = false

    var interactionLocked = false

    /** The only descendant that may receive touch input while interactionLocked. */
    var interactionUnlockView: View? = null

    private val unlockHitRect = Rect()
    private var unlockGesture = false

    private fun boundedDesiredSize(desired: Int, measureSpec: Int): Int {
        val safeDesired = desired.coerceAtLeast(0)
        return when (MeasureSpec.getMode(measureSpec)) {
            MeasureSpec.UNSPECIFIED -> safeDesired
            else -> safeDesired.coerceAtMost(MeasureSpec.getSize(measureSpec))
        }
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (!interactionLocked) {
            unlockGesture = false
            return super.onInterceptTouchEvent(event)
        }

        // Once the controller has auto-hidden, let the player receive a tap so it
        // can reveal the unlock button again. While the button is visible, keep
        // every other control behind the lock.
        if (interactionUnlockView?.isShown != true) {
            unlockGesture = false
            return false
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                unlockGesture = isInsideUnlockView(event)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                unlockGesture = false
            }
        }

        return !unlockGesture
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        return if (interactionLocked) {
            true
        } else {
            super.onTouchEvent(event)
        }
    }

    private fun isInsideUnlockView(event: MotionEvent): Boolean {
        val unlockView = interactionUnlockView
            ?.takeIf { it.isShown }
            ?: return false

        unlockView.getDrawingRect(unlockHitRect)
        offsetDescendantRectToMyCoords(unlockView, unlockHitRect)
        val minimumTarget = (48f * resources.displayMetrics.density).roundToInt()
        if (unlockHitRect.width() < minimumTarget || unlockHitRect.height() < minimumTarget) {
            val centerX = unlockHitRect.centerX()
            val centerY = unlockHitRect.centerY()
            val width = maxOf(unlockHitRect.width(), minimumTarget)
            val height = maxOf(unlockHitRect.height(), minimumTarget)
            unlockHitRect.set(
                centerX - width / 2,
                centerY - height / 2,
                centerX + (width + 1) / 2,
                centerY + (height + 1) / 2,
            )
        }

        return unlockHitRect.contains(
            event.x.toInt(),
            event.y.toInt(),
        )
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (!isPortrait) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        // Measuring at full screen height first makes every clock tick lay out
        // the video, controls and overlays for two different viewports.
        val playerWidth = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY) {
            MeasureSpec.getSize(widthMeasureSpec)
        } else {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            measuredWidth
        }
        val desiredHeight = (playerWidth / (16f / 9f)).toInt()
        val playerHeight = boundedDesiredSize(desiredHeight, heightMeasureSpec)
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(playerHeight, MeasureSpec.EXACTLY))
    }
}
