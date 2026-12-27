package com.github.andreyasadchy.xtra.ui.player

/** One decoder restart and, for a repeat failure, one short jump per damaged region. */
internal class VodDecoderRecovery {
    private var mediaId: String? = null
    private var firstFailureMs = 0L
    private var jumped = false
    private var manual = false

    enum class Action { RESTART, SKIP, MANUAL }
    class Pending(val id: String, val position: Long, val playing: Boolean)
    private var pending: Pending? = null

    fun begin(id: String, position: Long, playing: Boolean): Pending =
        Pending(id, position, playing).also { pending = it }

    fun pendingFor(id: String): Pending? = pending?.takeIf { it.id == id }

    fun consume(request: Pending, position: Long, duration: Long, playing: Boolean, seekable: Boolean): Action? {
        if (pending !== request) return null
        pending = null
        return failure(request.id, position, duration, request.playing && playing && request.position == position, seekable)
    }

    fun cancelPending() {
        pending = null
    }

    fun reset() {
        mediaId = null
        manual = false
    }

    fun needsManualRetry(id: String): Boolean = manual && mediaId == id

    fun onSeek(fromMs: Long, toMs: Long) {
        // A deliberate replay gets a fresh attempt. Our own forward jump must not rearm it.
        if (toMs < fromMs) reset()
    }

    fun failure(id: String, positionMs: Long, durationMs: Long, playing: Boolean, seekable: Boolean): Action {
        if (mediaId != id || positionMs < firstFailureMs - 3_000L || positionMs >= firstFailureMs + 30_000L) {
            mediaId = id
            manual = false
            firstFailureMs = positionMs
            jumped = false
            return Action.RESTART
        }
        // A persistent decoder fault must never advance through the whole video.
        if (manual || jumped || !playing || !seekable || positionMs < 0 ||
            positionMs > firstFailureMs + 3_000L || durationMs <= positionMs + SKIP_MS
        ) {
            manual = true
            return Action.MANUAL
        }
        jumped = true
        return Action.SKIP
    }

    companion object {
        const val SKIP_MS = 10_000L
    }
}
