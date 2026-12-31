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
    internal val emotesByName by lazy { emotes.associateBy(ChatCatalogEmote::name) }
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
        // The DAO records the ID alongside the scoped key. Most catalog entries
        // have never been used. Only construct full keys for IDs in the history.
        val usedIds = if (usage.isEmpty()) emptySet() else usage.mapTo(HashSet(), EmoteUsage::emoteId)
        val usageByKey = usage.associateBy(EmoteUsage::usageKey)
        val queryKey = normalizedQuery.lowercase(Locale.ROOT)
        val results = ArrayList<RankedSuggestion>(maxResults)
        // Keep only visible rows, preserving catalog order on ties. Highlight
        // positions are only needed after usage, emoji and fuzzy ranking settle.
        fun offer(candidate: RankedSuggestion) {
            var index = results.size
            if (index == maxResults && candidate >= results.last()) return
            while (index > 0 && candidate < results[index - 1]) index--
            if (results.size == maxResults) results.removeAt(results.lastIndex)
            results.add(index, candidate)
        }

        fun materialize() = results.map { row ->
            if (row.emoji != null) {
                val alias = checkNotNull(row.alias)
                EmoteRecommendation(
                    emojiAsCatalogEmote(row.emoji), checkNotNull(matcher.match(alias, emojiSearchQuery)),
                    0L, 0L, row.emoji.copy(matchedAlias = alias),
                )
            } else {
                val match = checkNotNull(matcher.matchNormalized(row.name, queryKey))
                EmoteRecommendation(checkNotNull(row.emote), match, row.useCount, row.lastUsedAt)
            }
        }

        val names = catalog.searchNames
        catalog.emotes.forEachIndexed { index, emote ->
            val name = names[index]
            val score = matcher.scoreNormalized(name, queryKey)
            if (score == Int.MIN_VALUE) return@forEachIndexed
            val record = if (emote.id in usedIds) {
                usageByKey[EmoteUsageKeys.forEmote(emote, channelId, viewerId)]
            } else null
            offer(RankedSuggestion(emote, name, score, record?.useCount ?: 0L, record?.lastUsedAt ?: 0L))
        }
        if (!includeEmojis || emojiSearchQuery.isBlank()) return materialize()
        val exact = if (trimmedQuery.startsWith(":")) {
            EmojiPickerCatalog.findByAlias(if (trimmedQuery.endsWith(":")) trimmedQuery else "$trimmedQuery:")
        } else null
        var pinned: RankedSuggestion? = null
        val emojiKey = emojiSearchQuery.lowercase(Locale.ROOT)
        val candidates = if (catalog.emojis.isNotEmpty() && catalog.emojis === EmojiPickerCatalog.items) {
            EmojiPickerCatalog.candidatesForInitial(emojiSearchQuery.first())
        } else catalog.emojis
        for (emoji in candidates) {
            var bestAlias: String? = null
            var bestScore = Int.MIN_VALUE
            for (alias in emoji.aliases) {
                if (!alias.startsWith(emojiSearchQuery, ignoreCase = true)) continue
                val score = matcher.scoreNormalized(alias.lowercase(Locale.ROOT), emojiKey)
                if (score == Int.MIN_VALUE) continue
                if (score > bestScore || (score == bestScore && bestAlias != null && alias > bestAlias)) {
                    bestAlias = alias
                    bestScore = score
                }
            }
            val candidate = RankedSuggestion(
                null, emoji.name.lowercase(Locale.ROOT), bestScore, 0L, 0L, emoji, bestAlias ?: continue,
            )
            if (emoji.name == exact?.name && (pinned == null || candidate < pinned)) {
                pinned?.let(::offer)
                pinned = candidate
            } else offer(candidate)
        }
        pinned?.let {
            if (results.size == maxResults) results.removeAt(results.lastIndex)
            results.add(0, it)
        }
        return materialize()
    }

    private class RankedSuggestion(
        val emote: ChatCatalogEmote?,
        val name: String,
        val score: Int,
        val useCount: Long,
        val lastUsedAt: Long,
        val emoji: EmojiPickerItem? = null,
        val alias: String? = null,
    ) : Comparable<RankedSuggestion> {
        private val group = when {
            emoji != null -> 1
            score >= 700_000 -> 0
            else -> 2
        }

        override fun compareTo(other: RankedSuggestion): Int {
            if (group != other.group) return group.compareTo(other.group)
            if (useCount != other.useCount) return other.useCount.compareTo(useCount)
            if (score != other.score) return other.score.compareTo(score)
            if (lastUsedAt != other.lastUsedAt) return other.lastUsedAt.compareTo(lastUsedAt)
            if (name != other.name) return name.compareTo(other.name)
            // All emoji share a provider and their IDs have the same "emoji:" prefix.
            if (emoji != null) return emoji.name.compareTo(checkNotNull(other.emoji).name)
            val left = checkNotNull(emote)
            val right = checkNotNull(other.emote)
            if (left.provider != right.provider) return left.provider.name.compareTo(right.provider.name)
            return left.id.compareTo(right.id)
        }
    }

    private fun emojiAsCatalogEmote(emoji: EmojiPickerItem): ChatCatalogEmote = ChatCatalogEmote(
        name = emoji.name,
        asset = emoji.artwork,
        provider = ChatAssetProvider.UNICODE_EMOJI,
        animated = false,
        id = "emoji:${emoji.name}",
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
