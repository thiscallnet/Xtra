package com.github.andreyasadchy.xtra.ui.player

import android.graphics.Rect
import android.view.View
import android.view.ViewTreeObserver
import kotlinx.coroutines.awaitCancellation

/** The chat-inclusive PiP window is square. Video-only PiP uses the visible player bounds. */
internal fun View.pipHint(chat: Boolean, out: Rect = Rect()): Rect? {
    if (!getGlobalVisibleRect(out) || out.isEmpty) return null
    if (chat) out.bottom = minOf(out.bottom, out.top + out.width())
    return out
}

// The window-wide scroll callback also fires for siblings such as the chat list.
internal fun View.changedPipHint(chat: Boolean, previous: Rect?, scratch: Rect): Rect? {
    val hint = pipHint(chat, scratch) ?: return null
    return if (hint == previous) null else Rect(hint)
}

/** Follow ancestor scrolling and layout changes only while the player is attached and started. */
internal suspend fun View.observePipBounds(update: () -> Unit) {
    val listener = object : View.OnAttachStateChangeListener,
        ViewTreeObserver.OnScrollChangedListener, ViewTreeObserver.OnGlobalLayoutListener {
        private var tree: ViewTreeObserver? = null

        override fun onViewAttachedToWindow(view: View) {
            tree = view.viewTreeObserver.also {
                it.addOnScrollChangedListener(this)
                it.addOnGlobalLayoutListener(this)
            }
            update()
        }

        override fun onScrollChanged() = update()
        override fun onGlobalLayout() = update()

        override fun onViewDetachedFromWindow(view: View) {
            tree?.takeIf { it.isAlive }?.let {
                it.removeOnScrollChangedListener(this)
                it.removeOnGlobalLayoutListener(this)
            }
            tree = null
        }
    }
    addOnAttachStateChangeListener(listener)
    try {
        if (isAttachedToWindow) listener.onViewAttachedToWindow(this)
        awaitCancellation()
    } finally {
        removeOnAttachStateChangeListener(listener)
        listener.onViewDetachedFromWindow(this)
    }
}
