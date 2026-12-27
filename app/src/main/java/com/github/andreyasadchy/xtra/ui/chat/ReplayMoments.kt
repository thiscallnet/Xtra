package com.github.andreyasadchy.xtra.ui.chat

/** Only replay rows already presented to this viewer belong in this session index. */
class ReplayMoments(private val capacity: Int = 10_000) {
    init { require(capacity > 0) }

    data class Row(
        val positionMs: Long,
        val login: String?,
        val displayName: String?,
        val text: String,
    )

    private val rows = LinkedHashMap<Any, Row>(128, 0.75f, true)

    // Called on the replay UI scope. Do not retain badges, emote assets or raw payloads.
    fun add(id: String?, row: Row) {
        if (row.positionMs < 0 || row.text.isBlank()) return
        val key = id?.takeIf { it.isNotBlank() } ?: row
        rows[key] = row
        if (rows.size > capacity) rows.remove(rows.keys.first())
    }

    /** Snapshot on the replay scope before moving search and histogram work off the UI thread. */
    fun snapshot() = Snapshot(rows.values.toList())

    class Snapshot(private val rows: List<Row>) {
        val isEmpty get() = rows.isEmpty()

        fun recent() = rows.takeLast(5).asReversed()

        fun search(query: String, limit: Int = Int.MAX_VALUE): List<Row> {
            val term = query.trim()
            if (term.isEmpty() || limit <= 0) return emptyList()
            return rows.asSequence().filter {
                it.text.contains(term, ignoreCase = true) ||
                    it.login?.contains(term, ignoreCase = true) == true ||
                    it.displayName?.contains(term, ignoreCase = true) == true
            }.sortedBy { it.positionMs }.take(limit).toList()
        }

        /** Counts only observed messages. A missing bucket does not imply the stream was quiet. */
        data class Bin(val count: Int, val firstMs: Long)

        fun activity(durationMs: Long, buckets: Int): Map<Int, Bin> {
            if (durationMs <= 0 || buckets <= 0) return emptyMap()
            val counts = mutableMapOf<Int, Bin>()
            for (row in rows) {
                if (row.positionMs > durationMs) continue
                val bucket = (row.positionMs.toDouble() / durationMs * buckets).toInt().coerceAtMost(buckets - 1)
                val previous = counts[bucket]
                counts[bucket] = Bin((previous?.count ?: 0) + 1, minOf(row.positionMs, previous?.firstMs ?: Long.MAX_VALUE))
            }
            return counts
        }
    }
}
