package com.github.andreyasadchy.xtra.ui.download

import com.github.andreyasadchy.xtra.model.gql.PageInfo
import com.github.andreyasadchy.xtra.model.gql.video.VideoMessagesResponse as Response
import org.junit.Assert.*
import org.junit.Test

class ChatDownloadResumeTest {
    private fun page(cursor: String?, vararg rows: Pair<String, Int>) = Response.Comments(
        rows.map { (id, offset) -> Response.Item(Response.Comment(id, offset), cursor) },
        PageInfo(hasNextPage = true),
    )

    @Test fun resumeSecondCanSpanSeveralPages() {
        val resume = ChatDownloadResume(30, true)
        resume.remember("one", 30)
        resume.remember("two", 30)
        resume.remember("legacy", null)
        assertTrue(resume.readPage(page("a", "earlier" to 29, "one" to 30)).isEmpty())
        val next = resume.readPage(page("b", "two" to 30, "legacy" to 30, "new" to 30, "later" to 31))
        assertEquals(listOf("new", "later"), next.map { it.id })
        assertEquals("b", resume.cursor)
        assertTrue(resume.readPage(Response.Comments(emptyList(), PageInfo(false))).isEmpty())
        assertNull(resume.cursor)
    }

    @Test fun brokenPaginationFailsBeforeDuplicatingThePage() {
        val resume = ChatDownloadResume(0, false)
        val first = page("a", "1" to 1)
        assertEquals(1, resume.readPage(first).size)
        assertThrows(IllegalStateException::class.java) { resume.readPage(first) }
        assertThrows(IllegalStateException::class.java) { resume.readPage(page(null, "2" to 2)) }
        assertEquals("a", resume.cursor)
    }
}
