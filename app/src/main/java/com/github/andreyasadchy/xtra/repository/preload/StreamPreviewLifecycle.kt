package com.github.andreyasadchy.xtra.repository.preload

object StreamPreviewLifecyclePolicy {
    const val OFFSCREEN_GRACE_MS = 650L
}

/** Keeps player ownership independent from a temporarily recycled PlayerView. */
class StreamPreviewLifecycle(
    private val offscreenGraceMs: Long = StreamPreviewLifecyclePolicy.OFFSCREEN_GRACE_MS,
) {
    private val entries = linkedMapOf<String, Entry>()

    fun track(identity: String, nowMs: Long) {
        val normalized = StreamPreviewSelectionPolicy.normalizeIdentity(identity)
        if (normalized.isEmpty()) return
        if (!entries.containsKey(normalized)) {
            entries[normalized] = Entry(lastVisibleAtMs = nowMs)
        }
    }

    /** Visibility updates continue during gestures so offscreen previews can expire normally. */
    fun observeVisible(visibleIdentities: Collection<String>, nowMs: Long, scrolling: Boolean = false) {
        val visible = visibleIdentities
            .mapTo(mutableSetOf(), StreamPreviewSelectionPolicy::normalizeIdentity)
        observeVisibility(nowMs) { it in visible }
    }

    internal fun observeVisibility(nowMs: Long, isVisible: (String) -> Boolean) {
        for ((identity, entry) in entries) {
            if (isVisible(identity)) {
                entry.lastVisibleAtMs = nowMs
                entry.offscreenSinceMs = null
            } else if (entry.offscreenSinceMs == null) {
                entry.offscreenSinceMs = nowMs
            }
        }
    }

    fun expire(nowMs: Long, scrolling: Boolean = false) {
        if (scrolling) return
        entries.entries.toList().forEach { (identity, entry) ->
            if (entry.offscreenSinceMs?.let { nowMs - it >= offscreenGraceMs } == true) {
                entries.remove(identity)
            }
        }
    }

    /** The coordinator uses this to wake up when no viewport event is expected. */
    fun nextExpiryAtMs(): Long? {
        var nextExpiry: Long? = null
        entries.values.forEach { entry ->
            val offscreenSinceMs = entry.offscreenSinceMs ?: return@forEach
            val expiryAtMs = offscreenSinceMs + offscreenGraceMs
            val currentNextExpiry = nextExpiry
            if (currentNextExpiry == null || expiryAtMs < currentNextExpiry) nextExpiry = expiryAtMs
        }
        return nextExpiry
    }

    fun markOffscreen(identity: String, nowMs: Long) {
        val normalized = StreamPreviewSelectionPolicy.normalizeIdentity(identity)
        val entry = entries[normalized] ?: return
        if (entry.offscreenSinceMs == null) entry.offscreenSinceMs = nowMs
    }

    fun failed(identity: String) {
        entries.remove(StreamPreviewSelectionPolicy.normalizeIdentity(identity))
    }

    fun retainOnly(identity: String) {
        val normalized = StreamPreviewSelectionPolicy.normalizeIdentity(identity)
        entries.keys.retainAll { it == normalized }
    }

    fun clear() {
        entries.clear()
    }

    fun activeIdentities(): Set<String> = entries.keys.toSet()

    private class Entry(
        var lastVisibleAtMs: Long,
        var offscreenSinceMs: Long? = null,
    )
}

/** Schedules the coordinator's next lifecycle reconciliation even without viewport updates. */
class StreamPreviewLifecycleReconciler(
    private val lifecycle: StreamPreviewLifecycle,
    private val schedule: (delayMs: Long, callback: () -> Unit) -> (() -> Unit),
    private val onExpired: () -> Unit,
) {
    private var scheduledExpiryAtMs: Long? = null
    private var cancelScheduled: (() -> Unit)? = null

    fun reconcile(nowMs: Long, additionalDeadlines: Collection<Long> = emptyList()) {
        var expiryAtMs = lifecycle.nextExpiryAtMs()
        additionalDeadlines.forEach { deadline ->
            val currentExpiryAtMs = expiryAtMs
            if (currentExpiryAtMs == null || deadline < currentExpiryAtMs) expiryAtMs = deadline
        }
        if (expiryAtMs == null) {
            cancel()
            return
        }
        if (expiryAtMs == scheduledExpiryAtMs && cancelScheduled != null) return

        cancel()
        scheduledExpiryAtMs = expiryAtMs
        cancelScheduled = schedule((expiryAtMs - nowMs).coerceAtLeast(0L)) {
            scheduledExpiryAtMs = null
            cancelScheduled = null
            onExpired()
        }
    }

    fun cancel() {
        cancelScheduled?.invoke()
        cancelScheduled = null
        scheduledExpiryAtMs = null
    }
}
