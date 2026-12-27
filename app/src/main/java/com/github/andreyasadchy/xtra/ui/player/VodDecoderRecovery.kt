package com.github.andreyasadchy.xtra.ui.player

/** One decoder restart and, for a repeat failure, one short jump per damaged region. */
internal class VodDecoderRecovery {
    private var mediaId: String? = null
    private var firstFailureMs = 0L
    private var jumped = false

    enum class Action { RESTART, SKIP, MANUAL }

    fun reset() {
        mediaId = null
    }

    fun onSeek(fromMs: Long, toMs: Long) {
        // A deliberate replay gets a fresh attempt. Our own forward jump must not rearm it.
        if (toMs < fromMs) reset()
    }

    fun failure(id: String, positionMs: Long, durationMs: Long, playing: Boolean, seekable: Boolean): Action {
        if (mediaId != id || positionMs < firstFailureMs - 3_000L || positionMs >= firstFailureMs + 30_000L) {
            mediaId = id
            firstFailureMs = positionMs
            jumped = false
            return Action.RESTART
        }
        // A persistent decoder fault must never advance through the whole video.
        if (jumped || !playing || !seekable || positionMs < 0 ||
            positionMs > firstFailureMs + 3_000L || durationMs <= positionMs + SKIP_MS
        ) return Action.MANUAL
        jumped = true
        return Action.SKIP
    }

    companion object {
        const val SKIP_MS = 10_000L
    }
}
