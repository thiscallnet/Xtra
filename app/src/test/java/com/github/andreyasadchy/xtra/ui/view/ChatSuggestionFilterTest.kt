package com.github.andreyasadchy.xtra.ui.view

import com.github.andreyasadchy.xtra.model.chat.Chatter
import com.github.andreyasadchy.xtra.model.chat.Emote
import com.github.andreyasadchy.xtra.ui.chat.EmojiPickerItem
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatSuggestionFilterTest {
    private val face = EmojiPickerItem("happy", "x", aliases = listOf("happy", "smile", "smiley"))
    private val items = listOf(null, Chatter("Sam"), Emote("Smile"), face, Chatter("Simon"), Emote("Some"))

    @Test
    fun snapshotsOnlyInvalidateTheChangedSource() {
        val catalog = ChatSuggestions()
        catalog.updateCatalog { addAll(listOf(null, face, Emote("Smile"), Emote("Smile"))) }
        catalog.add(Chatter("Sam"))
        val emotes = catalog.candidates(":")
        val mentions = catalog.candidates("@")
        catalog.add(Chatter("Simon"))
        assertEquals(listOf(Chatter("Sam")), mentions)
        val both = catalog.candidates("@sm")
        assertEquals(listOf(Chatter("Sam"), Chatter("Simon")), both)
        org.junit.Assert.assertSame(emotes, catalog.candidates(":sm"))
        catalog.updateCatalog { removeAll { it is EmojiPickerItem } }
        org.junit.Assert.assertSame(both, catalog.candidates("@"))
        assertEquals(listOf(face.copy(matchedAlias = "smile"), Emote("Smile"), Emote("Smile")),
            filterChatSuggestions(emotes, ":sm"))
        assertEquals(listOf(Emote("Smile"), Emote("Smile")), catalog.candidates(":"))
    }

    @Test
    fun prefixKeepsOriginalOrderAndFirstMatchingAlias() {
        val expected = listOf(Emote("Smile"), face.copy(matchedAlias = "smile"))
        assertEquals(expected, filterChatSuggestions(items, ":sm"))
        assertEquals(expected, filterChatSuggestions(items, ":SM:"))
        assertEquals(listOf(Emote("Smile"), face.copy(matchedAlias = "happy"), Emote("Some")),
            filterChatSuggestions(items, ":"))
        assertEquals(listOf(face.copy(matchedAlias = "happy")), filterChatSuggestions(items, "::"))
    }

    @Test
    fun mentionsMatchOrderedLettersLiterallyWithoutCrossingSpaces() {
        val names = items + listOf(Chatter("s m"), Chatter("S.M"), Chatter("SøM"))
        assertEquals(listOf(Chatter("Sam"), Chatter("Simon"), Chatter("S.M"), Chatter("SøM")),
            filterChatSuggestions(names, "@Sm"))
        assertEquals(listOf(Chatter("S.M")), filterChatSuggestions(names, "@."))
        assertEquals(listOf(Chatter("SøM")), filterChatSuggestions(names, "@Ø"))
        assertEquals(emptyList<Any>(), filterChatSuggestions(names, "@ms"))
        assertEquals(emptyList<Any>(), filterChatSuggestions(names, "sm"))
    }
}
