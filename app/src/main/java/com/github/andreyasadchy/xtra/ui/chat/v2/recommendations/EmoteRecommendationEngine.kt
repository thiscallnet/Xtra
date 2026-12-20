package com.github.andreyasadchy.xtra.ui.chat.v2.recommendations

import com.github.andreyasadchy.xtra.model.chat.EmoteUsage
import com.github.andreyasadchy.xtra.repository.EmoteUsageIncrement
import com.github.andreyasadchy.xtra.ui.chat.EmojiPickerCatalog
import com.github.andreyasadchy.xtra.ui.chat.EmojiPickerItem
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatAssetProvider
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogEmote
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogSnapshot
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatEmoteScope
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.viewerSendableValues
import java.util.Locale

data class EmoteRecommendationCatalog(
    val emotes: List<ChatCatalogEmote>,
    val emojis: List<EmojiPickerItem> = emptyList(),
) {
    internal val searchNames by lazy { emotes.map { it.name.lowercase(Locale.ROOT) } }
}

data class EmoteRecommendationState(
    val viewerId: String,
    val catalog: EmoteRecommendationCatalog,
    val usage: List<EmoteUsage>,
)

data class EmoteRecommendation(
    val emote: ChatCatalogEmote,
    val match: FuzzyMatch,
    val useCount: Long,
    val lastUsedAt: Long,
    val emoji: EmojiPickerItem? = null,
)

object EmoteUsageKeys {
    const val ANONYMOUS_VIEWER_ID = "anonymous"

    fun normalizeViewerId(viewerId: String?): String =
        viewerId?.trim()?.takeIf(String::isNotEmpty) ?: ANONYMOUS_VIEWER_ID

    fun forEmote(
        emote: ChatCatalogEmote,
        channelId: String,
        viewerId: String,
    ): String {
        val usageChannel = channelIdFor(emote.scope, channelId)
        return "${normalizeViewerId(viewerId)}|${emote.provider.name}|${emote.scope.name}|${usageChannel.orEmpty()}|${emote.id}"
    }

    fun channelIdFor(scope: ChatEmoteScope, channelId: String): String? = when (scope) {
        ChatEmoteScope.CHANNEL, ChatEmoteScope.LEGACY_COMBINED -> channelId
        ChatEmoteScope.GLOBAL, ChatEmoteScope.PERSONAL -> null
    }
}

class EmoteRecommendationEngine(
    private val matcher: FuzzySubsequenceMatcher = FuzzySubsequenceMatcher(),
    private val maxResults: Int = 10,
) {
    fun catalog(snapshot: ChatCatalogSnapshot): EmoteRecommendationCatalog =
        EmoteRecommendationCatalog(
            emotes = sendableEmotes(snapshot),
            emojis = EmojiPickerCatalog.items,
        )

    fun recommend(
        query: String,
        channelId: String,
        catalog: EmoteRecommendationCatalog,
        usage: List<EmoteUsage>,
        viewerId: String,
        emojiQuery: String? = null,
        includeEmojis: Boolean = true,
    ): List<EmoteRecommendation> {
        val normalizedQuery = query.trim().removePrefix(":").removeSuffix(":")
        val trimmedQuery = query.trim()
        val emojiSearchQuery = (emojiQuery ?: trimmedQuery
            .removeSuffix(":")
            .substringAfterLast(":")
            .takeWhile { it.isLetterOrDigit() || it == '_' || it == '+' || it == '-' })
            .trim()
            .removePrefix(":")
            .removeSuffix(":")
        if (normalizedQuery.isBlank() || maxResults <= 0) return emptyList()
        val usageByKey = usage.associateBy(EmoteUsage::usageKey)
        val results = ArrayList<EmoteRecommendation>(maxResults)
        // Keep only the visible suggestions, preserving catalog order on ties.
        fun offer(candidate: EmoteRecommendation) {
            var index = results.size
            if (index == maxResults && ranking.compare(candidate, results.last()) >= 0) return
            while (index > 0 && ranking.compare(candidate, results[index - 1]) < 0) index--
            if (results.size == maxResults) results.removeAt(results.lastIndex)
            results.add(index, candidate)
        }

        val queryKey = normalizedQuery.lowercase(Locale.ROOT)
        val names = catalog.searchNames
        // Once every visible slot is a prefix match, an unused non-prefix
        // cannot catch up. Prefix matches have the same span and no gaps.
        val prefixScore = 800_000 + (queryKey.length - 1) * 5_000 - queryKey.length
        var cutoffName = ""
        var cutoffScore = Int.MIN_VALUE
        catalog.emotes.forEachIndexed { index, emote ->
            val name = names[index]
            if (usageByKey.isEmpty() && cutoffScore >= prefixScore && name.length > queryKey.length &&
                (cutoffScore > prefixScore || name > cutoffName)
            ) return@forEachIndexed
            val score = matcher.scoreNormalized(name, queryKey)
            if (score == Int.MIN_VALUE) return@forEachIndexed
            val record = if (usageByKey.isEmpty()) null else usageByKey[EmoteUsageKeys.forEmote(emote, channelId, viewerId)]
            // Before emoji insertion, equal usage and recency leave only score and
            // catalog tie-breakers. Avoid allocating highlight spans for losing rows.
            if (results.size == maxResults && record == null) {
                val last = results.last()
                if (last.useCount == 0L && last.lastUsedAt == 0L &&
                    (score < last.match.score || (score == last.match.score && name > cutoffName))
                ) return@forEachIndexed
            }
            val match = matcher.matchNormalized(name, queryKey) ?: return@forEachIndexed
            offer(EmoteRecommendation(emote, match, record?.useCount ?: 0L, record?.lastUsedAt ?: 0L))
            if (results.size == maxResults) {
                cutoffName = results.last().emote.name.lowercase(Locale.ROOT)
                cutoffScore = results.last().match.score
            }
        }
        if (!includeEmojis || emojiSearchQuery.isBlank()) return results
        val exact = if (trimmedQuery.startsWith(":")) {
            EmojiPickerCatalog.findByAlias(if (trimmedQuery.endsWith(":")) trimmedQuery else "$trimmedQuery:")
        } else null
        var pinned: EmoteRecommendation? = null
        for (emoji in catalog.emojis) {
            var best: EmojiAliasRecommendation? = null
            for (alias in emoji.aliases) {
                if (!alias.startsWith(emojiSearchQuery, ignoreCase = true)) continue
                val match = matcher.match(alias, emojiSearchQuery) ?: continue
                if (best == null || match.score > best.match.score ||
                    (match.score == best.match.score && alias > best.alias)
                ) best = EmojiAliasRecommendation(alias, match)
            }
            val winner = best ?: continue
            val candidate = EmoteRecommendation(
                emojiAsCatalogEmote(emoji), winner.match, 0L, 0L, emoji.copy(matchedAlias = winner.alias),
            )
            if (emoji.name == exact?.name && (pinned == null || ranking.compare(candidate, pinned) < 0)) {
                pinned?.let(::offer)
                pinned = candidate
            } else offer(candidate)
        }
        pinned?.let {
            if (results.size == maxResults) results.removeAt(results.lastIndex)
            results.add(0, it)
        }
        return results
    }

    private val ranking = compareBy<EmoteRecommendation> { recommendationGroup(it) }
        .thenByDescending { it.useCount }
        .thenByDescending { it.match.score }
        .thenByDescending { it.lastUsedAt }
        .thenBy { it.emote.name.lowercase(Locale.ROOT) }
        .thenBy { it.emote.provider.name }
        .thenBy { it.emote.id }

    private fun emojiAsCatalogEmote(emoji: EmojiPickerItem): ChatCatalogEmote = ChatCatalogEmote(
        name = emoji.name,
        asset = emoji.artwork,
        provider = ChatAssetProvider.UNICODE_EMOJI,
        animated = false,
        id = "emoji:${emoji.name}",
    )

    private fun recommendationGroup(recommendation: EmoteRecommendation): Int = when {
        recommendation.emoji != null -> 1
        recommendation.match.score >= 700_000 -> 0
        else -> 2
    }

    private data class EmojiAliasRecommendation(
        val alias: String,
        val match: FuzzyMatch,
    )

    /** Resolves exactly what a whitespace-delimited sent token can refer to in this catalog. */
    fun resolveSentToken(snapshot: ChatCatalogSnapshot, token: String): ChatCatalogEmote? {
        if (token.isEmpty()) return null
        return snapshot.sendableByName[token]
    }

    fun usageInMessage(
        snapshot: ChatCatalogSnapshot,
        message: CharSequence,
        channelId: String,
        usedAt: Long,
        viewerId: String,
    ): List<EmoteUsageIncrement> {
        val increments = LinkedHashMap<String, EmoteUsageIncrement>()
        message.toString().trim().split(WHITESPACE).filter(String::isNotEmpty).forEach { token ->
            val emote = resolveSentToken(snapshot, token) ?: return@forEach
            val key = EmoteUsageKeys.forEmote(emote, channelId, viewerId)
            val previous = increments[key]
            increments[key] = if (previous == null) {
                EmoteUsageIncrement(
                    viewerId = EmoteUsageKeys.normalizeViewerId(viewerId),
                    usageKey = key,
                    provider = emote.provider.name,
                    emoteId = emote.id,
                    scope = emote.scope.name,
                    channelId = EmoteUsageKeys.channelIdFor(emote.scope, channelId),
                    count = 1,
                    lastUsedAt = usedAt,
                )
            } else {
                previous.copy(count = previous.count + 1, lastUsedAt = usedAt)
            }
        }
        return increments.values.toList()
    }

    private fun sendableEmotes(snapshot: ChatCatalogSnapshot): List<ChatCatalogEmote> =
        snapshot.viewerSendableValues()

    private companion object {
        val WHITESPACE = Regex("\\s+")
    }
}
