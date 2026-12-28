package com.github.andreyasadchy.xtra.db

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.model.NotificationUser
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.repository.NotificationsRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class NotificationUserProjectionTest {
    @Test
    fun orderedIdsAndCountReflectMembershipChangesDuringPoll() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as XtraApp
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).build()
        try {
            val users = db.notificationUsers()
            val old = Stream(id = "123", channelId = "42", createdAt = "2026-01-01T00:00:00Z")
            val current = Stream(id = "456", channelId = "2000", createdAt = "2026-01-01T00:01:00Z")
            val repository = NotificationsRepository(
                db.shownNotifications(), users, db.notificationEvents(),
                app.xtraModule.graphQLRepository, app.xtraModule.helixRepository,
                liveNotificationStreamsProvider = {
                    // Simulate account sync after selecting IDs, before processing the response.
                    users.replaceAll(listOf(NotificationUser("2000")))
                    listOf(old)
                },
            )
            assertEquals(0, repository.getNotificationUserCount())
            val ids = (1000 downTo 1).map { it.toString() }
            users.replaceAll((ids + "42").map(::NotificationUser))
            assertEquals(ids.sorted(), repository.getNotificationUserIds())
            assertEquals(1000, repository.getNotificationUserCount())

            val streams = repository.getNewStreams(
                networkLibrary = null,
                gqlHeaders = emptyMap(),
                helixHeaders = emptyMap(),
                includeFollowedStreams = false,
                enqueueNotificationEvents = true,
            )
            assertEquals(0, streams.size)
            assertEquals(0, db.notificationEvents().getAll().size)
            assertEquals(listOf("2000"), repository.getNotificationUserIds())
            assertEquals(1, repository.getNotificationUserCount())
            repository.enqueueObservedStreams(listOf(old, current))
            assertEquals("2000:456", db.notificationEvents().getAll().single().eventId)
        } finally {
            db.close()
        }
    }
}
