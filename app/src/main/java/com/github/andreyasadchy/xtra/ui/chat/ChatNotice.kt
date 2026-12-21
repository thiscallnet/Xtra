package com.github.andreyasadchy.xtra.ui.chat

import android.view.View
import androidx.annotation.StringRes
import androidx.coordinatorlayout.widget.CoordinatorLayout
import com.github.andreyasadchy.xtra.R
import com.google.android.material.color.MaterialColors
import com.google.android.material.snackbar.Snackbar

internal fun chatNotice(anchor: View, @StringRes message: Int, duration: Int) =
    chatNotice(anchor, anchor.context.getText(message), duration)

internal fun chatNotice(anchor: View, message: CharSequence, duration: Int): Snackbar {
    // Scope the notice to this chat, even if several players share one activity.
    val container = generateSequence(anchor) { it.parent as? View }
        .firstOrNull { it.id == R.id.chatViewportFrame || it.id == R.id.chatContentColumn }
    val host = (container ?: anchor).findViewById<CoordinatorLayout>(R.id.chatNoticeHost)
    return Snackbar.make(host ?: anchor, message, duration).apply {
        animationMode = Snackbar.ANIMATION_MODE_FADE
        setBackgroundTint(MaterialColors.getColor(anchor, com.google.android.material.R.attr.colorSurfaceContainerHigh))
        setTextColor(MaterialColors.getColor(anchor, com.google.android.material.R.attr.colorOnSurface))
        setActionTextColor(MaterialColors.getColor(anchor, androidx.appcompat.R.attr.colorPrimary))
    }
}
