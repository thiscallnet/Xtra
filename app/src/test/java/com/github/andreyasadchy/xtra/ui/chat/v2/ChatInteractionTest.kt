package com.github.andreyasadchy.xtra.ui.chat.v2

import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.*
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.*
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatPiece
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatRowCompiler
import com.github.andreyasadchy.xtra.ui.chat.v2.recommendations.EmoteRecommendationCatalog
import com.github.andreyasadchy.xtra.ui.chat.v2.recommendations.EmoteRecommendationEngine
import com.github.andreyasadchy.xtra.ui.chat.v2.ui.recentEmoteKeys
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatInteractionTest {
    private fun emote(name: String) = ChatCatalogEmote(
        name, ChatAssetSpec(ChatAssetKey(name), 28, 28, 28), ChatAssetProvider.SEVEN_TV, animated = true,
    )

    @Test
    fun overlayAndWhitespaceSurvivePlainTextGrouping() {
        val catalog = ChatCatalogSnapshot(1, sevenTv = ScopedEmoteCatalog(channel = mapOf(
            "Wave" to emote("Wave"), "Hat" to emote("Hat").copy(zeroWidth = true),
        )))
        val text = "  hello  there\tWave   Hat\n  Wave!  CLIPS.TWITCH.TV/Slug"
        val row = ChatRowCompiler().compile(
            ChatMessage(ChatMessageId("1"), "2", 0L, null, emptyList(), listOf(ChatSegment.Text(text)),
                text, ChatMessageKind.CHAT), catalog,
        )
        assertEquals(text.replace("   Hat", ""), row.accessibilityText)
        assertEquals("Slug", row.clipPreviews.single().slug)
        assertEquals("Hat", row.pieces.filterIsInstance<ChatPiece.Emote>().single().asset.overlays.single().key.value)
        assertEquals(setOf(ChatAssetKey("Wave"), ChatAssetKey("Hat")), recentEmoteKeys(listOf(row)))
        val many = (0..20).map { ChatPiece.Emote(emote("$it").asset, "$it") }
        assertEquals(8, recentEmoteKeys(listOf(row.copy(pieces = many))).size)
        assertEquals(emptySet<ChatAssetKey>(), recentEmoteKeys(listOf(row) + List(4) { row.copy(pieces = emptyList()) }))
    }

    @Test
    fun boundedResultsKeepExactPrefixAndFuzzyOrderAndHighlightIndexes() {
        val catalog = EmoteRecommendationCatalog(
            listOf("Bxb", "BoatBoy", "bbz", "BBC", "BB", "aBB", "bba").map(::emote),
        )
        val engine = EmoteRecommendationEngine(maxResults = 4)
        val results = engine.recommend("bB", "1", catalog, emptyList(), "2")
        assertEquals(listOf("BB", "bba", "BBC", "bbz"), results.map { it.emote.name })
        val fuzzy = engine.recommend("bty", "1", catalog, emptyList(), "2").single()
        assertEquals(listOf(0, 3, 6), fuzzy.match.matchedIndexes)
    }
}
