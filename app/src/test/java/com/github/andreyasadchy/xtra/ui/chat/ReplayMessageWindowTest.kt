package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.model.chat.ChannelPointReward
import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import com.github.andreyasadchy.xtra.ui.chat.ChatViewModel.ChatMutation
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessage as RenderMessage
import com.github.andreyasadchy.xtra.ui.chat.v2.session.ChatTimelineDelta
import com.github.andreyasadchy.xtra.ui.chat.v2.transport.TwitchChatEventParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReplayMessageWindowTest {
    private val history = mutableListOf<ChatMessage>()
    private var revision = 0L
    private var conversions = 0
    private var snapshots = 0
    private var consecutiveAppends = 0

    private fun message(i: Int) = ChatMessage(
        id = i.toString().takeUnless { i % 7 == 0 },
        timestamp = i.toLong(),
        message = "hello $i",
    )

    private fun convert(message: ChatMessage) = TwitchChatEventParser.fromLegacyMessage(message, "channel")

    private fun collector() = ReplayMessageWindow(
        snapshot = {
            snapshots++
            ChatViewModel.ChatSnapshot(revision, history.toList(), consecutiveAppends)
        },
        convert = {
            conversions++
            convert(it)
        },
    )

    private fun append(row: ChatMessage, limit: Int = 600): ChatMutation.Append {
        val trim = appendChatMessageToHistory(history, row, limit)
        return ChatMutation.Append(++revision, listOf(row), trim)
    }

    private var displayed = emptyList<RenderMessage>()

    private fun ReplayMessageWindow.render(event: ChatMutation?, catalog: Long = 1): ReplayMessageWindow.Update {
        val update = requireNotNull(update(event, catalog, revision))
        val expected = history.map(::convert)
        assertEquals(expected, update.messages)
        val applied = when (val delta = update.deltaFor(displayed)) {
            is ChatTimelineDelta.Append -> displayed.drop(delta.evictedCount) + delta.messages
            ChatTimelineDelta.Full -> update.messages
        }
        assertEquals(expected, applied)
        displayed = update.messages
        return update
    }

    @Test fun rollingWindowMatchesFullConversionAndOnlyConvertsTheTail() {
        repeat(600) { append(message(it)) }
        val window = collector()
        var last = window.render(null)
        val initial = last.messages
        repeat(100) {
            val next = window.render(append(message(600 + it)))
            assertEquals(ChatTimelineDelta.Full, next.deltaFor(last.messages.toList()))
            assertEquals(ChatTimelineDelta.Append(next.messages.takeLast(1), 1, 600), next.deltaFor(last.messages))
            last = next
        }
        assertEquals(600 + 100, conversions)
        assertEquals(1, snapshots)
        assertEquals(0L, initial.first().timestampMs)
    }

    @Test fun queuedAppendsKeepOrderAcrossTiesTrimmingAndSkippedPublications() {
        repeat(600) { append(message(it)) }
        val window = collector()
        val previous = window.render(null)
        val events = List(10) { append(ChatMessage(id = "tied$it", timestamp = 600L)) }
        consecutiveAppends = events.size
        val update = window.render(events.first())
        assertEquals(610, conversions)
        assertEquals(ChatTimelineDelta.Append(update.messages.takeLast(10), 10, 600), update.deltaFor(previous.messages))
        assertEquals(ChatTimelineDelta.Full, update.deltaFor(previous.messages.toList()))
        events.drop(1).forEach { assertNull(window.update(it, 1, revision)) }

        // A shorter limit may evict several rows in a single append.
        val next = append(message(611), limit = 50)
        append(message(612), limit = 50)
        assertEquals(ChatTimelineDelta.Append(history.takeLast(2).map(::convert), 552, 50), window.render(next).delta)
        assertEquals(612, conversions)
    }

    @Test fun queuedAppendsRequireAnUnbrokenRunAndTheSameCatalog() {
        repeat(600) { append(message(it)) }
        val window = collector()
        window.render(null)
        val pending = append(message(600))
        history[5].reward = ChannelPointReward(id = "changed")
        revision++ // Invalidation can be hidden behind queued appends.
        repeat(2) { append(message(601 + it)) }
        consecutiveAppends = 2
        assertEquals(ChatTimelineDelta.Full, window.render(pending).delta)
        val catalogChange = append(message(603))
        append(message(604))
        assertEquals(ChatTimelineDelta.Full, window.render(catalogChange, catalog = 2).delta)

        val overflow = append(message(605))
        repeat(128) { append(message(606 + it)) }
        consecutiveAppends = 128
        assertEquals(ChatTimelineDelta.Full, window.render(overflow, catalog = 2).delta)
        val missing = append(ChatMessage(timestamp = null))
        append(message(734))
        assertEquals(ChatTimelineDelta.Full, window.update(missing, 2, revision)?.delta)
    }

    @Test fun gapsQueuedEventsRestartsAndSeeksRecoverFromSnapshot() {
        val window = collector()
        window.render(null)
        val queued = append(message(1))
        val newest = append(message(2))
        assertEquals(ChatTimelineDelta.Full, window.render(queued).delta)
        assertNull(window.update(newest, 1, revision))
        append(message(3))
        assertEquals(ChatTimelineDelta.Full, window.render(append(message(4))).delta)
        val restarted = collector()
        assertEquals(ChatTimelineDelta.Full, restarted.render(newest).delta)
        history.clear()
        assertEquals(ChatTimelineDelta.Full, restarted.render(ChatMutation.Clear(++revision)).delta)
        restarted.render(append(message(6)))
        history.add(0, message(5))
        assertEquals(ChatTimelineDelta.Full, restarted.render(ChatMutation.Prepend(++revision, history.take(1))).delta)
        val event = append(message(7))
        assertEquals(ChatTimelineDelta.Full, restarted.render(event.copy(trimCount = 99)).delta)
        assertEquals(ChatTimelineDelta.Append(listOf(convert(message(8))), 2, 2),
            restarted.render(append(message(8), limit = 2)).delta)
    }

    @Test fun rewardBackfillAndCatalogChangesCannotReuseSameIdContent() {
        val window = collector()
        val event = append(message(1))
        window.render(event)
        history.first().reward = ChannelPointReward(id = "highlight")
        val invalidation = ChatMutation.Invalidate(++revision)
        val updated = window.render(invalidation)
        assertEquals(ChatTimelineDelta.Full, updated.delta)
        assertEquals("highlight", updated.messages.single().rewardId)
        assertEquals(ChatTimelineDelta.Full, window.render(invalidation, catalog = 2).delta)
        assertEquals(ChatTimelineDelta.Full, window.render(append(message(2)), catalog = 3).delta)
    }

    @Test fun clockDependentRowsRequireReconversionUntilEvicted() {
        val window = collector()
        window.render(null)
        for (id in listOf(null, "known")) {
            val event = append(ChatMessage(id = id, timestamp = null))
            window.update(event, 1, revision)
            val next = append(message(1))
            val before = conversions
            assertEquals(ChatTimelineDelta.Full, window.update(next, 1, revision)?.delta)
            assertEquals(history.size, conversions - before)
            assertEquals(ChatTimelineDelta.Full, window.render(append(message(2), limit = 1)).delta)
        }
    }
}
