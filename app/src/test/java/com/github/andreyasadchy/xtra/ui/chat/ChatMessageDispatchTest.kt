package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatMessageDispatchTest {
    @Test
    fun replayAppendsAndTrimsWithoutRecordingAuthorsAcrossLiveTransitions() {
        val history = mutableListOf<ChatMessage>()
        val trims = mutableListOf<Int>()
        val recorded = mutableListOf<String?>()

        fun receive(login: String, fromReplay: Boolean) {
            val message = ChatMessage(type = ChatMessage.USER_MESSAGE, userLogin = login, message = "hello")
            dispatchAcceptedChatMessage(message, fromReplay, append = { messages ->
                trims += appendChatMessageToHistory(history, messages.single(), messageLimit = 3)
            }, recordUsers = { messages ->
                recorded += messages.single().userLogin
            })
        }

        receive("live", fromReplay = false)
        receive("rewind", fromReplay = true)
        receive("backLive", fromReplay = false)
        receive("lateReplay", fromReplay = true)

        assertEquals(listOf("live", "backLive"), recorded)
        assertEquals(listOf("rewind", "backLive", "lateReplay"), history.map { it.userLogin })
        assertEquals(listOf(0, 0, 0, 1), trims)
    }
}
