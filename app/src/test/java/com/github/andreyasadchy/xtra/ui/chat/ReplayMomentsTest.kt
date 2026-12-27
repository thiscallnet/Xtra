package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.model.chat.Badge
import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import com.github.andreyasadchy.xtra.model.chat.TwitchEmote
import org.junit.Assert.assertEquals
import org.junit.Test

class ReplayMomentsTest {
    @Test fun searchPreservesReplayDecorationsWithoutRawPayloads() {
        val index = ReplayMoments()
        val message = ChatMessage(
            type = ChatMessage.USER_MESSAGE, userName = "Luna", userLogin = "luna",
            color = "#127ABB", message = "Kappa", fullMsg = "raw",
            badges = listOf(Badge("moderator", "1")), emotes = listOf(TwitchEmote("25", "Kappa")),
        )
        repeat(2) { index.record(12000, message) }
        val result = requireNotNull(index.snapshot().search("luna").single().message)
        assertEquals(message.badges, result.badges)
        assertEquals(message.emotes, result.emotes)
        assertEquals(message.color, result.color)
        assertEquals(null, result.fullMsg)
    }

    private fun row(position: Long, text: String) = ReplayMoments.Row(position, "caster", "Hráč", text)

    @Test fun revisitingDoesNotInflateActivityOrMergeDifferentIds() {
        val index = ReplayMoments()
        repeat(3) { index.add("a", row(50, "GG")) }
        index.add("b", row(50, "GG"))
        index.add(null, row(0, "Start"))
        index.add(null, row(0, "Start"))
        index.add("c", row(100, "End"))
        index.add("d", row(101, "Out of range"))
        assertEquals(mapOf(0 to 1, 2 to 2, 3 to 1), index.snapshot().activity(100, 4).mapValues { it.value.count })
        assertEquals(true, index.snapshot().activity(0, 4).isEmpty())
    }

    @Test fun activityJumpsToEarliestMessageAndRecentRowsFollowRewinds() {
        val index = ReplayMoments(2)
        index.add("a", row(34, "late"))
        index.add("b", row(25, "early"))
        index.add("a", row(34, "late"))
        assertEquals(25L, index.snapshot().activity(100, 2).getValue(0).firstMs)
        index.add("c", row(2, "rewind"))
        assertEquals(listOf(2L, 34L), index.snapshot().recent().map { it.positionMs })
    }

    @Test fun searchOrdersRewindsAndMatchesNamesAndEmoteText() {
        val index = ReplayMoments(2)
        index.add("a", row(200, "Kappa"))
        index.add("b", row(10, "kappa"))
        val snapshot = index.snapshot()
        index.add("c", row(400, "new"))
        assertEquals(listOf(10L, 200L), snapshot.search(" KAPPA ").map { it.positionMs })
        assertEquals(1, snapshot.search("CASTER", 1).size)
        assertEquals(2, snapshot.search("hráč").size)
        assertEquals(1, index.snapshot().search("kappa").size)
        assertEquals(emptyList<ReplayMoments.Row>(), snapshot.search("  "))
    }
}
