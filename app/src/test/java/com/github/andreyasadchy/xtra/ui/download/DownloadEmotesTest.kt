package com.github.andreyasadchy.xtra.ui.download

import com.github.andreyasadchy.xtra.model.chat.CheerEmote
import com.github.andreyasadchy.xtra.model.chat.Emote
import org.junit.Assert.assertEquals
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

    @Test
    fun recordingKeepsExactWinnersInMessageOrderAndSkipsSavedWords() {
        val wave = Emote(name = "Wave", source = 1)
        val clap = Emote(name = "Clap", source = 2)
        val entries = listOf(
            Emote(name = "Wave", source = 3), wave, Emote(name = "Wave", source = 1),
            clap, Emote(name = "Saved"),
        )
        val saved = mutableSetOf("Saved")
        val emotes = mutableListOf<Emote>()

        collectRecordingEmotes(
            "Saved wave Clap Wave! Wave Clap", false, saved,
            emptyList(), indexDownloadEmotes(entries), mutableListOf(), emotes,
        )

        assertEquals(setOf("Saved", "Clap", "Wave"), saved)
        assertEquals(2, emotes.size)
        assertSame(clap, emotes[0])
        assertSame(wave, emotes[1])
    }

    @Test
    fun recordingPrefersEligibleCheerTierOnlyWithBitsAndFallsBackToExactName() {
        val tiers = listOf(1, 100, 500).map { CheerEmote(name = "Cheer", minBits = it) }
        val collision = Emote(name = "cHeEr100")
        val fallback = Emote(name = "Cheer0")
        val index = indexDownloadEmotes(listOf(collision, fallback))
        val saved = mutableSetOf<String>()
        val cheers = mutableListOf<CheerEmote>()
        val emotes = mutableListOf<Emote>()

        collectRecordingEmotes("cHeEr100 cHeEr100 Cheer0", true, saved, tiers, index, cheers, emotes)
        assertSame(tiers[1], cheers.single())
        assertSame(fallback, emotes.single())
        assertEquals(setOf("cHeEr100", "Cheer0"), saved)

        collectRecordingEmotes("cHeEr100", false, mutableSetOf(), tiers, index, cheers, emotes)
        assertSame(tiers[1], cheers.single())
        assertSame(collision, emotes[1])
    }
}
