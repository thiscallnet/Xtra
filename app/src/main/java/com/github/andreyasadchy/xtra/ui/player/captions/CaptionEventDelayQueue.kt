package com.github.andreyasadchy.xtra.ui.player.captions

import com.github.andreyasadchy.xtra.ui.player.captions.engine.CaptionRecognitionEvent

/**
 * Keeps delayed caption events ordered while coalescing cumulative partials.
 * This is only accessed by the caption worker thread.
 */
internal class CaptionEventDelayQueue(
    private val capacity: Int = 16,
) {
    private data class PendingEvent(
        var event: CaptionRecognitionEvent,
        val dueAtMs: Long,
    )

    private val pending = ArrayDeque<PendingEvent>()

    fun enqueue(
        event: CaptionRecognitionEvent,
        delayMs: Long,
        nowMs: Long,
        apply: (CaptionRecognitionEvent) -> Unit,
    ) {
        if (delayMs <= 0L) {
            apply(event)
            return
        }

        if (event is CaptionRecognitionEvent.Partial) {
            // Partial text is a cumulative hypothesis. Replace its payload,
            // but keep the original deadline so continuous speech cannot keep
            // postponing the first visible update forever.
            val last = pending.lastOrNull()
            if (last != null && last.event is CaptionRecognitionEvent.Partial) {
                last.event = event
                return
            }
        }

        if (pending.size >= capacity) {
            pending.removeFirst()
        }
        pending.addLast(
            PendingEvent(
                event = event,
                dueAtMs = nowMs + delayMs,
            ),
        )
    }

    /** Zero means neither delayed text nor a visible caption needs a timer. */
    fun nextDeadlineMs(visibleCaptionExpiresAtMs: Long): Long {
        val deliveryMs = pending.firstOrNull()?.dueAtMs ?: return visibleCaptionExpiresAtMs
        return if (visibleCaptionExpiresAtMs == 0L) deliveryMs else minOf(deliveryMs, visibleCaptionExpiresAtMs)
    }

    fun drain(
        nowMs: Long,
        apply: (CaptionRecognitionEvent) -> Unit,
    ) {
        while (pending.firstOrNull()?.dueAtMs?.let { it <= nowMs } == true) {
            apply(pending.removeFirst().event)
        }
    }

    fun clear() = pending.clear()
}
