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
        val start = normalizedCandidate.indexOf(normalizedQuery[0])
        if (start < 0) return null
        val indexes = ArrayList<Int>(normalizedQuery.length)
        indexes.add(start)
        var end = start
        var consecutivePairs = 0
        for (i in 1 until normalizedQuery.length) {
            val next = normalizedCandidate.indexOf(normalizedQuery[i], end + 1)
            if (next < 0) return null
            if (next == end + 1) consecutivePairs++
            indexes.add(next)
            end = next
        }
        val span = end - start + 1
        val gapCount = span - indexes.size
        val score = when {
            normalizedCandidate == normalizedQuery -> 1_000_000
            normalizedCandidate.startsWith(normalizedQuery) -> 800_000
            normalizedCandidate.contains(normalizedQuery) -> 700_000
            else -> 400_000
        } + consecutivePairs * 5_000 - gapCount * 750 - start * 1_000 - span

        return FuzzyMatch(
            score = score,
            matchedIndexes = indexes,
            startIndex = start,
            span = span,
            gapCount = gapCount,
            consecutivePairs = consecutivePairs,
        )
    }
}
