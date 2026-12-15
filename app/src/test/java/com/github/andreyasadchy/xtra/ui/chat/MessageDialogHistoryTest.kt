package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatEvent
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessageId
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatUser
import com.github.andreyasadchy.xtra.ui.chat.v2.transport.TwitchChatEventParser
import com.github.andreyasadchy.xtra.util.chat.ChatUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MessageDialogHistoryTest {
    private val notice = (TwitchChatEventParser.fromIrc(
        ChatUtils.parseIRCMessage(
            "@msg-id=msg_requires_verified_phone_number :tmi.twitch.tv NOTICE #test :Verify your phone number to chat.",
        ),
        "test",
    ) as ChatEvent.Notice).message
    private val chatter = notice.copy(id = ChatMessageId("user"), user = ChatUser("1", "alex", "Alex", null))

    @Test
    fun phoneNoticeOpensWithOtherAuthorlessRowsOnly() {
        val system = notice.copy(id = ChatMessageId("system"), user = null)
        val blank = notice.copy(id = ChatMessageId("blank"), user = ChatUser(" ", "", "System", null))
        assertNull(notice.profileAuthor)
        assertNull(blank.profileAuthor)
        assertEquals(
            listOf(system, notice, blank),
            messageDialogHistory(listOf(system, chatter, notice, blank), notice),
        )
    }

    @Test
    fun identifiedNoticesUseProfileHistory() {
        val renamed = chatter.copy(id = ChatMessageId("renamed"), user = chatter.user?.copy(login = "new"))
        val other = chatter.copy(id = ChatMessageId("other"), user = chatter.user?.copy(id = "2"))
        val messages = listOf(chatter, notice, renamed, other)
        assertEquals(listOf(chatter, renamed), messageDialogHistory(messages, chatter))
        val loginOnly = chatter.copy(user = ChatUser(null, "ALEX", null, null))
        assertEquals(listOf(chatter), messageDialogHistory(listOf(chatter, notice), loginOnly))
    }

    @Test
    fun evictedSelectionStillHasARowToRender() {
        assertEquals(listOf(notice), messageDialogHistory(listOf(chatter), notice))
        assertEquals(listOf(chatter), messageDialogHistory(emptyList(), chatter))
    }
}
