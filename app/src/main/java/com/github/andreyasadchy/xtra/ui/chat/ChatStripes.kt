package com.github.andreyasadchy.xtra.ui.chat

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.Drawable
import android.net.Uri
import android.view.View
import androidx.appcompat.widget.AppCompatImageView
import androidx.core.graphics.ColorUtils
import android.content.Context
import android.util.AttributeSet
import androidx.recyclerview.widget.RecyclerView
import coil3.asDrawable
import coil3.imageLoader
import coil3.request.Disposable
import coil3.request.ImageRequest
import coil3.request.target
import com.github.andreyasadchy.xtra.ui.appearance.AppearanceRepository
import com.github.andreyasadchy.xtra.ui.chat.v2.ui.ChatMessageTextView
import com.github.andreyasadchy.xtra.ui.settings.parsePickerColor
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import com.google.android.material.color.MaterialColors
import kotlin.math.roundToInt

/** Select the photo before the ImageView alpha and the shared chat scrim are applied. */
internal class ChatBackgroundImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : AppCompatImageView(context, attrs) {
    private val clip = Path()
    var alternateClip: ((Path) -> Unit)? = null
    var alternate: Drawable? = null
        set(value) {
            field = value
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        val image = alternate
        if (image == null || image.intrinsicWidth <= 0 || image.intrinsicHeight <= 0) {
            super.onDraw(canvas)
            return
        }
        clip.rewind()
        alternateClip?.invoke(clip)
        if (clip.isEmpty) {
            super.onDraw(canvas)
            return
        }
        canvas.save()
        canvas.clipOutPath(clip)
        super.onDraw(canvas)
        canvas.restore()

        val scale = maxOf(width.toFloat() / image.intrinsicWidth, height.toFloat() / image.intrinsicHeight)
        val w = (image.intrinsicWidth * scale).roundToInt()
        val h = (image.intrinsicHeight * scale).roundToInt()
        val x = (width - w) / 2
        val y = (height - h) / 2
        image.setBounds(x, y, x + w, y + h)
        canvas.save()
        canvas.clipPath(clip)
        image.draw(canvas)
        canvas.restore()
    }
}

internal fun defaultChatStripeColor(host: View): Int = ColorUtils.setAlphaComponent(
    MaterialColors.getColor(host, androidx.appcompat.R.attr.colorPrimary, 0xFFBB86FC.toInt()),
    26,
)

internal class ChatStripePainter(private val host: View) {
    var background: ChatBackgroundImageView? = null
    val tint = Paint()
    private var request: Disposable? = null
    private var uri: Uri? = null
    var enabled = false
        private set

    fun refresh(allowImage: Boolean = true) {
        val preferences = host.context.prefs()
        enabled = preferences.getBoolean(C.CHAT_ALTERNATING_ROWS, false)
        tint.color = parsePickerColor(preferences.getString(C.CHAT_ALTERNATE_COLOR, null), allowAlpha = true)
            ?: defaultChatStripeColor(host)
        val next = if (enabled && allowImage && background != null) {
            val repository = AppearanceRepository(host.context)
            val base = repository.resolvedPlayerBackground()
            repository.alternateChatImage()?.takeIf {
                base.enabled && base.uri != null && it != base.uri && base.visibility > 0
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
                            background?.alternate = it.asDrawable(host.resources)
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
        background?.alternate = null
    }
}

internal class ChatStripes(
    private val list: RecyclerView,
    private val allowImage: Boolean = true,
    private val message: (View) -> ChatMessageTextView = { it as ChatMessageTextView },
) : RecyclerView.ItemDecoration() {
    private val painter = ChatStripePainter(list)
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
        } else disable()
        if (adapter.itemCount > 0) adapter.notifyItemRangeChanged(0, adapter.itemCount)
    }

    private val scrollListener = object : RecyclerView.OnScrollListener() {
        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) = invalidatePhoto()
    }
    private val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> invalidatePhoto() }

    private fun invalidatePhoto() {
        painter.background?.takeIf { it.alternate != null }?.invalidate()
    }

    fun bindBackground(view: ChatBackgroundImageView) {
        painter.background = view
        val origin = IntArray(2)
        val location = IntArray(2)
        view.alternateClip = { path ->
            view.getLocationInWindow(origin)
            list.getLocationInWindow(location)
            val left = (location[0] - origin[0]).toFloat()
            val top = (location[1] - origin[1]).toFloat()
            forEachStripe { y, bottom ->
                path.addRect(left, top + y, left + list.width, top + bottom, Path.Direction.CW)
            }
        }
        list.addOnScrollListener(scrollListener)
        list.addOnLayoutChangeListener(layoutListener)
        refresh()
    }

    fun detach() {
        list.removeOnScrollListener(scrollListener)
        list.removeOnLayoutChangeListener(layoutListener)
        painter.background?.alternateClip = null
        disable()
        painter.background = null
    }

    private fun disable() {
        if (attached) {
            attached = false
            list.adapter?.unregisterAdapterDataObserver(observer)
            list.removeItemDecoration(this)
        }
        painter.clear()
    }

    private inline fun forEachStripe(draw: (Float, Float) -> Unit) {
        for (i in 0 until list.childCount) {
            val child = list.getChildAt(i)
            val position = list.getChildAdapterPosition(child)
            if (position == RecyclerView.NO_POSITION || (position + offset) % 2 == 0 || !message(child).canStripe) continue
            // The photo spans the whole panel, including the composer outside the list.
            val top = maxOf(0f, child.y)
            val bottom = minOf(list.height.toFloat(), child.y + child.height)
            if (top < bottom) draw(top, bottom)
        }
    }

    override fun onDraw(canvas: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        forEachStripe { top, bottom ->
            canvas.drawRect(0f, top, parent.width.toFloat(), bottom, painter.tint)
        }
    }
}
