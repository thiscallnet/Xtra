package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessage
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessageId
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessageKind
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatTranslationRequestsTest {
    private val requests = ChatTranslationRequests("en")
    private val started = mutableListOf<(ChatTranslationResult?) -> Unit>()
    private val results = mutableMapOf<String, ChatTranslationResult>()
    private val success = ChatTranslationResult("fr", "hello")

    private fun submit(
        id: String,
        text: String = "salut",
        source: String? = null,
        automatic: Boolean = true,
        session: ChatTranslationRequests = requests,
    ) {
        session.request(id, text, source, automatic, { results[id] = it }) { started.add(it) }
    }

    @Test
    fun systemTextSurvivesMissingModelAndManualRetryButNotSessionClose() {
        val message = ChatMessage(
            id = ChatMessageId("notice"),
            channelId = "room",
            timestampMs = 1L,
            user = null,
            badges = emptyList(),
            segments = listOf(ChatSegment.Text("body")),
            rawText = "",
            systemText = "salut",
            kind = ChatMessageKind.CHAT,
        )
        assertEquals("body", message.copy(rawText = null).translationText())
        assertEquals(null, message.copy(systemText = null).translationText())
        val text = requireNotNull(message.translationText())
        assertEquals("salut", text)
        val id = message.id.value
        submit(id, text)
        val missingModel = ChatTranslationResult("fr", null)
        started.single()(missingModel)
        assertEquals(missingModel, results[id])

        submit(id, text, source = missingModel.source, automatic = false)
        started[1](success)
        assertEquals(success, results[id])

        submit(id, text, source = "fr", automatic = false)
        requests.close()
        started[2](missingModel)
        assertEquals(success, results[id])
    }

    @Test
    fun repeatedPhrasesShareWorkAndFanOutToEveryRow() {
        repeat(600) { submit(it.toString(), "phrase ${it % 30}") }
        assertEquals(30, started.size)
        started.forEachIndexed { index, finish -> finish(ChatTranslationResult("fr", "result $index")) }
        repeat(600) { assertEquals("result ${it % 30}", results[it.toString()]?.text) }
        submit("later", "phrase 0")
        assertEquals("result 0", results["later"]?.text)
        assertEquals(30, started.size)
    }

    @Test
    fun exactTextAndExplicitSourceRemainDistinct() {
        submit("a")
        submit("b", "Salut")
        submit("c", "salut ")
        submit("d", source = "fr")
        submit("e", source = "it")
        submit("f", source = "fr")
        assertEquals(5, started.size)
    }

    @Test
    fun failuresAndUnsupportedLanguagesAreNeverCached() {
        submit("a")
        submit("b")
        started.single()(ChatTranslationResult("fr", null))
        assertEquals(ChatTranslationResult("fr", null), results["b"])
        submit("c")
        started[1](ChatTranslationResult(null, null))
        submit("d")
        started[2](null)
        submit("e")
        assertEquals(4, started.size)
        assertTrue("d" !in results)
    }

    @Test
    fun manualRetryBypassesSharedWorkAndCacheAndWinsForItsRow() {
        submit("a")
        submit("b")
        submit("a", automatic = false)
        val retry = ChatTranslationResult("fr", "hi")
        started[1](retry)
        started[0](success)
        assertEquals(retry, results["a"])
        assertEquals(success, results["b"])
        submit("b", automatic = false)
        assertEquals(3, started.size)
    }

    @Test
    fun sameTargetNewSessionMayReuseAnIdWithoutAnOldResultWinning() {
        submit("same")
        requests.close()
        val next = ChatTranslationRequests("en")
        submit("same", "other", session = next)
        val fresh = ChatTranslationResult("fr", "different")
        started[1](fresh)
        started[0](success)
        assertEquals(fresh, results["same"])
    }

    @Test
    fun targetSwitchDiscardsCachedAndLateResultsEvenAfterSwitchingBack() {
        submit("a")
        started.single()(success)
        submit("b", "bonjour")
        requests.close()
        val german = ChatTranslationRequests("de")
        submit("a", session = german)
        submit("b", "bonjour", session = german)
        val translated = ChatTranslationResult("fr", "hallo")
        started[3](translated)
        started[1](success)
        assertEquals(translated, results["b"])
        german.close()
        submit("a", session = ChatTranslationRequests("en"))
        assertEquals(5, started.size)
    }

    @Test
    fun successCacheEvictsLeastRecentlyUsedPhrase() {
        val small = ChatTranslationRequests("en", capacity = 2)
        for (text in listOf("a", "b", "a", "c", "a", "b")) {
            val count = started.size
            submit(text, text, session = small)
            if (started.size > count) started.last()(success)
        }
        assertEquals(4, started.size)
    }

    @Test
    fun evictionAndSessionCloseWaitForLastUserOfEachClient() {
        val closed = mutableListOf<String>()
        val clients = TranslationClients<String>(1) { closed.add(it) }
        val releases = mutableListOf<() -> Unit>()
        fun acquire(source: String, name: String) {
            clients.acquire(source, { name }) { _, release -> releases.add(release) }
        }
        acquire("fr", "first")
        acquire("fr", "shared")
        acquire("es", "second")
        releases[0]()
        assertTrue(closed.isEmpty())
        releases[2]()
        acquire("fr", "third")
        assertEquals(listOf("second"), closed)
        clients.clear()
        releases[1]()
        releases[3]()
        assertEquals(listOf("second", "first", "third"), closed)
    }
}
