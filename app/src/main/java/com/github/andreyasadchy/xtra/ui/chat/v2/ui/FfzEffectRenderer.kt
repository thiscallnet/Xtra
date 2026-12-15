package com.github.andreyasadchy.xtra.ui.chat.v2.ui

import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.drawable.Drawable
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.FfzEffects as Fx
import kotlin.math.cos
import kotlin.math.sin

/** Applies FFZ's chat effects to one occurrence. The drawable can be shared by other spans. */
internal object FfzEffectRenderer {
    private val shakeX = floatArrayOf(1f, -1f, -3f, 3f, 1f, -1f, -3f, 3f, -1f, 1f, 1f)
    private val shakeY = floatArrayOf(1f, -2f, 0f, 2f, -1f, 2f, 1f, 1f, -1f, 2f, -2f)
    private val jamX = floatArrayOf(-2f, -1.5f, 1f, 3f, 3f, 2f, 1f, -.5f, -1.25f, -1.75f, -2f)
    private val jamY = floatArrayOf(-2f, -2f, -1.5f, 2.5f, 4f, 4f, 4f, 3f, 1f, -.5f, -2f)
    private val jamAngle = floatArrayOf(-6f, -8f, -8f, -6f, -2f, 3f, 3f, 2f, 0f, -2f, -5f)
    private val walkY = floatArrayOf(0f, .6f, -4f, .6f, -4f, 2f, -3f, 2f, -3f, 0f)
    private val bounceX = floatArrayOf(.8f, .85f, .9f, .95f, 1f, 1.2f)
    private val bounceY = floatArrayOf(1f, .9f, .8f, .6f, .4f, .3f)

    private fun FloatArray.sample(position: Float): Float {
        val i = position.toInt().coerceIn(0, lastIndex - 1)
        return this[i] + (this[i + 1] - this[i]) * (position - i)
    }

    // The caller saves and restores the canvas. A null clock freezes motion at the neutral pose.
    fun draw(canvas: Canvas, image: Drawable, flags: Int, width: Int, height: Int, time: Long?) {
        val w = width.toFloat()
        val h = height.toFloat()
        val unit = h / 32f
        val bounce = flags and Fx.BOUNCE != 0
        val pivot = if (bounce) h else h / 2
        canvas.translate(w / 2, if (bounce && flags and Fx.FLIP_Y != 0) 0f else pivot)
        canvas.scale(
            (if (flags and Fx.FLIP_X != 0) -w else w) / image.bounds.width(),
            if (flags and Fx.FLIP_Y != 0) -1f else 1f,
        )
        // CSS animations that control the same transform take precedence in declaration order.
        if (time != null) when {
            bounce -> {
                val phase = time % 500 / 25f
                val step = 5f - kotlin.math.abs(phase % 10f - 5f)
                val direction = if (phase >= 5f && phase < 15f) -1 else 1
                canvas.scale(direction * bounceX.sample(step), bounceY.sample(step))
            }
            flags and Fx.JAM != 0 -> {
                val phase = time % 600 / 60f
                canvas.translate(jamX.sample(phase) * unit, jamY.sample(phase) * unit)
                canvas.rotate(jamAngle.sample(phase))
            }
            flags and Fx.SHAKE != 0 -> {
                val phase = time % 100 / 10f
                canvas.translate(shakeX.sample(phase) * unit, shakeY.sample(phase) * unit)
            }
            flags and Fx.SPIN != 0 && flags and Fx.SLIDE == 0 -> canvas.rotate(time % 1500 * .24f)
            flags and (Fx.ARRIVE or Fx.LEAVE) != 0 -> {
                val both = flags and (Fx.ARRIVE or Fx.LEAVE) == (Fx.ARRIVE or Fx.LEAVE)
                val leaving = if (both) time % 6000 >= 3000 else flags and Fx.LEAVE != 0
                val phase = time % 3000 / 150f
                val step = if (leaving) 17f - phase else phase - 4f
                if (step < 0f) return
                if (step < 9f) {
                    val scale = if (leaving) step * .1f else .1f + step * .1f
                    canvas.translate((step - 9f) * 2f * unit, 0f)
                    canvas.scale(if (leaving) -scale else scale, scale)
                    val yStep = if (leaving) (step - 1f).coerceAtLeast(0f) else step
                    canvas.translate(0f, walkY.sample(yStep) * unit)
                }
            }
        }
        val sourceWidth = image.bounds.width().toFloat()
        canvas.translate(-sourceWidth / 2, -pivot)
        val color = flags and (Fx.CURSED or Fx.RED)
        val rainbow = time != null && flags and Fx.RAINBOW != 0
        if (color != 0 || rainbow) {
            val frame = if (rainbow) (time % 2000 * 120 / 2000).toInt() else 0
            canvas.saveLayer(0f, 0f, sourceWidth, h, filterPaint(color, frame))
        }
        if (time != null && flags and Fx.SLIDE != 0) {
            val period = (500f * w / h).toLong().coerceAtLeast(1)
            canvas.clipRect(0f, 0f, sourceWidth, h)
            canvas.translate(-sourceWidth * (time % period) / period, 0f)
            image.draw(canvas)
            canvas.translate(sourceWidth, 0f)
        }
        image.draw(canvas)
    }

    // Share quantized hue frames between visible spans. Never mutate the source drawable's filter.
    private val filters = arrayOfNulls<Paint>(4 * 120)

    private fun filterPaint(color: Int, frame: Int): Paint {
        val index = frame + (if (color and Fx.RED != 0) 120 else 0) + (if (color and Fx.CURSED != 0) 240 else 0)
        filters[index]?.let { return it }
        val matrix = ColorMatrix()
        if (color and Fx.RED != 0) {
            matrix.setScale(.2f, .2f, .2f, 1f)
            matrix.postConcat(ColorMatrix(floatArrayOf(
                .393f, .769f, .189f, 0f, 0f,
                .349f, .686f, .168f, 0f, 0f,
                .272f, .534f, .131f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f,
            )))
            matrix.postConcat(contrast(6.6f, -255f))
            matrix.postConcat(ColorMatrix().apply { setSaturation(8f) })
        }
        if (color and Fx.CURSED != 0) {
            matrix.postConcat(ColorMatrix().apply { setSaturation(0f) })
            matrix.postConcat(contrast(1.75f, -191.25f))
        }
        if (frame != 0) {
            val angle = frame * Math.PI / 60
            val c = cos(angle).toFloat()
            val s = sin(angle).toFloat()
            val t = 1f - c
            matrix.postConcat(ColorMatrix(floatArrayOf(
                .213f * t + c - .213f * s, .715f * t - .715f * s, .072f * t + .928f * s, 0f, 0f,
                .213f * t + .143f * s, .715f * t + c + .140f * s, .072f * t - .283f * s, 0f, 0f,
                .213f * t - .787f * s, .715f * t + .715f * s, .072f * t + c + .072f * s, 0f, 0f,
                0f, 0f, 0f, 1f, 0f,
            )))
        }
        return Paint().apply { colorFilter = ColorMatrixColorFilter(matrix) }.also { filters[index] = it }
    }

    private fun contrast(scale: Float, bias: Float) = ColorMatrix().apply {
        setScale(scale, scale, scale, 1f)
        array[4] = bias
        array[9] = bias
        array[14] = bias
    }
}
