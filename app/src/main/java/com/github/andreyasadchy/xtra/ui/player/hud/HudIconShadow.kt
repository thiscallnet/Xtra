package com.github.andreyasadchy.xtra.ui.player.hud

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.AttributeSet
import android.view.View
import androidx.appcompat.widget.AppCompatButton
import androidx.appcompat.widget.AppCompatImageButton
import androidx.mediarouter.app.MediaRouteButton

private fun View.installHudRipple() {
    backgroundTintList = null
    val mask = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Color.WHITE)
    }
    background = RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), null, mask)
}

/** Cache the silhouette, leaving the foreground tint, state and press ripple to the control. */
private class HudIconShadow(private val density: Float) {
    private val blur = Paint().apply {
        maskFilter = BlurMaskFilter(2f * density, BlurMaskFilter.Blur.NORMAL)
    }
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val offset = IntArray(2)
    private var mask: Bitmap? = null
    private var source: Drawable? = null
    private var width = 0
    private var height = 0

    fun invalidate() {
        mask = null
    }

    inline fun draw(canvas: Canvas, w: Int, h: Int, icon: Drawable?, render: (Canvas) -> Unit) {
        if (w <= 0 || h <= 0) return
        if (mask == null || width != w || height != h || source !== icon) {
            val silhouette = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8)
            render(Canvas(silhouette))
            mask = silhouette.extractAlpha(blur, offset)
            source = icon
            width = w
            height = h
        }
        val shadow = mask ?: return
        val x = offset[0].toFloat()
        val y = offset[1].toFloat()
        canvas.drawBitmap(shadow, x, y, paint)
        canvas.drawBitmap(shadow, x, y + density, paint)
    }
}

class HudImageButton(context: Context, attrs: AttributeSet) : AppCompatImageButton(context, attrs) {
    private val shadow = HudIconShadow(resources.displayMetrics.density)

    init {
        installHudRipple()
    }

    override fun onDraw(canvas: Canvas) {
        shadow.draw(canvas, width, height, drawable) { super.onDraw(it) }
        super.onDraw(canvas)
    }
}

class HudSeekButton(context: Context, attrs: AttributeSet) : AppCompatButton(context, attrs) {
    private val shadow = HudIconShadow(resources.displayMetrics.density)
    // Keep the arrow separate from the configurable number of seconds.
    private val arrow = requireNotNull(background)

    init {
        val density = resources.displayMetrics.density
        installHudRipple()
        setShadowLayer(2f * density, 0f, density / 2f, Color.BLACK)
    }

    override fun onDraw(canvas: Canvas) {
        arrow.setBounds(0, 0, width, height)
        shadow.draw(canvas, width, height, arrow) { arrow.draw(it) }
        arrow.draw(canvas)
        super.onDraw(canvas)
    }
}

class HudCastButton(context: Context, attrs: AttributeSet) : MediaRouteButton(context, attrs) {
    private var shadow: HudIconShadow? = null

    init {
        installHudRipple()
        shadow = HudIconShadow(resources.displayMetrics.density)
    }

    // MediaRouteButton loads its private indicator asynchronously.
    override fun invalidate() {
        shadow?.invalidate()
        super.invalidate()
    }

    override fun invalidateDrawable(drawable: Drawable) {
        if (drawable !== background) shadow?.invalidate()
        super.invalidateDrawable(drawable)
    }

    override fun onDraw(canvas: Canvas) {
        shadow?.draw(canvas, width, height, null) { super.onDraw(it) }
        super.onDraw(canvas)
    }
}
