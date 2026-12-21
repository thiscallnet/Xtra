package com.github.andreyasadchy.xtra.ui.chat.v2

import com.github.andreyasadchy.xtra.ui.chat.v2.ui.collapsedClipRange
import org.junit.Assert.assertEquals
import org.junit.Test

class CollapsedClipRangeTest {
    private fun render(message: String, link: String, slugs: Set<String> = setOf("One-2")): String {
        val start = message.indexOf(link)
        val range = collapsedClipRange(message, start, start + link.length, slugs)
        return range?.let(message::removeRange) ?: message
    }

    @Test
    fun stripsTrackingParametersAndKeepsOtherLinks() {
        val link = "https://www.twitch.tv/channel/clip/One-2?tt_content=chat_link&tt_medium=twitch_chat"
        assertEquals("https://example.org How to:", render("https://example.org How to: $link", link))
        assertEquals("watch this!", render("watch $link this!", link))
    }

    @Test
    fun onlyRemovesExactResolvedClipLinks() {
        val short = "clips.twitch.tv/One-2"
        assertEquals("", render(short, short))
        assertEquals(short, render(short, short, emptySet()))
        assertEquals(short, render(short, short, setOf("One")))
        val other = "https://example.org/?url=$short"
        assertEquals(other, render(other, other))
        assertEquals("wow!", render("wow https://twitch.tv/clip/One-2!", "https://twitch.tv/clip/One-2"))
    }
}
