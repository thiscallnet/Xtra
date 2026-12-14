package com.github.andreyasadchy.xtra.ui.following.overview

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UpcomingRequestsTest {
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun slowSchedulesLeaveRoomForLateVideosThenUseAllSixSlots() = runTest {
        val shared = Semaphore(6)
        val startVideos = CompletableDeferred<Unit>()
        val finishSchedules = CompletableDeferred<Unit>()
        var published = false
        val videos = launch {
            startVideos.await()
            shared.withPermit { published = true }
        }
        val schedules = UpcomingRequests(shared, videos)
        var started = 0
        repeat(100) {
            launch {
                schedules.withPermit {
                    started++
                    finishSchedules.await()
                }
            }
        }
        try {
            runCurrent()
            assertEquals(3, started)
            startVideos.complete(Unit)
            runCurrent()
            assertTrue(published)
            assertEquals(6, started)
        } finally {
            finishSchedules.complete(Unit)
            startVideos.complete(Unit)
        }
    }
}
