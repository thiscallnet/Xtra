package com.github.andreyasadchy.xtra.ui.saved.bookmarks

import com.github.andreyasadchy.xtra.model.ui.Bookmark
import com.github.andreyasadchy.xtra.model.ui.BookmarkIgnoredUser
import com.github.andreyasadchy.xtra.model.ui.User
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class BookmarkRefreshTest {
    @Test
    fun partialRoleResponsesPreserveRequestBatchesAndOrderedWrites() = runBlocking {
        fun rows() = List(270) { index ->
            Bookmark(userId = when (index % 12) {
                0 -> null
                1 -> "ignored"
                2 -> ""
                else -> (index % 7).toString()
            }).apply { id = index }
        }
        val ignored = listOf(BookmarkIgnoredUser("ignored"))
        val staff = User("3", type = "staff")
        val responses = listOf(
            listOf(staff, User(null, type = "staff"), staff, User("", broadcasterType = "partner")),
            null,
            listOf(User("ignored", type = "staff"), User("3"), User("missing")),
        )
        val reference = rows()
        val requests = reference.mapNotNull { row ->
            row.userId?.takeIf { ignored.none { it.userId == row.userId } }
        }.chunked(100)
        val expected = mutableListOf<Triple<Int, String?, String?>>()
        responses.forEach { response ->
            response?.forEach { user ->
                user.id?.let { id -> reference.filter { it.userId == id } }?.forEach { row ->
                    if (row.userType != user.type || row.userBroadcasterType != user.broadcasterType) {
                        row.userType = user.type
                        row.userBroadcasterType = user.broadcasterType
                        expected.add(Triple(row.id, row.userType, row.userBroadcasterType))
                    }
                }
            }
        }
        val actual = mutableListOf<Triple<Int, String?, String?>>()
        val batches = mutableListOf<List<String>>()
        refreshBookmarkUsers(rows(), ignored, update = {
            actual.add(Triple(it.id, it.userType, it.userBroadcasterType))
        }) { ids ->
            batches.add(ids)
            responses[batches.lastIndex]
        }
        assertEquals(requests, batches)
        assertEquals(expected, actual)
    }

    @Test
    fun repeatedVideosAlwaysResolveToOriginalFirstBookmark() {
        val bookmarks = List(1000) { Bookmark(videoId = if (it % 9 == 0) null else (it % 103).toString()) }
        val first = bookmarks.firstByVideoId()
        for (id in listOf("1", "99", "1", "missing", "0")) {
            assertSame(bookmarks.find { it.videoId == id }, first[id])
        }
    }
}
