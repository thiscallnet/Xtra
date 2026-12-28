package com.github.andreyasadchy.xtra.ui.main

import android.content.Context
import android.graphics.Canvas
import android.graphics.drawable.ColorDrawable
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.constraintlayout.widget.ConstraintLayout
import com.github.andreyasadchy.xtra.BuildConfig
import com.github.andreyasadchy.xtra.R

/** Keep the feed laid out and attached during playback, but omit covered siblings
 * from the window display list. A SurfaceView alone is never proof of coverage. */
class PlaybackRootLayout(context: Context, attrs: AttributeSet? = null) : ConstraintLayout(context, attrs) {
    private var covered = false
    private var suppressedFill: ColorDrawable? = null

    private fun updateWindowFill(hide: Boolean) {
        if (hide) {
            val fill = background as? ColorDrawable ?: return
            if (fill.alpha != 255 || fill.isStateful) return
            fill.mutate()
            suppressedFill = fill
            fill.alpha = 0
        } else {
            suppressedFill?.alpha = 255
            suppressedFill = null
        }
    }

    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        val next = playerCoversWindow()
        if (next != covered) {
            covered = next
            updateWindowFill(next)
            // Child opacity and transforms can change without re-recording this parent.
            invalidate()
            if (BuildConfig.PERF_DIAGNOSTICS) android.util.Log.d("PlaybackDraw", "covered=$next")
        }
        true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnPreDrawListener(preDraw)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnPreDrawListener(preDraw)
        covered = false
        updateWindowFill(false)
        super.onDetachedFromWindow()
    }

    private fun View.fillsParent(parent: ViewGroup) =
        visibility == VISIBLE && alpha == 1f && animation == null && matrix.isIdentity &&
            left == 0 && top == 0 && width == parent.width && height == parent.height &&
            scrollX == 0 && scrollY == 0 && clipBounds == null && !clipToOutline

    internal fun playerCoversWindow(): Boolean {
        if (width <= 0 || height <= 0 || childCount == 0) return false
        val container = getChildAt(childCount - 1) as? ViewGroup ?: return false
        if (container.id != R.id.playerContainer || container.z < 0f || container.childCount != 1 || !container.fillsParent(this)) return false
        val player = container.getChildAt(0)
        return player.id == R.id.playerBackground && player.isOpaque && player.fillsParent(container)
    }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        if (covered && child.z == 0f && child.animation == null && child.id != R.id.playerContainer) {
            when (child.id) {
                R.id.appBackgroundImage, R.id.appBackgroundScrim, R.id.navHostFragment,
                R.id.navBarContainer, R.id.tvNavigationContainer -> return false
            }
        }
        return super.drawChild(canvas, child, drawingTime)
    }
}
