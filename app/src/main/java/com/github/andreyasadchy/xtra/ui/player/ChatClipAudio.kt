package com.github.andreyasadchy.xtra.ui.player

/** The clip switch is temporary. Closing the window restores even an initially silent stream. */
internal class ChatClipAudio {
    private var original: Float? = null
    var muted = false
        private set

    // Update ownership before assigning Player.volume, which can dispatch a synchronous callback.
    fun update(current: Float, mute: Boolean?): Float? {
        muted = mute == true
        if (mute == null) return original.also { original = null }
        val saved = original ?: current.also { original = it }
        return if (mute) 0f else saved.takeIf { it > 0f } ?: 1f
    }
}
