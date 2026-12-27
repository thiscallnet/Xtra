package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ChatLogFileParserTest {
    @Test
    fun deletionTargetsMatchFirstPriorRowBeforeAndAfterIndexing() {
        val rows = MutableList(512) { ChatMessage(id = "id-$it") }
        val targets = ChatLogDeletionTargets(rows)
        fun checkTarget(id: String?) {
            assertSame(id?.let { key -> rows.find { it.id == key } }, targets.find(id))
        }

        rows += ChatMessage(type = ChatMessage.REPLY_MESSAGE, replyParent = rows.first())
        rows += ChatMessage(id = "id-0")
        rows += ChatMessage(id = "")
        repeat(2) { round ->
            val future = "future-$round"
            checkTarget(null)
            checkTarget("")
            checkTarget("id-0")
            checkTarget("ID-0")
            checkTarget(future)
            rows += ChatMessage(id = future)
            checkTarget(future)
            rows += ChatMessage(id = future)
            checkTarget(future)
            repeat(32) {
                checkTarget("id-511")
                rows += ChatMessage(targetMsgId = "id-511")
            }
        }
    }

    @Test
    fun sparseClearsScanAndDenseClearsReusePriorRows() {
        val messages = List(1024) { ChatMessage(id = it.toString()) }
        var reads = 0
        val rows = object : AbstractList<ChatMessage>() {
            override val size get() = messages.size
            override fun get(index: Int): ChatMessage {
                reads++
                return messages[index]
            }
        }
        val targets = ChatLogDeletionTargets(rows)
        assertSame(messages.first(), targets.find("0"))
        assertEquals(true, reads < messages.size)
        repeat(32) { assertSame(messages.last(), targets.find("1023")) }
        reads = 0
        assertSame(messages[512], targets.find("512"))
        assertEquals(0, reads)
    }
}
