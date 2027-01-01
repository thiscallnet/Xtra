package com.github.andreyasadchy.xtra.ui.player

/** Process-local only. Keep failed templates available as a last resort. */
internal class StreamProxyCooldown {
    private val failures = mutableMapOf<String, Long>()

    @Synchronized
    fun failed(template: String, nowMs: Long) {
        failures[template] = nowMs
    }

    @Synchronized
    fun order(templates: List<String>, nowMs: Long): List<String> {
        failures.entries.removeAll { nowMs - it.value >= 60_000L || it.key !in templates }
        return templates.sortedBy { it in failures }
    }

    companion object {
        val shared = StreamProxyCooldown()
    }
}
