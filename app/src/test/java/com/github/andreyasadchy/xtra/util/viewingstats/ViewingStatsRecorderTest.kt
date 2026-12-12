package com.github.andreyasadchy.xtra.util.viewingstats

import com.github.andreyasadchy.xtra.model.stats.ViewingInterval
import com.github.andreyasadchy.xtra.model.stats.ViewingPlaybackMetadata
import com.github.andreyasadchy.xtra.model.stats.ViewingSession
import com.github.andreyasadchy.xtra.repository.ViewingStatsStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ViewingStatsRecorderTest {

    private lateinit var store: FakeViewingStatsStore
    private lateinit var clock: FakeViewingStatsClock
    private lateinit var scope: CoroutineScope
    private lateinit var recorder: ViewingStatsRecorder

    @Before
    fun setUp() {
        store = FakeViewingStatsStore()
        clock = FakeViewingStatsClock()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        recorder = ViewingStatsRecorder(
            repository = store,
            clock = clock,
            checkpointIntervalMs = 60_000L,
            scope = scope,
        )
    }

    @After
    fun tearDown() {
        recorder.close()
        scope.cancel()
    }

    @Test
    fun pausedAndBufferingTimeIsExcluded() = runBlocking {
        recorder.update("player", metadata("channel-a"), true, false)
        recorder.awaitIdle()
        clock.advance(5.minutes)
        recorder.update("player", metadata("channel-a"), false, false)
        recorder.awaitIdle()
        clock.advance(10.minutes)
        recorder.update("player", metadata("channel-a"), false, true)
        recorder.awaitIdle()
        clock.advance(5.minutes)
        recorder.update("player", metadata("channel-a"), true, false)
        recorder.awaitIdle()
        clock.advance(5.minutes)
        recorder.release("player")
        recorder.awaitIdle()

        assertEquals(10.minutes, store.intervals.sumOf { it.watchedMs })
        assertEquals(1, store.sessions.size)
    }

    @Test
    fun semanticIngressHasBoundedPendingWorkWhenPersistenceStalls() = runBlocking {
        val localStore = FakeViewingStatsStore().also { it.writeDelayMs = 8L }
        // Producers deliberately fill the bounded semantic channel. Keep the
        // recorder worker on the same IO-style dispatcher used in production;
        // putting blocking producers and the worker on a small Default pool
        // can starve the worker before it gets a chance to drain the channel.
        val localScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val localRecorder = ViewingStatsRecorder(
            repository = localStore,
            clock = clock,
            scope = localScope,
        )
        try {
            val producers = List(4) { producer ->
                launch(Dispatchers.Default) {
                    repeat(40) { update ->
                        localRecorder.update(
                            sourceId = "source-$producer",
                            metadata = metadata("channel-${update % 2}"),
                            isPlaying = true,
                            isBuffering = false,
                        )
                    }
                }
            }
            delay(40L)

            val pending = localRecorder.pendingSemanticWorkForTest()
            assertTrue("queue was not saturated: pending=$pending", pending in 128..129)

            // Once the queue has been observed under pressure, let persistence
            // drain without making the test pay the artificial stall per write.
            localStore.writeDelayMs = 0L
            producers.joinAll()
            repeat(4) { localRecorder.release("source-$it") }
            localRecorder.awaitIdle()

            assertEquals(160, localStore.sessions.size)
        } finally {
            localRecorder.close()
            delay(40L)
            localScope.cancel()
        }
    }

    @Test
    fun checkpointFailureDoesNotLoseTheFollowingStop() = runBlocking {
        recorder.update("service", metadata("channel-a"), true, false)
        recorder.awaitIdle()
        clock.advance(30.seconds)
        store.failNextCheckpoint = true

        recorder.flush()
        recorder.release("service")
        recorder.awaitIdle()

        assertEquals(30.seconds, store.intervals.single().watchedMs)
    }

    @Test
    fun repeatedUpdatesFromFragmentRecreationDoNotDuplicateTime() = runBlocking {
        recorder.update("service", metadata("channel-a"), true, false)
        recorder.update("service", metadata("channel-a"), true, false)
        recorder.awaitIdle()
        clock.advance(8.minutes)
        recorder.update("service", metadata("channel-a"), true, false)
        recorder.update("service", metadata("channel-a"), true, false)
        recorder.release("service")
        recorder.awaitIdle()

        assertEquals(8.minutes, store.intervals.sumOf { it.watchedMs })
        assertEquals(1, store.sessions.size)
    }

    @Test
    fun resetWhilePlayingStartsAZeroBasedSession() = runBlocking {
        recorder.update("service", metadata("channel-a"), true, false)
        recorder.awaitIdle()
        clock.advance(5.minutes)
        recorder.update("service", metadata("channel-a"), true, false)
        recorder.reset()
        recorder.awaitIdle()
        clock.advance(3.minutes)
        recorder.update("service", metadata("channel-a"), true, false)
        recorder.release("service")
        recorder.awaitIdle()

        assertEquals(1, store.sessions.size)
        assertEquals(3.minutes, store.intervals.sumOf { it.watchedMs })
        assertTrue(store.sessions.single().startedAt >= clock.wallTime - 3.minutes)
    }

    private fun metadata(channelId: String, contentId: String? = "live-stream") = ViewingPlaybackMetadata(
        channelId = channelId,
        channelLogin = channelId,
        channelName = channelId,
        channelImage = null,
        contentType = if (contentId?.startsWith("vod") == true) ViewingPlaybackMetadata.CONTENT_TYPE_VOD else ViewingPlaybackMetadata.CONTENT_TYPE_LIVE,
        contentId = contentId,
    )

    private class FakeViewingStatsClock(
        var elapsed: Long = 0L,
        var wallTime: Long = 1_704_067_200_000L,
    ) : ViewingStatsClock {
        override fun elapsedRealtime(): Long = elapsed
        override fun currentTimeMillis(): Long = wallTime

        fun advance(milliseconds: Long) {
            elapsed += milliseconds
            wallTime += milliseconds
        }
    }

    private class FakeViewingStatsStore : ViewingStatsStore {
        private var nextId = 1L
        var checkpointCalls = 0
        var failNextCheckpoint = false
        var writeDelayMs = 0L
        val sessions = mutableListOf<ViewingSession>()
        val intervals = mutableListOf<ViewingInterval>()
        val checkpointBatches = mutableListOf<List<String>>()
        val channelACheckpoint = CompletableDeferred<Unit>()
        val channelBCheckpoint = CompletableDeferred<Unit>()

        override suspend fun insertSession(metadata: ViewingPlaybackMetadata, startedAt: Long): Long {
            delayIfNeeded()
            val id = nextId++
            sessions += ViewingSession(
                id = id,
                channelId = metadata.normalizedChannelId!!,
                channelLogin = metadata.channelLogin,
                channelName = metadata.channelName,
                channelImage = metadata.channelImage,
                contentType = metadata.contentType,
                contentId = metadata.contentId,
                startedAt = startedAt,
                endedAt = startedAt,
                watchedMs = 0L,
                lastCheckpointAt = startedAt,
            )
            return id
        }

        override suspend fun updateSession(session: ViewingSession) {
            delayIfNeeded()
            sessions.replaceById(session.id, session)
        }

        override suspend fun insertInterval(metadata: ViewingPlaybackMetadata, sessionId: Long, startAt: Long): Long {
            delayIfNeeded()
            val id = nextId++
            intervals += ViewingInterval(
                id = id,
                sessionId = sessionId,
                channelId = metadata.normalizedChannelId!!,
                channelLogin = metadata.channelLogin,
                channelName = metadata.channelName,
                channelImage = metadata.channelImage,
                categoryId = metadata.categoryId,
                categoryName = metadata.categoryName,
                categoryImage = metadata.categoryImage,
                contentType = metadata.contentType,
                contentId = metadata.contentId,
                streamTitle = metadata.title,
                startAt = startAt,
                endAt = startAt,
                watchedMs = 0L,
                lastCheckpointAt = startAt,
            )
            return id
        }

        override suspend fun updateInterval(interval: ViewingInterval) {
            delayIfNeeded()
            intervals.replaceById(interval.id, interval)
        }

        override suspend fun updateCheckpoints(
            intervals: List<ViewingInterval>,
            sessions: List<ViewingSession>,
        ) {
            checkpointCalls++
            checkpointBatches += intervals.map { it.channelId }
            if (intervals.any { it.channelId == "channel-a" }) {
                channelACheckpoint.complete(Unit)
            }
            if (intervals.any { it.channelId == "channel-b" }) {
                channelBCheckpoint.complete(Unit)
            }
            if (failNextCheckpoint) {
                failNextCheckpoint = false
                throw IllegalStateException("injected checkpoint failure")
            }
            intervals.forEach { updateInterval(it) }
            sessions.forEach { updateSession(it) }
        }

        override suspend fun resetAll() {
            sessions.clear()
            intervals.clear()
        }

        private suspend fun delayIfNeeded() {
            if (writeDelayMs > 0L) delay(writeDelayMs)
        }

        private fun <T> MutableList<T>.replaceById(id: Long, value: T) {
            val index = indexOfFirst {
                when (it) {
                    is ViewingSession -> it.id == id
                    is ViewingInterval -> it.id == id
                    else -> false
                }
            }
            if (index >= 0) this[index] = value else add(value)
        }
    }

    private val Int.minutes: Long get() = this * 60_000L
    private val Int.seconds: Long get() = this * 1_000L
    private val Int.hours: Long get() = this * 3_600_000L
    private val Int.milliseconds: Long get() = this.toLong()
}
