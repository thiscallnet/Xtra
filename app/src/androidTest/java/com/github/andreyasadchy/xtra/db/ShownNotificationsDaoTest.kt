package com.github.andreyasadchy.xtra.db

import android.app.NotificationManager
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.model.NotificationUser
import com.github.andreyasadchy.xtra.model.ShownNotification
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.repository.LiveNotificationDeduplicator
import com.github.andreyasadchy.xtra.repository.NotificationsRepository
import com.github.andreyasadchy.xtra.ui.main.LiveNotificationMonitor
import com.github.andreyasadchy.xtra.ui.main.LiveNotificationNotifier
import com.github.andreyasadchy.xtra.util.C
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ShownNotificationsDaoTest {

    private lateinit var database: AppDatabase

    @Before
    fun createDatabase() {
        database = Room.inMemoryDatabaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext,
            AppDatabase::class.java,
        ).build()
    }

    private val stream = Stream(id = "123", channelId = "42", createdAt = "2026-01-01T00:00:00Z")

    @Test
    fun liveObservationRequiresMembershipAndQueuesOnlyOnce() {
        val dedup = LiveNotificationDeduplicator(database.shownNotifications())
        assertEquals(0, dedup.processStreams(listOf(stream), true).size)
        database.notificationUsers().insert(NotificationUser("42"))
        assertEquals(1, dedup.processStreams(listOf(stream), true).size)
        assertEquals(0, dedup.processStreams(listOf(stream), true).size)
        assertEquals("42:123", database.notificationEvents().getAll().single().eventId)
    }

    @Test
    fun failedQueueWriteDoesNotConsumeBroadcast() {
        val dedup = LiveNotificationDeduplicator(database.shownNotifications())
        database.notificationUsers().insert(NotificationUser("42"))
        val sql = database.openHelper.writableDatabase
        sql.execSQL("CREATE TRIGGER fail_queue BEFORE INSERT ON notification_events BEGIN SELECT RAISE(ABORT, 'test'); END")
        val failed = runCatching { dedup.processStreams(listOf(stream), true) }
        assertEquals(true, failed.isFailure)
        assertEquals(0, database.shownNotifications().getAll().size)
        sql.execSQL("DROP TRIGGER fail_queue")
        assertEquals(1, dedup.processStreams(listOf(stream), true).size)
        assertEquals(1, database.notificationEvents().getAll().size)
    }

    @Test
    fun baselineAndLegacyMarkersSuppressAlerts() {
        val dao = database.shownNotifications()
        val dedup = LiveNotificationDeduplicator(dao)
        database.notificationUsers().insert(NotificationUser("42"))
        dedup.processStreams(listOf(stream), false)
        assertEquals(0, dedup.processStreams(listOf(stream), true).size)
        dao.deleteList(dao.getAll())
        dao.insert(ShownNotification("42", java.time.Instant.parse(stream.createdAt).toEpochMilli()))
        assertEquals(0, dedup.processStreams(listOf(stream), true).size)
        assertEquals("123", dao.getAll().single().streamId)
        assertEquals(0, database.notificationEvents().getAll().size)
    }

    @Test
    fun observedBroadcastReachesAndroidOnceDuringSlowPoll() = runBlocking {
        checkSlowPoll(restarted = false)
    }

    @Test
    fun latePollCannotReplaceRestartedBroadcast() = runBlocking {
        checkSlowPoll(restarted = true)
    }

    @Test
    fun previouslyQueuedBroadcastIsDiscardedAfterRestart() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as XtraApp
        val repository = NotificationsRepository(
            database.shownNotifications(), database.notificationUsers(), database.notificationEvents(),
            app.xtraModule.graphQLRepository, app.xtraModule.helixRepository,
        )
        database.notificationUsers().insert(NotificationUser("42"))
        repository.enqueueObservedStreams(listOf(stream))
        val newer = Stream(id = "456", channelId = "42", createdAt = "2026-01-01T00:01:00Z")
        repository.enqueueObservedStreams(listOf(newer))
        assertEquals(2, database.notificationEvents().getAll().size)
        assertEquals("42:456", repository.getPendingNotificationEvents().single().eventId)
        repository.markNotificationDelivered("42:456")
        assertEquals(0, database.notificationEvents().getAll().size)
    }

    private suspend fun checkSlowPoll(restarted: Boolean) = coroutineScope {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as XtraApp
        val notifier = LiveNotificationNotifier(app)
        assumeTrue("Notifications must be allowed on the test device", notifier.canPostNotifications())
        val manager = requireNotNull(app.getSystemService(NotificationManager::class.java))
        val id = "test-live-observation"
        val tag = "xtra_live:$id"
        val sample = Stream(
            id = "test-broadcast", channelId = id, channelName = "Mira", channelLogin = "mira",
            title = "Painting the Alps", gameName = "Art", createdAt = java.time.Instant.now().toString(),
            channelImageURL = "file:///nonexistent-test-avatar",
        )
        val pollStream = if (restarted) Stream(
            id = "previous-broadcast", channelId = id, channelName = "Mira",
            title = "Old stream", createdAt = java.time.Instant.parse(sample.createdAt).minusSeconds(60).toString(),
        ) else sample
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val repository = NotificationsRepository(
            database.shownNotifications(), database.notificationUsers(), database.notificationEvents(),
            app.xtraModule.graphQLRepository, app.xtraModule.helixRepository,
            liveNotificationStreamsProvider = {
                started.complete(Unit)
                release.await()
                listOf(pollStream)
            },
        )
        val name = "test-live-${java.util.UUID.randomUUID()}"
        val prefs = app.getSharedPreferences(name, android.content.Context.MODE_PRIVATE)
        prefs.edit().putBoolean(C.LIVE_NOTIFICATIONS_ENABLED, true)
            .putBoolean(C.LIVE_NOTIFICATION_BASELINE_INITIALIZED, true)
            .putString(C.LIVE_NOTIFICATIONS_MODE, C.LIVE_NOTIFICATIONS_MODE_FAST)
            .putString(C.UI_FOLLOW_BUTTON, "1").commit()
        val monitor = LiveNotificationMonitor(app, repository, prefs)
        database.notificationUsers().insert(NotificationUser(id))
        val poll = async(Dispatchers.IO) { monitor.poll() }
        try {
            withTimeout(5_000) {
                started.await()
                monitor.observed(listOf(sample))
                while (manager.activeNotifications.none { it.tag == tag }) delay(50)
            }
            val posted = manager.activeNotifications.single { it.tag == tag }.notification
            assertEquals(true, posted.extras.getCharSequence(android.app.Notification.EXTRA_TITLE).toString().contains("Mira"))
            release.complete(Unit)
            assertEquals(0, poll.await().delivered)
            val active = manager.activeNotifications.single { it.tag == tag }.notification
            assertEquals(
                "$id:test-broadcast",
                active.extras.getString("com.github.andreyasadchy.xtra.live_notification_event_id"),
            )
            assertEquals(0, notifier.deliverPending(repository))
            assertEquals(0, repository.getPendingNotificationEvents().size)
        } finally {
            release.complete(Unit)
            poll.join()
            manager.cancel(tag, id.hashCode())
            app.deleteSharedPreferences(name)
        }
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun concurrentClaimsForTheSameStreamIdOnlyInsertOnce() = runBlocking {
        val results = coroutineScope {
            (1..2).map {
                async(Dispatchers.Default) {
                    database.shownNotifications().insert(
                        ShownNotification(
                            channelId = "A",
                            streamId = "123",
                            startedAt = 1L,
                        )
                    )
                }
            }.awaitAll()
        }

        assertEquals(1, results.count { it != -1L })
        assertEquals(1, database.shownNotifications().getAll().size)
    }
}
