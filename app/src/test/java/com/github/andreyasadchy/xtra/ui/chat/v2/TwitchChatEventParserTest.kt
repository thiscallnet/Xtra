package com.github.andreyasadchy.xtra.ui.chat.v2

import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogSnapshot
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatEvent
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessageKind
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatUserClearReason
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatReward
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.HIGHLIGHTED_MESSAGE_REWARD_TYPE
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatSegment
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.TwitchChatMessageType
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatEventKind
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatPiece
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatRowCompiler
import com.github.andreyasadchy.xtra.ui.chat.v2.transport.TwitchChatEventParser
import com.github.andreyasadchy.xtra.util.chat.ChatUtils
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TwitchChatEventParserTest {
    @Test
    fun ircClearchatDistinguishesTimeoutBanAndRoomClear() {
        val timeout = TwitchChatEventParser.fromIrc(
            ChatUtils.parseIRCMessage(
                "@target-user-id=42;ban-duration=600;tmi-sent-ts=1000 :mod!mod@mod.tmi.twitch.tv CLEARCHAT #channel :viewer",
            ),
            "channel-id",
        ) as ChatEvent.ClearUser
        assertEquals("42", timeout.userId)
        assertEquals("viewer", timeout.userLogin)
        assertEquals(ChatUserClearReason.TIMEOUT, timeout.reason)
        assertEquals(600, timeout.timeoutSeconds)

        val ban = TwitchChatEventParser.fromIrc(
            ChatUtils.parseIRCMessage(
                "@tmi-sent-ts=1001 :mod!mod@mod.tmi.twitch.tv CLEARCHAT #channel :viewer",
            ),
            "channel-id",
        ) as ChatEvent.ClearUser
        assertEquals(ChatUserClearReason.BAN, ban.reason)
        assertEquals("viewer", ban.userLogin)

        val roomClear = TwitchChatEventParser.fromIrc(
            ChatUtils.parseIRCMessage(
                "@tmi-sent-ts=1002 :tmi.twitch.tv CLEARCHAT #channel",
            ),
            "channel-id",
        )
        assertTrue(roomClear is ChatEvent.Clear)
    }

    @Test
    fun eventSubKeepsStructuredFragmentsAndCurrentMessageMetadata() {
        val gifUrl = "https://clips-media-assets2.twitch.tv/gif?token=keep-exactly"
        val event = JSONObject(
            """
            {
              "broadcaster_user_id":"broadcaster",
              "chatter_user_id":"chatter",
              "chatter_user_login":"viewer_login",
              "chatter_user_name":"Viewer",
              "color":"#123456",
              "message_id":"message-1",
              "message_type":"power_ups_gigantified_emote",
              "badges":[{"set_id":"subscriber","id":"12","info":"Tier 1"}],
              "reply":{
                "parent_message_id":"parent",
                "parent_message_body":"parent body",
                "parent_user_id":"parent-user",
                "parent_user_name":"Parent",
                "parent_user_login":"parent_login",
                "thread_message_id":"thread",
                "thread_user_id":"thread-user",
                "thread_user_name":"Thread",
                "thread_user_login":"thread_login"
              },
              "source_broadcaster_user_id":"source",
              "source_broadcaster_user_login":"source_login",
              "source_broadcaster_user_name":"Source",
              "source_message_id":"source-message",
              "source_badges":[{"set_id":"moderator","id":"1","info":"Mod"}],
              "is_source_only":true,
              "message":{
                "text":"Kappa @friend Cheer100 party",
                "fragments":[
                  {"type":"emote","text":"Kappa","emote":{"id":"25","emote_set_id":"set","owner_id":"owner","format":["static","animated"]}},
                  {"type":"text","text":" "},
                  {"type":"mention","text":"@friend","mention":{"user_id":"mentioned","user_login":"friend","user_name":"Friend"}},
                  {"type":"text","text":" "},
                  {"type":"cheermote","text":"Cheer100","cheermote":{"prefix":"Cheer","bits":100,"tier":1}},
                  {"type":"text","text":" party"},
                  {"type":"gif","text":"party","gif":{"gif_id":"gif-1","url":"%s"}}
                ]
              }
            }
            """.trimIndent().format(gifUrl),
        )

        val message = (TwitchChatEventParser.fromEventSub(event, "2026-09-01T12:00:00Z") as ChatEvent.Message).message
        assertEquals("message-1", message.id.value)
        assertEquals(TwitchChatMessageType.GigantifiedEmote, message.twitchType)
        assertEquals("#123456", "#%06X".format(message.user!!.color!! and 0xFFFFFF))
        assertEquals("subscriber", message.badges.single().setId)
        assertEquals("12", message.badges.single().versionId)
        assertEquals("parent", message.reply!!.parentMessageId.value)
        assertEquals("parent body", message.reply.parentMessageBody)
        assertEquals("thread_login", message.reply.threadUserLogin)
        assertEquals("source-message", message.source!!.messageId!!.value)
        assertTrue(message.source.sourceOnly)

        assertTrue(message.segments[0] is ChatSegment.Emote)
        assertEquals("25", (message.segments[0] as ChatSegment.Emote).interaction?.id)
        assertEquals("TWITCH", (message.segments[0] as ChatSegment.Emote).interaction?.provider?.name)
        assertEquals("mentioned", (message.segments[2] as ChatSegment.Mention).userId)
        assertEquals(100, (message.segments[4] as ChatSegment.Cheermote).bits)
        val gif = message.segments.last() as ChatSegment.Gif
        assertEquals("gif-1", gif.gifId)
        assertEquals(gifUrl, gif.url)
    }

    @Test
    fun unknownMessageTypeAndUnknownFragmentAreNonFatal() {
        val event = JSONObject(
            """
            {
              "broadcaster_user_id":"broadcaster",
              "message_id":"message-2",
              "message_type":"future_type",
              "message":{"fragments":[{"type":"future_fragment","text":"future text"}]}
            }
            """.trimIndent(),
        )

        val message = (TwitchChatEventParser.fromEventSub(event, null) as ChatEvent.Message).message
        assertEquals(TwitchChatMessageType.Unknown("future_type"), message.twitchType)
        assertEquals(ChatSegment.Text("future text"), message.segments.single())
    }

    @Test
    fun ircSendFailureNoticeKeepsTheUserFacingText() {
        val event = TwitchChatEventParser.fromIrc(
            ChatUtils.parseIRCMessage(
                "@id=notice-1;msg-id=msg_emoteonly;tmi-sent-ts=1700000000000 :tmi.twitch.tv NOTICE #channel :This channel is in emote-only mode.",
            ),
            "channel-id",
        ) as ChatEvent.Notice

        assertEquals(ChatMessageKind.NOTICE, event.message.kind)
        assertEquals("msg_emoteonly", event.message.noticeType)
        assertEquals("This channel is in emote-only mode.", event.message.systemText)
        assertEquals("notice-1", event.eventId)
    }

    @Test
    fun highlightedWireFormatsRenderConfiguredAutomaticReward() {
        val irc = (TwitchChatEventParser.fromIrc(
            ChatUtils.IRCMessage(
                tags = mapOf(
                    "msg-id" to "highlighted-message",
                    "display-name" to "Viewer",
                ),
                prefix = "viewer!viewer@viewer.tmi.twitch.tv",
                command = "PRIVMSG",
                params = listOf("#channel", "Lock them up!"),
                fullMessage = "PRIVMSG #channel :Lock them up!",
            ),
            "channel-id",
        ) as ChatEvent.Message).message
        val eventSub = (TwitchChatEventParser.fromEventSub(
            JSONObject(
                """
                {
                  "broadcaster_user_id":"broadcaster",
                  "chatter_user_id":"chatter",
                  "chatter_user_login":"viewer",
                  "chatter_user_name":"Viewer",
                  "message_id":"highlight-1",
                  "message_type":"channel_points_highlighted",
                  "message":{"text":"Lock them up!","fragments":[{"type":"text","text":"Lock them up!"}]}
                }
                """.trimIndent(),
            ),
            "2026-09-01T12:00:00Z",
        ) as ChatEvent.Message).message
        val catalog = ChatCatalogSnapshot(
            0,
            automaticChannelPointRewards = mapOf(
                HIGHLIGHTED_MESSAGE_REWARD_TYPE to ChatReward("Highlight My Message", 2_000, null),
            ),
        )
        listOf(irc, eventSub).forEach { message ->
            val row = ChatRowCompiler().compile(message, catalog)
            val text = row.pieces.filterIsInstance<ChatPiece.Text>().joinToString("") { it.value }
            assertTrue(row.pieces.any { it is ChatPiece.Text && it.value.contains("Highlight My Message") && it.bold })
            assertTrue(row.pieces.any { it is ChatPiece.Icon && it.drawableRes == R.drawable.ic_chat_channel_points })
            assertTrue(text.filter(Char::isDigit).contains("2000"))
            assertTrue(text.contains("Lock them up!"))
            assertEquals(ChatEventKind.HIGHLIGHT, row.eventPresentation?.kind)
        }
    }

    @Test
    fun ircGifsAndNativeEmotesAreMergedInTextOrder() {
        val event = TwitchChatEventParser.fromIrc(
            ircMessage(
                "GIF LUL",
                mapOf(
                    "gifs" to "0-2|gif-1|https://example.test/one.gif",
                    "emotes" to "425618:4-6",
                ),
            ),
            "channel-id",
        ) as ChatEvent.Message

        assertTrue(event.message.segments[0] is ChatSegment.Gif)
        assertEquals(ChatSegment.Text(" "), event.message.segments[1])
        assertTrue(event.message.segments[2] is ChatSegment.Emote)
        assertEquals("425618", (event.message.segments[2] as ChatSegment.Emote).interaction?.id)
    }

    @Test
    fun malformedOrOutOfRangeIrcGifRemainsPlainText() {
        val malformedText = "[broken gif]"
        val malformed = TwitchChatEventParser.fromIrc(
            ircMessage(malformedText, mapOf("gifs" to "not-a-gif")),
            "channel-id",
        ) as ChatEvent.Message
        assertEquals(listOf(ChatSegment.Text(malformedText)), malformed.message.segments)

        val outOfRangeText = "GIF"
        val outOfRange = TwitchChatEventParser.fromIrc(
            ircMessage(outOfRangeText, mapOf("gifs" to "0-99|gif-1|https://example.test/one.gif")),
            "channel-id",
        ) as ChatEvent.Message
        assertEquals(listOf(ChatSegment.Text(outOfRangeText)), outOfRange.message.segments)
    }

    private fun ircMessage(text: String, extraTags: Map<String, String> = emptyMap()): ChatUtils.IRCMessage =
        ChatUtils.IRCMessage(
            tags = mapOf(
                "id" to "message-1",
                "display-name" to "Viewer",
                "login" to "viewer",
            ) + extraTags,
            prefix = "viewer!viewer@viewer.tmi.twitch.tv",
            command = "PRIVMSG",
            params = listOf("#channel", text),
            fullMessage = text,
        )
}
