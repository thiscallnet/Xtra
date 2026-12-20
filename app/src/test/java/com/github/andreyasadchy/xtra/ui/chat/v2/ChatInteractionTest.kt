package com.github.andreyasadchy.xtra.ui.chat.v2

import com.github.andreyasadchy.xtra.model.chat.ChatMessage as LegacyChatMessage
import com.github.andreyasadchy.xtra.model.chat.EmoteUsage
import com.github.andreyasadchy.xtra.model.ui.User
import com.github.andreyasadchy.xtra.ui.chat.cardReplyName
import com.github.andreyasadchy.xtra.ui.chat.forUserCard
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.*
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.*
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatPiece
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatRowCompiler
import com.github.andreyasadchy.xtra.ui.chat.v2.recommendations.EmoteRecommendationCatalog
import com.github.andreyasadchy.xtra.ui.chat.v2.recommendations.EmoteRecommendationEngine
import com.github.andreyasadchy.xtra.ui.chat.v2.recommendations.EmoteUsageKeys
import com.github.andreyasadchy.xtra.ui.chat.v2.ui.recentEmoteKeys
import com.github.andreyasadchy.xtra.model.misc.FFZGlobalResponse
import com.github.andreyasadchy.xtra.repository.globalEmotes
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatInteractionTest {
    @Test
    fun replyNameOnlyUsesTheLoadedProfileForItsOwnMessages() {
        val alice = LegacyChatMessage(userId = "1", userLogin = "alice")
        val bob = LegacyChatMessage(userId = "2", userLogin = "bob", replyParent = alice)
        val profile = User(id = "1", login = "Alice", name = "Alice A")
        assertEquals(null, alice.cardReplyName(null))
        assertEquals("Alice A", alice.cardReplyName(profile))
        assertEquals("Alice A", LegacyChatMessage(userLogin = "alice").cardReplyName(profile))
        assertEquals(null, bob.cardReplyName(profile))
        assertEquals("bob", bob.cardReplyName(profile) ?: bob.userLogin)
        assertEquals(null, LegacyChatMessage(userId = "2", userLogin = "alice").cardReplyName(profile))
        assertEquals("Bob B", LegacyChatMessage(userName = "Bob B").cardReplyName(profile))
    }

    @Test
    fun userCardOnlyHidesTheProfileOwnersName() {
        val alice = LegacyChatMessage(type = LegacyChatMessage.USER_MESSAGE, userId = "1", userLogin = "alice")
        val bob = LegacyChatMessage(type = LegacyChatMessage.USER_MESSAGE, userId = "2", userLogin = "bob", replyParent = alice)
        fun authors(message: LegacyChatMessage, ownerId: String?) = ChatRowCompiler().compile(
            ChatMessage(ChatMessageId("message"), "channel", 0L,
                ChatUser(message.userId, message.userLogin, message.userLogin, null), emptyList(),
                listOf(ChatSegment.Text("Hi")), "Hi", ChatMessageKind.CHAT),
        ).forUserCard(message, ownerId, "Alice").pieces.filterIsInstance<ChatPiece.Username>().map { it.value }

        assertEquals(emptyList<String>(), authors(alice, alice.userId))
        assertEquals(listOf("bob"), authors(bob, alice.userId))
        assertEquals(emptyList<String>(), authors(alice, null))
        assertEquals(listOf("bob"), authors(bob, null))
    }

    @Test
    fun boundedEmoteRankingMatchesFullRankingAndHighlights() {
        val catalog = EmoteRecommendationCatalog(
            (0 until 300).map { emote("Kappa${it * 107 % 300}") } +
                listOf("K", "kappa", "kaPpa", "kkappa", "aKappa", "k_ap_pa", "kxxka").map(::emote)
        )
        val all = EmoteRecommendationEngine(maxResults = catalog.emotes.size)
        val bounded = EmoteRecommendationEngine(maxResults = 7)
        for (query in listOf("k", "kap", "KAPPA", "k1", "k_p", "kk", "kxxka", "missing")) {
            assertEquals(
                all.recommend(query, "2", catalog, emptyList(), "1").take(7),
                bounded.recommend(query, "2", catalog, emptyList(), "1"),
            )
        }
    }

    @Test
    fun usedFuzzyMatchesKeepUsageRecencyAndHighlightsAcrossHundredsOfHits() {
        val emotes = List(300) { emote("Kappa$it") }
        val usage = emotes.take(10).mapIndexed { index, item ->
            EmoteUsage(
                "1", EmoteUsageKeys.forEmote(item, "2", "1"), item.provider.name, item.id,
                item.scope.name, null, if (index == 3) 2L else 1L, index.toLong(),
            )
        }
        val results = EmoteRecommendationEngine().recommend(
            "kp", "2", EmoteRecommendationCatalog(emotes), usage, "1",
        )
        assertEquals(listOf(3, 9, 8, 7, 6, 5, 4, 2, 1, 0).map(emotes::get), results.map { it.emote })
        results.forEach { assertEquals(listOf(0, 2), it.match.matchedIndexes) }
    }

    private fun emote(name: String) = ChatCatalogEmote(
        name, ChatAssetSpec(ChatAssetKey(name), 28, 28, 28), ChatAssetProvider.SEVEN_TV, animated = true,
    )

    private val effectsCatalog = ChatCatalogSnapshot(
        revision = 1,
        sevenTv = ScopedEmoteCatalog(channel = mapOf(
            "Cat" to emote("Cat"), "Hat" to emote("Hat").copy(zeroWidth = true),
        )),
        ffz = ScopedEmoteCatalog(global = mapOf("ffzX" to 3, "ffzY" to 5, "ffzW" to 9, "future" to 257)
            .mapValues { (name, flags) -> emote(name).copy(provider = ChatAssetProvider.FFZ, ffzModifierFlags = flags) }),
    )

    private fun effects(text: String, enabled: Boolean = true, base: ChatSegment.Emote? = null) =
        ChatRowCompiler(enableOverlayEmotes = enabled).compile(
            ChatMessage(ChatMessageId("1"), "2", 0L, null, emptyList(),
                listOfNotNull(base, ChatSegment.Text(text)), text, ChatMessageKind.CHAT), effectsCatalog,
        ).pieces.filterIsInstance<ChatPiece.Emote>()

    @Test
    fun modifiersOnlyAffectThePrecedingOccurrence() {
        assertEquals(listOf(0, 2), effects("Cat Cat ffzX").map { it.asset.effects })
        assertEquals(listOf(2, 0), effects("Cat ffzX Cat").map { it.asset.effects })
        val combined = effects("Cat Hat ffzX   ffzX ffzY ffzW").single()
        assertEquals(14, combined.asset.effects)
        assertEquals(56, combined.asset.compositionWidth)
        assertEquals("Hat", combined.asset.overlays.single().key.value)
        assertEquals("Cat", combined.interaction?.name)
        val native = ChatSegment.Emote(emote("Kappa").asset, "Kappa", false)
        assertEquals(2, effects(" ffzX", base = native).single().asset.effects)
        assertEquals(0, native.asset.effects)
    }

    @Test
    fun subscriberEffectsFollowTheSenderIndependentlyOfTheViewer() {
        val response = Json.decodeFromString<FFZGlobalResponse>(
            """{"default_sets":[1],"sets":{
                "1":{"emoticons":[{"id":720508,"name":"ffzX","modifier":true,"modifier_flags":3,"urls":{"1":"x"}}]},
                "2":{"emoticons":[{"id":720510,"name":"ffzRainbow","modifier":true,"modifier_flags":2049,"urls":{"1":"r"}}]}
            },"users":{"2":["Alice"]}}""",
        )
        assertEquals(3, response.globalEmotes(false).single().ffzModifierFlags)
        val restricted = response.globalEmotes(true).single { it.name == "ffzRainbow" }
        val rainbow = emote("ffzRainbow").copy(
            provider = ChatAssetProvider.FFZ, ffzModifierFlags = restricted.ffzModifierFlags,
            ffzUsers = restricted.ffzUsers, viewerCanUse = false,
        )
        val catalog = effectsCatalog.copy(ffz = ScopedEmoteCatalog(global = mapOf(rainbow.name to rainbow)))
        assertEquals(emptyList<ChatCatalogEmote>(), catalog.ffz.sendableValues())
        fun render(login: String?) = ChatRowCompiler().compile(
            ChatMessage(ChatMessageId("1"), "2", 0L, ChatUser("3", login, "Alice", null), emptyList(),
                listOf(ChatSegment.Text("Cat ffzRainbow")), "Cat ffzRainbow", ChatMessageKind.CHAT), catalog,
        )
        assertEquals(2048, render("ALICE").pieces.filterIsInstance<ChatPiece.Emote>().single().asset.effects)
        assertEquals(0, render("bob").pieces.filterIsInstance<ChatPiece.Emote>().single().asset.effects)
        assertEquals(true, render(null).accessibilityText.endsWith("Cat ffzRainbow"))
        val allowed = rainbow.copy(viewerCanUse = true)
        assertEquals(listOf(allowed), ScopedEmoteCatalog(global = mapOf(allowed.name to allowed)).sendableValues())
    }

    @Test
    fun detachedDisabledAndUnknownModifiersKeepTheirOwnIcons() {
        assertEquals("ffzX", effects("ffzX").single().asset.key.value)
        assertEquals(2, effects("Cat text ffzX").size)
        assertEquals(2, effects("Cat ffzX", enabled = false).size)
        assertEquals(2, effects("Cat future").size)
        assertEquals(2, effects("Cat\nffzX").size)
        assertEquals(3, FfzEffects.legacyFlags("720508"))
        assertEquals(0, FfzEffects.legacyFlags("ffzX"))
    }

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
