package com.github.andreyasadchy.xtra.ui.download

import com.github.andreyasadchy.xtra.model.chat.Emote
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class DownloadEmotesTest {
    @Test
    fun lookupMatchesStableSourceOrderAndKeepsFirstOnTies() {
        val entries = listOf(
            Emote(name = "Wave", source = 3),
            Emote(name = "wave", source = 1),
            Emote(name = "Wave", source = 1),
            Emote(name = "Wave", source = 1),
            Emote(name = "Clap", source = 2),
            Emote(name = "Clap", source = null),
            Emote(name = null, source = 1),
        )
        val index = indexDownloadEmotes(entries)
        val sorted = entries.sortedBy { it.source }
        for (word in listOf("Wave", "wave", "Clap", "hello")) {
            assertSame(sorted.firstOrNull { it.name == word }, index[word])
        }
        assertNull(index["WAVE"])
    }
}
