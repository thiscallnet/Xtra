package com.github.andreyasadchy.xtra.model

import com.github.andreyasadchy.xtra.model.ui.SearchHistoryItem
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.model.ui.Video
import com.github.andreyasadchy.xtra.model.ui.toVideo
import com.github.andreyasadchy.xtra.model.ui.video
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DatabaseMappingTest {
    @Test
    fun notificationPreservesBroadcastIdentityAndFallback() {
        val stream = Stream(channelId = "42", id = "7", title = "Live")
        val event = checkNotNull(notificationEventFromStream(stream, 123))
        assertEquals("42:7", event.eventId)
        assertEquals("7", event.toStream().id)
        assertEquals("Live", event.toStream().title)
        stream.id = null
        assertEquals("42:123", notificationEventFromStream(stream, 123)?.eventId)
        assertNull(notificationEventFromStream(Stream(channelId = " "), 123))
    }

    @Test
    fun searchVideoRoundTripsAndRejectsUnreadablePayloads() {
        val video = Video(id = "7", title = "Replay", channelId = "42", durationSeconds = 120)
        val item = checkNotNull(SearchHistoryItem.video(video))
        val restored = checkNotNull(item.toVideo())
        assertEquals(video.id, restored.id)
        assertEquals(video.channelId, restored.channelId)
        assertEquals(video.durationSeconds, restored.durationSeconds)
        assertNull(SearchHistoryItem.video(Video(id = "7")))
        assertNull(SearchHistoryItem(item.kind, "7", "Replay", null, null, 1, 0, "{").toVideo())
    }
}
