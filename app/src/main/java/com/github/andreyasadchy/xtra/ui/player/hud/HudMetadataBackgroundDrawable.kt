package com.github.andreyasadchy.xtra.ui.player.hud

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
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
        const val BACKGROUND_ALPHA = 0xA0
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var drawableAlpha = 255
    private val drawingBounds = RectF()

    override fun onBoundsChange(bounds: Rect) {
        drawingBounds.set(bounds)
        val width = bounds.width().toFloat()
        val height = bounds.height().toFloat()
        if (width <= 0f || height <= 0f) {
            paint.shader = null
            return
        }

        // Hardware rendering on Android 8 cannot compose two linear gradients.
        // Keep the fade inside the compact clock's 4dp horizontal padding.
        val fade = min(4f * density / width, 0.5f)
        paint.shader = LinearGradient(
            bounds.left.toFloat(),
            0f,
            bounds.right.toFloat(),
            0f,
            intArrayOf(Color.TRANSPARENT, Color.BLACK, Color.BLACK, Color.TRANSPARENT),
            floatArrayOf(0f, fade, 1f - fade, 1f),
            Shader.TileMode.CLAMP,
        )
    }

    override fun draw(canvas: Canvas) {
        if (drawingBounds.isEmpty) return
        paint.alpha = BACKGROUND_ALPHA * drawableAlpha / 255
        val radius = min(16f * density, drawingBounds.height() / 4f)
        canvas.drawRoundRect(drawingBounds, radius, radius, paint)
    }

    override fun setAlpha(alpha: Int) {
        drawableAlpha = alpha.coerceIn(0, 255)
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
