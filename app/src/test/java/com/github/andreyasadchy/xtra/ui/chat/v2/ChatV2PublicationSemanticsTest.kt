package com.github.andreyasadchy.xtra.ui.chat.v2

import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessage
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessageId
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessageKind
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetKey
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetSpec
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatBadgeRef
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatSessionKey
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatUser
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatAssetProvider
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogEmote
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogSnapshot
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogState
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ScopedEmoteCatalog
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.isReadyForChatPublication
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatPresentationSnapshot
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatPiece
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatRowCompiler
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatSegment
import com.github.andreyasadchy.xtra.ui.chat.v2.ui.isReadyForChatPublication as isPresentationReady
import com.github.andreyasadchy.xtra.ui.chat.hydratedRecommendationSnapshots
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatV2PublicationSemanticsTest {
    @Test
    fun composerSkipsStatusChangesButPublishesClearsAndReplacements() = runBlocking {
        val snapshot = ChatCatalogSnapshot(1)
        val ready = ChatCatalogState(snapshot, hydrated = true)
        val replacement = snapshot.copy()
        val updates = flowOf(
            ready, ready.copy(refreshFailed = true), ready.copy(hydrated = false),
            ready, ready.copy(snapshot = replacement),
        ).hydratedRecommendationSnapshots().toList()
        assertEquals(listOf(snapshot, null, snapshot, replacement), updates)
        assertTrue(updates.last() === replacement)
    }

    @Test
    fun badgeSettlementGatesOnlyBadgeEnabledPublication() {
        val unsettled = ChatCatalogState(
            ChatCatalogSnapshot(0),
            hydrated = true,
            badgesSettled = false,
            structuralCatalogSettled = false,
        )
        val structural = unsettled.copy(structuralCatalogSettled = true)
        val settled = structural.copy(badgesSettled = true)

        assertEquals(false, unsettled.isReadyForChatPublication(showBadges = true))
        assertEquals(false, structural.isReadyForChatPublication(showBadges = true))
        assertEquals(true, settled.isReadyForChatPublication(showBadges = true))
        assertEquals(false, unsettled.isReadyForChatPublication(showBadges = false))
        assertEquals(true, structural.isReadyForChatPublication(showBadges = false))
    }

    @Test
    fun failedInitialRewardLoadDoesNotBlockForever() {
        val state = ChatCatalogState(
            snapshot = ChatCatalogSnapshot(0),
            hydrated = true,
            badgesSettled = true,
            structuralCatalogSettled = true,
        )
        val rewardMessage = message("reward", 1L).copy(rewardId = "missing-reward")

        assertEquals(
            true,
            isPresentationReady(state, showBadges = true, messages = listOf(rewardMessage), rewardCatalogSettled = true),
        )
        val row = ChatRowCompiler().compile(rewardMessage, ChatCatalogSnapshot(0))
        assertTrue(row.pieces.none { it is ChatPiece.RewardIcon })
        assertTrue(row.pieces.any { it is ChatPiece.Text })
    }

    @Test
    fun provisionalThirdPartyCatalogRecoveryUpgradesExistingMessage() {
        val session = ChatSessionKey("channel", 20L)
        val message = message("first", 1L).copy(segments = listOf(ChatSegment.Text("OMEGALUL")))
        val emote = ChatCatalogEmote(
            name = "OMEGALUL",
            asset = ChatAssetSpec(ChatAssetKey("https://cdn.example/omegalul.png"), 28, 28, 28),
            provider = ChatAssetProvider.SEVEN_TV,
            animated = false,
        )
        val compiler = ChatRowCompiler()
        val presentation = ChatPresentationSnapshot()

        val provisionalRow = compiler.compile(
            message,
            presentation.catalogsFor(
                session,
                listOf(message),
                ChatCatalogSnapshot(revision = 1),
                structuralSettled = false,
                badgesSettled = false,
                rewardsSettled = false,
            ).single(),
        )
        val enrichedRow = compiler.compile(
            message,
            presentation.catalogsFor(
                session,
                listOf(message),
                ChatCatalogSnapshot(
                    revision = 2,
                    sevenTv = ScopedEmoteCatalog(global = mapOf(emote.name to emote)),
                ),
                structuralSettled = true,
                badgesSettled = true,
                rewardsSettled = true,
            ).single(),
        )

        assertTrue(provisionalRow.pieces.none { it is ChatPiece.Emote })
        assertTrue(enrichedRow.pieces.any { it is ChatPiece.Emote })
    }

    @Test
    fun structuralSettlementUpgradesEmotesBeforeBadgesSettle() {
        val session = ChatSessionKey("channel", 25L)
        val message = message("first", 1L).copy(segments = listOf(ChatSegment.Text("OMEGALUL")))
        val emote = emote("OMEGALUL", ChatAssetProvider.SEVEN_TV)
        val compiler = ChatRowCompiler()
        val presentation = ChatPresentationSnapshot()

        compiler.compile(
            message,
            presentation.catalogsFor(
                session,
                listOf(message),
                ChatCatalogSnapshot(revision = 1),
                structuralSettled = false,
                badgesSettled = false,
                rewardsSettled = true,
            ).single(),
        )
        val rowAfterStructuralSettlement = compiler.compile(
            message,
            presentation.catalogsFor(
                session,
                listOf(message),
                ChatCatalogSnapshot(
                    revision = 2,
                    sevenTv = ScopedEmoteCatalog(global = mapOf(emote.name to emote)),
                ),
                structuralSettled = true,
                badgesSettled = false,
                rewardsSettled = true,
            ).single(),
        )

        assertTrue(rowAfterStructuralSettlement.pieces.any { it is ChatPiece.Emote })
    }

    @Test
    fun cancelledForceRefreshKeepsProvisionalMessageUpgradeable() {
        val session = ChatSessionKey("channel", 26L)
        val message = message("first", 1L).copy(segments = listOf(ChatSegment.Text("OMEGALUL")))
        val emote = emote("OMEGALUL", ChatAssetProvider.SEVEN_TV)
        val compiler = ChatRowCompiler()
        val presentation = ChatPresentationSnapshot()

        compiler.compile(
            message,
            presentation.catalogsFor(
                session,
                listOf(message),
                ChatCatalogSnapshot(revision = 1),
                structuralSettled = false,
                badgesSettled = false,
                rewardsSettled = false,
            ).single(),
        )
        compiler.compile(
            message,
            presentation.catalogsFor(
                session,
                listOf(message),
                ChatCatalogSnapshot(revision = 1),
                structuralSettled = false,
                badgesSettled = false,
                rewardsSettled = false,
                forceUpgrade = true,
            ).single(),
        )
        val rowAfterNormalSettlement = compiler.compile(
            message,
            presentation.catalogsFor(
                session,
                listOf(message),
                ChatCatalogSnapshot(
                    revision = 2,
                    sevenTv = ScopedEmoteCatalog(global = mapOf(emote.name to emote)),
                ),
                structuralSettled = true,
                badgesSettled = false,
                rewardsSettled = false,
            ).single(),
        )

        assertTrue(rowAfterNormalSettlement.pieces.any { it is ChatPiece.Emote })
    }

    private fun message(index: Int) = ChatMessage(
        id = ChatMessageId(index.toString()),
        channelId = "channel",
        timestampMs = index.toLong(),
        user = null,
        badges = emptyList(),
        segments = emptyList(),
        kind = ChatMessageKind.CHAT,
    )

    private fun emote(name: String, provider: ChatAssetProvider) = ChatCatalogEmote(
        name = name,
        asset = ChatAssetSpec(ChatAssetKey("https://cdn.example/$name.png"), 28, 28, 28),
        provider = provider,
        animated = false,
    )

    private fun message(id: String, timestampMs: Long) = ChatMessage(
        id = ChatMessageId(id),
        channelId = "channel",
        timestampMs = timestampMs,
        user = null,
        badges = emptyList(),
        segments = emptyList(),
        kind = ChatMessageKind.CHAT,
    )

    private fun message(id: String, timestampMs: Long, badge: ChatBadgeRef) = ChatMessage(
        id = ChatMessageId(id),
        channelId = "channel",
        timestampMs = timestampMs,
        user = ChatUser("user-$id", id, id, null),
        badges = listOf(badge),
        segments = emptyList(),
        kind = ChatMessageKind.CHAT,
    )
}
