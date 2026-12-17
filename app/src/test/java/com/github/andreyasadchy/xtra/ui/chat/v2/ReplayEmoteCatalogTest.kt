package com.github.andreyasadchy.xtra.ui.chat.v2

import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import com.github.andreyasadchy.xtra.model.chat.Emote
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatEmoteScope
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.replayCatalog
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatPiece
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatRowCompiler
import com.github.andreyasadchy.xtra.ui.chat.v2.transport.TwitchChatEventParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReplayEmoteCatalogTest {
    private fun emote(name: String, source: Int) =
        Emote(name, source = source, id = "$source", url4x = "https://example.org/$name.webp")

    @Test fun lateCatalogResolvesExistingReplayText() {
        val message = TwitchChatEventParser.fromLegacyMessage(
            ChatMessage(type = ChatMessage.USER_MESSAGE, id = "1", userLogin = "viewer", message = "FASTER o7 O7 SWARM FASTER"),
            "channel",
        )
        val compiler = ChatRowCompiler()
        val catalog = replayCatalog(1, emptyMap(), listOf(
            emote("FASTER", Emote.CHANNEL_STV),
            emote("o7", Emote.CHANNEL_STV),
        ))
        assertEquals(0, compiler.compile(message).pieces.filterIsInstance<ChatPiece.Emote>().size)
        val rendered = compiler.compile(message, catalog).pieces.filterIsInstance<ChatPiece.Emote>()
        assertEquals(listOf("FASTER", "o7", "FASTER"), rendered.map { it.fallback })
    }

    @Test fun preservesProviderAndScope() {
        val catalog = replayCatalog(1, emptyMap(), listOf(
            emote("alias", Emote.GLOBAL_STV),
            emote("alias", Emote.CHANNEL_STV),
            emote("wave", Emote.GLOBAL_FFZ),
            emote("smile", Emote.CHANNEL_BTTV),
            emote("private", Emote.PERSONAL_STV),
        ))
        assertEquals(ChatEmoteScope.CHANNEL, catalog.sevenTv["alias"]?.scope)
        assertEquals(ChatEmoteScope.GLOBAL, catalog.ffz["wave"]?.scope)
        assertEquals(ChatEmoteScope.CHANNEL, catalog.bttv["smile"]?.scope)
        assertNull(catalog.sevenTv["private"])
    }
}
