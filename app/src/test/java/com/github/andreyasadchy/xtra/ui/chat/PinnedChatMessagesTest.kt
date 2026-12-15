package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.model.chat.PinnedChatMessage
import com.github.andreyasadchy.xtra.model.gql.chat.PinnedChatMessageResponse
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PinnedChatMessagesTest {
    private fun parse(edges: String, cached: List<PinnedChatMessage> = emptyList()) = Json.decodeFromString<PinnedChatMessageResponse>(
        """{"data":{"channel":{"pinnedChatMessages":{"edges":[$edges]}}}}""",
    ).pinsOrNull(cached)

    @Test fun incompleteAndExpiredEntriesCannotHideAnIndefinitePin() {
        val pins = requireNotNull(parse("""
            {"node":{"id":"missing"}},
            {"node":{"id":"old","endsAt":"1970-01-01T00:00:01Z","pinnedBy":{"login":"mod"},
             "pinnedMessage":{"content":{"text":"old"}}}},
            {"node":{"id":"valid","startsAt":"1970-01-01T00:00:01Z","endsAt":null,"pinnedBy":{"login":"mod"},
             "pinnedMessage":{"sender":{"displayName":"Author"},"content":{"text":" hello "}}}}
        """))
        assertEquals("old", pins.activePin(999)?.id)
        val active = requireNotNull(pins.activePin(1000))
        assertEquals("valid", active.id)
        assertEquals("hello", active.text)
        assertEquals("Author", active.sender)
        assertEquals("mod", active.pinnedBy)
        assertNull(parse("""{"node":{"id":"incomplete"}}"""))
        assertTrue(requireNotNull(parse("")).isEmpty())
    }

    @Test fun incompleteActivePinSurvivesAlongsideExpiredPinUntilConfirmedRemoval() {
        val active = PinnedChatMessage("live", "mod", text = "hello", endsAt = 9000)
        val old = """{"node":{"id":"old","endsAt":"1970-01-01T00:00:01Z","pinnedBy":{"login":"mod"},
            "pinnedMessage":{"content":{"text":"old"}}}}"""
        val mixed = requireNotNull(parse("""{"node":{"id":"live","pinnedMessage":null}},$old""", listOf(active)))
        assertEquals(active, mixed.activePin(2000))
        assertNull(mixed.activePin(9000))
        assertNull(requireNotNull(parse(old, mixed)).activePin(2000))
        assertTrue(requireNotNull(parse("", mixed)).isEmpty())
    }

    @Test fun scheduleAndExpiryAdvanceEvenWhileTheNextRequestIsBlocked() = runTest {
        val state = MutableStateFlow<PinnedChatMessage?>(null)
        val older = PinnedChatMessage("first", "mod", text = "one", endsAt = 25_000)
        val newer = older.copy(id = "new", startsAt = 1000, endsAt = 20_000)
        var calls = 0
        backgroundScope.launch {
            observePinnedChat(state, {
                if (++calls > 1) kotlinx.coroutines.awaitCancellation()
                listOf(older, newer)
            }, { testScheduler.currentTime })
        }
        runCurrent()
        assertEquals(0, calls)
        backgroundScope.launch { state.collect {} }
        runCurrent()
        assertEquals(older, state.value)
        advanceTimeBy(1001)
        assertEquals(newer, state.value)
        advanceTimeBy(19_000)
        assertEquals(older, state.value)
        advanceTimeBy(5000)
        assertNull(state.value)
    }

    @Test fun failedRefreshKeepsPinAndReturnRefreshesImmediately() = runTest {
        val state = MutableStateFlow<PinnedChatMessage?>(null)
        val pin = PinnedChatMessage("1", "mod", text = "one")
        var calls = 0
        backgroundScope.launch {
            observePinnedChat(state, {
                when (++calls) {
                    1 -> listOf(pin)
                    2 -> error("offline")
                    else -> emptyList()
                }
            })
        }
        val viewer = backgroundScope.launch { state.collect {} }
        advanceTimeBy(15_001)
        assertEquals(pin, state.value)
        viewer.cancel()
        advanceTimeBy(60_000)
        assertEquals(2, calls)
        backgroundScope.launch { state.collect {} }
        runCurrent()
        assertEquals(3, calls)
        assertNull(state.value)
    }
}
