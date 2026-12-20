package com.github.andreyasadchy.xtra.ui.chat.v2.recommendations

import java.util.Locale

data class FuzzyMatch(
    val score: Int,
    val matchedIndexes: List<Int>,
    val startIndex: Int,
    val span: Int,
    val gapCount: Int,
    val consecutivePairs: Int,
)

/** Matches every query character in order, while allowing gaps in the candidate. */
class FuzzySubsequenceMatcher {
    fun match(candidate: String, query: String): FuzzyMatch? =
        matchNormalized(candidate.lowercase(Locale.ROOT), query.lowercase(Locale.ROOT))

    internal fun matchNormalized(normalizedCandidate: String, normalizedQuery: String): FuzzyMatch? {
        if (normalizedQuery.isEmpty() || normalizedQuery.length > normalizedCandidate.length) return null
        val indexes = ArrayList<Int>(normalizedQuery.length)
        val score = scoreNormalized(normalizedCandidate, normalizedQuery, indexes)
        if (indexes.size != normalizedQuery.length || indexes.isEmpty()) return null
        val span = indexes.last() - indexes.first() + 1
        val consecutivePairs = (1 until indexes.size).count { indexes[it] == indexes[it - 1] + 1 }
        return FuzzyMatch(score, indexes, indexes.first(), span, span - indexes.size, consecutivePairs)
    }

    /** Ranking needs only the score. Materialize highlight positions for the winners. */
    internal fun scoreNormalized(
        normalizedCandidate: String,
        normalizedQuery: String,
        indexes: MutableList<Int>? = null,
    ): Int {
        val length = normalizedQuery.length
        if (length == 0 || length > normalizedCandidate.length) return Int.MIN_VALUE
        if (normalizedCandidate.startsWith(normalizedQuery)) {
            if (indexes != null) for (i in 0 until length) indexes.add(i)
            val base = if (normalizedCandidate.length == length) 1_000_000 else 800_000
            return base + (length - 1) * 5_000 - length
        }
        val start = normalizedCandidate.indexOf(normalizedQuery[0])
        if (start < 0) return Int.MIN_VALUE
        indexes?.add(start)
        var end = start
        var consecutivePairs = 0
        for (i in 1 until length) {
            val next = normalizedCandidate.indexOf(normalizedQuery[i], end + 1)
            if (next < 0) return Int.MIN_VALUE
            if (next == end + 1) consecutivePairs++
            indexes?.add(next)
            end = next
        }
        val span = end - start + 1
        val base = if (normalizedCandidate.contains(normalizedQuery)) 700_000 else 400_000
        return base + consecutivePairs * 5_000 - (span - length) * 750 - start * 1_000 - span
    }
}
