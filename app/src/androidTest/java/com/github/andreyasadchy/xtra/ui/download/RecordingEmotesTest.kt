package com.github.andreyasadchy.xtra.ui.download

import com.github.andreyasadchy.xtra.model.chat.Emote
import com.github.andreyasadchy.xtra.util.chat.ChatUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class RecordingEmotesTest {
    @Test
    fun resumedChatMatchesStableScanAcrossParsedMessages() {
        val catalog = List(1_000) { Emote(name = "wave" + it % 600, source = it % 7) }
        val sorted = catalog.sortedBy { it.source }
        val indexed = indexDownloadEmotes(catalog)
        val saved = mutableSetOf("wave8")
        val expectedSaved = saved.toMutableSet()

        repeat(100) { i ->
            val irc = ChatUtils.parseIRCMessage(
                "@id=$i :viewer!viewer@viewer.tmi.twitch.tv PRIVMSG #channel :wave8 hello wave$i wave${i + 1} wave$i Wave$i",
            )
            val message = ChatUtils.parseChatMessage(irc)
            val expected = requireNotNull(message.message).split(" ").mapNotNull { word ->
                sorted.firstOrNull { it.name == word }?.takeIf { expectedSaved.add(word) }
            }
            val actual = mutableListOf<Emote>()
            collectRecordingEmotes(message.message, message.bits != null, saved, emptyList(), indexed, mutableListOf(), actual)
            assertEquals(expected.size, actual.size)
            expected.forEachIndexed { index, emote -> assertSame(emote, actual[index]) }
        }
        assertEquals(101, saved.size)
        assertEquals(expectedSaved, saved)
    }
}
