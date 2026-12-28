package com.github.andreyasadchy.xtra.ui.chat

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RecordedChatLogTest {
    @Test
    fun lateDeletesResolveTheOriginalRowThroughTheFileParser() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("recorded-chat", ".json", context.cacheDir)
        try {
            file.bufferedWriter().use { writer ->
                writer.write("""{"liveComments":[""")
                repeat(1000) { i ->
                    writer.write(""""@id=m$i;user-id=$i :user!user@host PRIVMSG #room :body $i",""")
                }
                repeat(40) { i ->
                    if (i > 0) writer.write(",")
                    writer.write(""""@target-msg-id=m999;login=user :host CLEARMSG #room :fallback"""")
                }
                writer.write("]}")
            }
            val rows = ChatLogFileParser(context).parse(file.path).liveMessages
            assertEquals(1040, rows.size)
            rows.takeLast(40).forEach {
                assertEquals("999", it.userId)
                assertTrue(it.systemMsg.orEmpty().contains("body 999"))
            }
        } finally {
            file.delete()
        }
    }
}
