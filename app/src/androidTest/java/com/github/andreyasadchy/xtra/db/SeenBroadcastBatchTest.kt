package com.github.andreyasadchy.xtra.db

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.model.NotificationEvent
import com.github.andreyasadchy.xtra.model.NotificationUser
import com.github.andreyasadchy.xtra.model.ShownNotification
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.repository.LiveNotificationDeduplicator
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class SeenBroadcastBatchTest {
    private val db = Room.inMemoryDatabaseBuilder(
        InstrumentationRegistry.getInstrumentation().targetContext,
        AppDatabase::class.java,
    ).build()
    private val dao = db.shownNotifications()

    private fun stream(id: String) = Stream(id = id, channelId = id, createdAt = "2026-01-01T00:00:00Z")

    @After
    fun close() = db.close()

    @Test
    fun knownBroadcastsSkipClaimsAndResetIsVisibleNextPoll() {
        var queries = 0
        var claims = 0
        var resetAfterLookup = false
        val dedup = LiveNotificationDeduplicator(object : ShownNotificationsDao by dao {
            override fun seenStreamIds(ids: List<String>): List<String> {
                queries++
                val seen = dao.seenStreamIds(ids)
                if (resetAfterLookup) {
                    resetAfterLookup = false
                    dao.deleteList(listOf(requireNotNull(dao.getByStreamId("1"))))
                }
                return seen
            }

            override fun claim(item: ShownNotification, event: NotificationEvent?): Boolean {
                claims++
                return dao.claim(item, event)
            }
        })
        val streams = (1..1000).map { stream(it.toString()) }
        val markers = streams.map { ShownNotification(channelId = it.channelId!!, streamId = it.id!!, startedAt = 1L) }
        dao.insertList(markers)
        repeat(60) { assertEquals(0, dedup.processStreams(streams.take(100), true).size) }
        assertEquals(60, queries)
        assertEquals(0, dedup.processStreams(streams, false).size)
        assertEquals(62, queries)
        assertEquals(0, claims)

        db.notificationUsers().insert(NotificationUser("1"))
        // A reset after the read leaves this poll's snapshot intact, but cannot suppress the next poll.
        resetAfterLookup = true
        assertEquals(0, dedup.processStreams(streams.take(2), true).size)
        assertEquals(0, claims)
        assertEquals(0, db.notificationEvents().getAll().size)
        assertEquals(listOf("1"), dedup.processStreams(streams.take(2), true).map { it.id })
        assertEquals(1, claims)
        assertEquals("1:1", db.notificationEvents().getAll().single().eventId)
    }

    @Test
    fun concurrentMissesStillClaimOnceAndConvertLegacyMarkers() = runBlocking {
        val barrier = CyclicBarrier(2)
        val dedup = LiveNotificationDeduplicator(object : ShownNotificationsDao by dao {
            override fun seenStreamIds(ids: List<String>): List<String> {
                val seen = dao.seenStreamIds(ids)
                barrier.await(10, TimeUnit.SECONDS)
                return seen
            }
        })
        db.notificationUsers().insertList(listOf(NotificationUser("1"), NotificationUser("2")))
        dao.insert(ShownNotification("2", 1767225600000L))
        val results = List(2) {
            async(Dispatchers.IO) { dedup.processStreams(listOf(stream("1"), stream("2")), true) }
        }.awaitAll()
        assertEquals(listOf("1"), results.flatten().map { it.id })
        assertEquals("1:1", db.notificationEvents().getAll().single().eventId)
        assertEquals(listOf("1", "2"), dao.getAll().map { it.streamId }.sorted())
    }
}
