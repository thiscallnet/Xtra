package com.github.andreyasadchy.xtra.ui.chat.v2.recommendations

import java.util.Locale

data class ChatUserSuggestion(
    val userId: String?,
    val login: String,
    val displayName: String,
    val profileImageUrl: String? = null,
    val messageCount: Int = 0,
    val lastSeenAt: Long = 0L,
)

data class UsernameRecommendation(
    val user: ChatUserSuggestion,
    val match: FuzzyMatch?,
)

/** Ranks users in the active chat using the same fuzzy matching as emotes. */
class UsernameRecommendationEngine(
    private val matcher: FuzzySubsequenceMatcher = FuzzySubsequenceMatcher(),
    private val maxResults: Int = 8,
) {
    fun recommend(query: String, users: List<ChatUserSuggestion>): List<UsernameRecommendation> {
        val key = query.trim().removePrefix("@").lowercase(Locale.ROOT)
        val blank = key.isBlank()
        val candidates = users.asSequence().mapNotNull { user ->
            if (blank) return@mapNotNull RankedUser(user, null, null, 0)
            val login = user.login.lowercase(Locale.ROOT)
            val display = if (user.displayName == user.login) login else user.displayName.lowercase(Locale.ROOT)
            val loginScore = matcher.scoreNormalized(login, key)
            val displayScore = if (display == login) loginScore else matcher.scoreNormalized(display, key)
            when {
                displayScore > loginScore -> RankedUser(user, login, display, displayScore)
                loginScore != Int.MIN_VALUE -> RankedUser(user, login, login, loginScore)
                else -> null
            }
        }
        // Only the visible suggestions need highlight positions.
        return select(candidates, users.size).map {
            UsernameRecommendation(it.user, it.matchedName?.let { name -> matcher.matchNormalized(name, key) })
        }
    }

    private data class RankedUser(val user: ChatUserSuggestion, val normalizedLogin: String?, val matchedName: String?, val score: Int)

    private fun select(candidates: Sequence<RankedUser>, size: Int): List<RankedUser> {
        val order = compareBy<RankedUser> { if (it.score >= 800_000) 0 else 1 }
            .thenByDescending { it.user.messageCount }
            .thenByDescending { it.score }
            .thenByDescending { it.user.lastSeenAt }
            .thenBy { it.normalizedLogin ?: it.user.login.lowercase(Locale.ROOT) }
        if (size <= 64 || maxResults !in 1..8) {
            return candidates.sortedWith(order).take(maxResults).toList()
        }

        // Insert after equal entries to preserve the stable sort's source order.
        val best = ArrayList<RankedUser>(maxResults)
        for (candidate in candidates) {
            if (best.size == maxResults && order.compare(candidate, best.last()) >= 0) continue
            var index = 0
            while (index < best.size && order.compare(candidate, best[index]) >= 0) index++
            if (best.size == maxResults) best.removeAt(best.lastIndex)
            best.add(index, candidate)
        }
        return best
    }
}
