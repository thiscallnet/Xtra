package com.github.andreyasadchy.xtra.ui.player

import java.util.concurrent.atomic.AtomicLong

/** Separate experiments. Neither changes a frame timestamp or waits on the playback thread. */
internal enum class FrameSchedule { CONTROL, LEAD, INPUT, PREPARE }

/** A timed submission is a requested deadline, not proof of Surface consumption. */
internal class SurfaceLead {
    private var last = 0L
    private var interval = 0L
    private var until = 0L

    fun submit(target: Long, returned: Long) {
        val delta = target - last
        // Require two consistent frame intervals. Ignore first-frame gaps, catch-up
        // bursts, pauses and implausibly distant deadlines.
        until = if (last != 0L && delta in 12_000_000L..42_000_000L &&
            kotlin.math.abs(delta - interval) <= 2_000_000L && target - returned in 1..80_000_000L
        ) target - maxOf(24_000_000L, delta + delta / 2) else 0L
        interval = delta
        last = target
    }

    // At most one empty drain pass per submission, without holding an output buffer.
    fun yieldOnce(now: Long): Boolean {
        val deadline = until
        until = 0L
        return deadline != 0L && now < deadline
    }

    fun clear() {
        last = 0
        interval = 0
        until = 0
    }
}

/** Only combine duplicate video input signals before the next renderer pass.
 * The first notification fixes the deadline. Output and audio always pass through.
 */
internal class InputBurst {
    private val pending = AtomicLong()
    fun forward(now: Long): Boolean {
        val first = pending.get()
        if (first != 0L && now - first in 0L until 2_000_000L) return false
        pending.set(now)
        return true
    }

    fun clear() = pending.set(0L)
}
