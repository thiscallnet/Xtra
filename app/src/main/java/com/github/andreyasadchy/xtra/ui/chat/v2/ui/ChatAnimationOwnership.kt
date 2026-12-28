package com.github.andreyasadchy.xtra.ui.chat.v2.ui

import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.view.View
import java.util.Collections
import java.util.IdentityHashMap
import java.util.WeakHashMap

// A draft span needs its own callback. TextView doesn't verify replacement-span drawables.
internal class DraftAnimationCallback(private val view: View) : Drawable.Callback {
    var peers: AnimationPeers? = null

    override fun invalidateDrawable(who: Drawable) {
        peers?.get(who)?.forEach {
            if (it is ChatMessageTextView) it.invalidate() else it.invalidateDrawable(who)
        }
        view.invalidate()
    }

    override fun scheduleDrawable(who: Drawable, what: Runnable, time: Long) {
        view.handler?.postAtTime(what, who, time)
    }

    override fun unscheduleDrawable(who: Drawable, what: Runnable) {
        view.handler?.removeCallbacks(what, who)
    }
}

internal typealias AnimationPeers = IdentityHashMap<Drawable, MutableSet<Drawable.Callback>>

// Most images never need a peer set. Coil can share one mutable fallback between
// multiple rows and draft spans when the drawable has no ConstantState.
private fun Drawable.Callback.peers(create: Boolean): AnimationPeers? = when (this) {
    is ChatMessageTextView -> animationPeers ?: if (create) AnimationPeers().also { animationPeers = it } else null
    is DraftAnimationCallback -> peers ?: if (create) AnimationPeers().also { peers = it } else null
    else -> null
}

internal fun Drawable.connectAnimation(host: Drawable.Callback) {
    val owner = callback
    if (owner === host) return
    val peers = owner?.peers(create = true)
    if (peers == null) callback = host
    else peers.getOrPut(this) { Collections.newSetFromMap(WeakHashMap()) }.add(host)
}

internal fun Drawable.disconnectAnimation(host: Drawable.Callback): Boolean {
    val owner = callback
    if (owner != null && owner !== host) {
        owner.peers(create = false)?.get(this)?.remove(host)
        return false
    }
    val peers = host.peers(create = false)?.remove(this)
    val next = peers?.firstOrNull()
    if (peers != null && next != null) {
        peers.remove(next)
        if (peers.isNotEmpty()) next.peers(create = true)?.put(this, peers)
        callback = next
        return false
    }
    callback = null
    if (this !is Animatable || !isRunning) return false
    stop()
    return true
}
