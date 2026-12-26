package com.github.andreyasadchy.xtra.ui.player.hud

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import kotlin.math.min

/**
 * A quiet metadata backing that protects text against bright video without
 * introducing a hard-edged rectangle over the picture.
 */
class HudMetadataBackgroundDrawable(
    private val density: Float,
) : Drawable() {
    private companion object {
        // Keep even the secondary (80% white) labels readable over white video.
        const val BACKGROUND_ALPHA = 0xA6
    }

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = BACKGROUND_ALPHA }
    private var mask: Bitmap? = null

    override fun onBoundsChange(bounds: Rect) {
        if (bounds.isEmpty) {
            mask = null
            return
        }
        // Build a soft mask at one pixel per dp only when the size changes.
        // The small software canvas also supports the blur on Android 8.
        val w = (bounds.width() / density).toInt().coerceAtLeast(1)
        val h = (bounds.height() / density).toInt().coerceAtLeast(1)
        if (mask?.width == w && mask?.height == h) return
        // The one- and two-line clocks have just 4dp before the first digit.
        val inset = (h / 20f).coerceIn(1f, 3f)
        val radius = min(12f, h / 5f)
        val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            maskFilter = BlurMaskFilter(inset * 1.25f, BlurMaskFilter.Blur.NORMAL)
        }
        mask = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8).also {
            Canvas(it).drawRoundRect(inset, inset, w - inset, h - inset, radius, radius, brush)
        }
    }

    override fun draw(canvas: Canvas) {
        mask?.let { canvas.drawBitmap(it, null, bounds, paint) }
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = BACKGROUND_ALPHA * alpha.coerceIn(0, 255) / 255
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun getPadding(padding: Rect): Boolean {
        val horizontal = (8f * density).toInt()
        val vertical = (5f * density).toInt()
        padding.set(horizontal, vertical, horizontal, vertical)
        return true
    }
}
