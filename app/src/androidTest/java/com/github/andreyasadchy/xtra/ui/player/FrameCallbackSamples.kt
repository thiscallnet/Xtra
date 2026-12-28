package com.github.andreyasadchy.xtra.ui.player

/** Playback-thread codec callback diagnostics. Only a compositor trace can establish presentation. */
internal class FrameCallbackSamples(refreshHz: Float) {
    init {
        require(refreshHz.isFinite() && refreshHz > 0)
    }

    private val periodNs = (1_000_000_000.0 / refreshHz).toLong()
    private val timestamps = LongArray(32)
    private val targets = LongArray(32) { EMPTY }
    private var cursor = 0
    private var renderOffsetNs = 0L
    private var dispatchNs = 0L
    private var overPeriod = 0
    private var delayed = 0
    private var matched = 0
    private var unmatched = 0
    private var overwritten = 0
    private var discarded = 0

    fun submit(ptsUs: Long, targetNs: Long) {
        if (targets[cursor] != EMPTY) overwritten++
        timestamps[cursor] = ptsUs
        targets[cursor] = targetNs
        cursor = (cursor + 1) % targets.size
    }

    fun resetPending() {
        discarded += targets.count { it != EMPTY }
        targets.fill(EMPTY)
    }

    fun rendered(ptsUs: Long, renderedNs: Long, receivedNs: Long): Boolean {
        // Consume equal timestamps in submission order, including across ring wrap.
        for (offset in targets.indices) {
            val i = (cursor + offset) % targets.size
            if (targets[i] == EMPTY || timestamps[i] != ptsUs) continue
            val renderOffset = renderedNs - targets[i]
            val dispatch = receivedNs - renderedNs
            targets[i] = EMPTY
            matched++
            renderOffsetNs += renderOffset
            dispatchNs += dispatch
            // Media3 can request release before vsync. Keep the two signals separate.
            if (renderOffset > periodNs) overPeriod++
            if (dispatch > DISPATCH_LIMIT_NS) delayed++
            return renderOffset > periodNs || dispatch > DISPATCH_LIMIT_NS
        }
        unmatched++
        return false
    }

    fun report() = "periodNs=$periodNs matched=$matched unmatched=$unmatched overwritten=$overwritten " +
        "discardedTargets=$discarded meanRenderOffsetUs=${renderOffsetNs / maxOf(1, matched) / 1000} " +
        "meanDispatchUs=${dispatchNs / maxOf(1, matched) / 1000} overPeriod=$overPeriod delayedCallbacks=$delayed"

    private companion object {
        const val EMPTY = Long.MIN_VALUE
        const val DISPATCH_LIMIT_NS = 25_000_000L
    }
}
