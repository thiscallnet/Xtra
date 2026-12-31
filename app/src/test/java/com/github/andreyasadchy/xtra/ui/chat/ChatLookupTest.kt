package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatAssetProvider
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogEmote
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogSnapshot
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatEmoteScope
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ScopedEmoteCatalog
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.viewerSendableValues
import com.github.andreyasadchy.xtra.ui.chat.v2.recommendations.EmoteRecommendationCatalog
import com.github.andreyasadchy.xtra.ui.chat.v2.recommendations.EmoteRecommendationEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class ChatLookupTest {
    private val engine = EmoteRecommendationEngine()
    private val emote = ChatCatalogEmote("Wave", EmojiPickerCatalog.items.first().artwork, ChatAssetProvider.SEVEN_TV, false)

    @Test
    fun initialLookupPreservesOrderAliasesAndExactPins() {
        val items = EmojiPickerCatalog.items
        val mixed = EmoteRecommendationCatalog(listOf(emote.copy(name = "Smile")), items)
        val scanned = mixed.copy(emojis = items.toList())
        for (query in listOf(":s", ":SM", ":smile:", ":satisfied", ":+1", ":-1", ":\u017F", ":xyzzy")) {
            assertEquals(
                query, engine.recommend(query, "1", scanned, emptyList(), "2"),
                engine.recommend(query, "1", mixed, emptyList(), "2"),
            )
        }
        val exact = engine.recommend(":SMILE:", "1", mixed, emptyList(), "2").first()
        assertEquals("smile", exact.emoji?.matchedAlias)
        assertEquals((0..4).toList(), exact.match.matchedIndexes)
    }

    @Test
    fun customCatalogKeepsBestAliasAndStableTies() {
        val item = EmojiPickerCatalog.items.first().copy(aliases = listOf("foo", "food", "fool"))
        val other = item.copy(value = EmojiPickerCatalog.items.last().value)
        val catalog = EmoteRecommendationCatalog(emptyList(), listOf(item, other))
        val matches = engine.recommend(":fo", "1", catalog, emptyList(), "2")
        assertEquals(listOf(item.value, other.value), matches.map { it.emoji?.value })
        assertEquals(listOf("fool", "fool"), matches.map { it.emoji?.matchedAlias })
        assertEquals("foo", engine.recommend(":foo", "1", catalog, emptyList(), "2").first().emoji?.matchedAlias)
    }

    @Test
    fun sentWordsKeepProviderPriorityCaseCountsAndFirstSeenOrder() {
        val twitch = emote.copy(provider = ChatAssetProvider.TWITCH, id = "t")
        val channel = emote.copy(name = "Clap", scope = ChatEmoteScope.CHANNEL, id = "c")
        val snapshot = ChatCatalogSnapshot(
            revision = 1,
            twitch = mapOf("Wave" to twitch, "Clap" to twitch.copy(name = "Clap", id = " ")),
            sevenTv = ScopedEmoteCatalog(
                channel = mapOf("Clap" to channel),
                global = mapOf("Wave" to emote, "Clap" to emote.copy(name = "Clap")),
            ),
        )
        assertEquals(listOf(twitch, channel), snapshot.viewerSendableValues())
        val usage = engine.usageInMessage(snapshot, "Clap wave Wave\tClap Wave! hello", "42", 7, "123")
        assertEquals(listOf("c", "t"), usage.map { it.emoteId })
        assertEquals(listOf(2L, 1L), usage.map { it.count })
        assertEquals(listOf("42", null), usage.map { it.channelId })
        assertSame(snapshot.sendableByName, snapshot.sendableByName)
    }

    @Test
    fun changingViewerEntitlementsRebuildsTheLookupEvenAtTheSameRevision() {
        val personal = emote.copy(scope = ChatEmoteScope.PERSONAL)
        val catalog = ScopedEmoteCatalog(
            global = mapOf("Wave" to emote.copy(viewerCanUse = false)),
            personal = mapOf("mine" to mapOf("Wave" to personal)),
            viewerPersonalSetIds = setOf("mine"),
        )
        val original = ChatCatalogSnapshot(1, sevenTv = catalog)
        assertSame(personal, engine.resolveSentToken(original, "Wave"))
        val updated = original.copy(sevenTv = catalog.copy(viewerPersonalSetIds = emptySet()))
        assertNull(engine.resolveSentToken(updated, "Wave"))
        assertSame(personal, engine.resolveSentToken(original, "Wave"))
    }

    @Test
    fun aliasesInSuccessiveLinksRemainLiteralDuringTypingAndReplacement() {
        val alias = ":grinning:"
        val emoji = EmojiPickerCatalog.findByAlias(alias)!!.value
        val first = "https://example.org/$alias/$alias"
        val second = "localhost:8080/$alias"
        val text = "$alias $first :GRINNING: $second \\$alias :unknown_alias: $alias"
        val matches = EmojiPickerCatalog.findAliasMatches(text)
        assertEquals(listOf(0, text.indexOf(":GRINNING:"), text.lastIndexOf(alias)), matches.map { it.start })
        assertEquals(listOf(alias, ":GRINNING:", alias), matches.map { text.substring(it.start, it.end) })
        assertEquals("$emoji $first $emoji $second $alias :unknown_alias: $emoji", EmojiPickerCatalog.replaceAliases(text))
        assertNull(EmojiPickerCatalog.findAliasPrefixAtCursor(first, first.length))
        assertEquals(text.lastIndexOf(alias), EmojiPickerCatalog.findAliasPrefixAtCursor(text, text.length)?.start)
    }
}
