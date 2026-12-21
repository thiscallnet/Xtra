package com.github.andreyasadchy.xtra.ui.chat

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.Drawable
import android.net.Uri
import android.view.View
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.RecyclerView
import coil3.asDrawable
import coil3.imageLoader
import coil3.request.Disposable
import coil3.request.ImageRequest
import coil3.request.target
import com.github.andreyasadchy.xtra.ui.appearance.AppearanceRepository
import com.github.andreyasadchy.xtra.ui.chat.v2.ui.ChatMessageTextView
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import com.google.android.material.color.MaterialColors
import kotlin.math.roundToInt

/** One center-cropped image per viewport. Only the clipping rectangles move with chat. */
internal class ChatStripePainter(private val host: View) {
    private val surface = MaterialColors.getColor(host, com.google.android.material.R.attr.colorSurface, android.graphics.Color.BLACK)
    val tint = Paint().apply {
        color = MaterialColors.getColor(host, androidx.appcompat.R.attr.colorPrimary, 0xFFBB86FC.toInt())
        alpha = 26
    }
    val hasPhoto: Boolean get() = photo != null
    private var request: Disposable? = null
    private var uri: Uri? = null
    private var photo: Drawable? = null
    private var visibility = 0
    var opacity = 1f
    var enabled = false
        private set

    fun refresh(allowImage: Boolean = true) {
        enabled = host.context.prefs().getBoolean(C.CHAT_ALTERNATING_ROWS, false)
        val next = if (enabled && allowImage) {
            val repository = AppearanceRepository(host.context)
            val base = repository.resolvedPlayerBackground()
            visibility = base.visibility
            repository.alternateChatImage()?.takeIf {
                base.enabled && base.uri != null && it != base.uri && visibility > 0
            }
        } else null
        host.invalidate()
        if (next == uri) return
        clear()
        uri = next ?: return
        val metrics = host.resources.displayMetrics
        request = host.context.imageLoader.enqueue(
            ImageRequest.Builder(host.context)
                .data(next)
                .size(metrics.widthPixels, metrics.heightPixels)
                .target(
                    // Keep the tint on failure and allow a later refresh to retry.
                    onError = { if (next == uri) uri = null },
                    onSuccess = {
                        if (next == uri) {
                            photo = it.asDrawable(host.resources)
                            host.invalidate()
                        }
                    },
                )
                .build(),
        )
    }

    fun clear() {
        uri = null
        request?.dispose()
        request = null
        photo = null
    }

    fun draw(canvas: Canvas, width: Int, height: Int) {
        val image = photo
        if (image != null && image.intrinsicWidth > 0 && image.intrinsicHeight > 0) {
            val scale = maxOf(width.toFloat() / image.intrinsicWidth, height.toFloat() / image.intrinsicHeight)
            val w = (image.intrinsicWidth * scale).roundToInt()
            val h = (image.intrinsicHeight * scale).roundToInt()
            val x = (width - w) / 2
            val y = (height - h) / 2
            image.setBounds(x, y, x + w, y + h)
            canvas.drawColor(ColorUtils.setAlphaComponent(surface, (255 * opacity).roundToInt()))
            image.alpha = (255 * visibility / 100f * opacity).roundToInt()
            image.draw(canvas)
            canvas.drawColor(ColorUtils.setAlphaComponent(surface, (0xB8 * opacity).roundToInt()))
        }
        canvas.drawPaint(tint)
    }
}

internal class ChatStripes(
    private val list: RecyclerView,
    private val allowImage: Boolean = true,
    private val message: (View) -> ChatMessageTextView = { it as ChatMessageTextView },
) : RecyclerView.ItemDecoration() {
    private val painter = ChatStripePainter(list)
    private val clip = Path()
    private var offset = 0
    private val observer = object : RecyclerView.AdapterDataObserver() {
        // Preserve the phase of retained messages as history rolls off the top.
        override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) {
            if (positionStart == 0) offset = (offset + itemCount) and 1
        }
        override fun onItemRangeInserted(positionStart: Int, itemCount: Int) {
            if (positionStart == 0) {
                offset = if (list.adapter?.itemCount == itemCount) 0 else (offset + itemCount) and 1
            }
        }
    }

    var attached = false
        private set

    fun refresh() {
        painter.refresh(allowImage)
        if (attached == painter.enabled) return
        val adapter = checkNotNull(list.adapter)
        if (painter.enabled) {
            attached = true
            list.addItemDecoration(this)
            adapter.registerAdapterDataObserver(observer)
        } else detach()
        if (adapter.itemCount > 0) adapter.notifyItemRangeChanged(0, adapter.itemCount)
    }

    fun setOpacity(value: Float) {
        painter.opacity = value
        if (painter.enabled) list.invalidate()
    }

    fun detach() {
        if (attached) {
            attached = false
            list.adapter?.unregisterAdapterDataObserver(observer)
            list.removeItemDecoration(this)
        }
        painter.clear()
    }

    override fun onDraw(canvas: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        clip.rewind()
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            val position = parent.getChildAdapterPosition(child)
            if (position == RecyclerView.NO_POSITION || (position + offset) % 2 == 0 || !message(child).canStripe) continue
            val top = child.y
            if (painter.hasPhoto) {
                clip.addRect(0f, top, parent.width.toFloat(), top + child.height, Path.Direction.CW)
            } else {
                canvas.drawRect(0f, top, parent.width.toFloat(), top + child.height, painter.tint)
            }
        }
        if (clip.isEmpty) return
        canvas.save()
        canvas.clipPath(clip)
        painter.draw(canvas, parent.width, parent.height)
        canvas.restore()
    }
}
