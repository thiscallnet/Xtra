package com.github.andreyasadchy.xtra.ui.download

import com.github.andreyasadchy.xtra.model.gql.video.VideoMessagesResponse
import com.github.andreyasadchy.xtra.model.gql.video.nextCursor

internal class ChatDownloadResume(private val offset: Int, private val resumed: Boolean) {
    private val savedIds = hashSetOf<String>()
    var cursor: String? = null
        private set

    // Only the second at the resume boundary can overlap. Older files may lack offsets.
    fun remember(id: String?, seconds: Int?) {
        if (!id.isNullOrBlank() && (seconds == null || seconds == offset)) savedIds.add(id)
    }

    fun readPage(page: VideoMessagesResponse.Comments): List<VideoMessagesResponse.Comment> {
        val next = if (page.pageInfo?.hasNextPage != false) page.nextCursor else null
        check(next == null || next != cursor) { "Video comments cursor did not advance" }
        check(next != null || page.pageInfo?.hasNextPage != true) { "Missing video comments cursor" }
        val filter = resumed && (cursor == null || savedIds.isNotEmpty())
        val messages = page.edges.orEmpty().mapNotNull { edge ->
            val node = edge?.node ?: return@mapNotNull null
            if (!filter) return@mapNotNull node
            val seconds = node.contentOffsetSeconds ?: return@mapNotNull null
            val id = node.id ?: return@mapNotNull null
            node.takeIf { seconds > offset || (seconds == offset && id !in savedIds) }
        }
        if (filter && (messages.lastOrNull()?.contentOffsetSeconds ?: offset) > offset) savedIds.clear()
        cursor = next
        return messages
    }
}
