package com.github.andreyasadchy.xtra.util.chat

import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessageId
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatReply
import org.junit.Assert.assertEquals
import org.junit.Test

class SpecialChatMessageParsingTest {

    @Test
    fun nestedRepliesUseTheRootThreadId() {
        val nested = ChatReply(
            parentMessageId = ChatMessageId("direct-parent"),
            parentMessageBody = "parent",
            parentUserId = null,
            parentUserName = null,
            parentUserLogin = null,
            threadMessageId = ChatMessageId("thread-root"),
            threadUserId = null,
            threadUserName = null,
            threadUserLogin = null,
        )

        assertEquals("thread-root", nested.legacyThreadParentId())
        assertEquals("direct-parent", nested.copy(threadMessageId = null).legacyThreadParentId())
    }
}
