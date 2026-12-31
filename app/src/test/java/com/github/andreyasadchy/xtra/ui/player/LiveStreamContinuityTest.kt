package com.github.andreyasadchy.xtra.ui.player

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LiveStreamContinuityTest {
    @Test
    fun rewindDelayGrowsWhilePausedAndStaysStableDuringPlayback() {
        val recording = LiveRewindVod("id", 100_000, 1_000, "", null)
        assertEquals(20_000L, recording.liveOffsetMs(80_000, 1_000))
        assertEquals(21_000L, recording.liveOffsetMs(80_000, 2_000))
        assertEquals(21_000L, recording.liveOffsetMs(89_000, 11_000))
    }

    @Test
    fun hudUsesSameRoundingForBothClocks() {
        val trend = LiveBufferHealthTrend()
        assertEquals(LiveBufferHealthTrend.Reading(5, 5, false), trend.update(4_520, 4_780, 0))
        assertEquals(LiveBufferHealthTrend.Reading(0, 1, false), trend.update(499, 500, 500))
        assertNull(trend.update(1_000, -1, 1_000))
        assertNull(trend.update(1_000, null, 2_000))
    }

    @Test
    fun suppressInconsistentReconnectSampleUntilTimelineCatchesUp() {
        val trend = LiveBufferHealthTrend()
        assertNull(trend.update(6_642, 4_745, 0))
        assertEquals(LiveBufferHealthTrend.Reading(4, 5, false), trend.update(3_960, 4_742, 1_109))
    }

    @Test
    fun oldDeclineDoesNotSurviveSampleGap() {
        val trend = LiveBufferHealthTrend()
        trend.update(6_000, 7_000, 0)
        assertTrue(trend.update(3_000, 7_000, 4_000)!!.isDecreasing)
        assertFalse(trend.update(3_000, 7_000, 15_000)!!.isDecreasing)
    }

    @Test
    fun longOutageDoesNotExtendRetryBackoff() = runTest {
        var online = false
        val retry = async { awaitBackgroundRecovery(1_500, { true }, { online }) }
        advanceTimeBy(121_000)
        assertFalse(retry.isCompleted)
        online = true
        advanceTimeBy(2_000)
        assertTrue(retry.isCompleted)
        assertTrue(retry.await())
    }

    @Test
    fun recoveredOrReplacedStreamSkipsRefresh() = runTest {
        var needed = true
        val retry = async { awaitBackgroundRecovery(1_500, { needed }, { false }) }
        advanceTimeBy(4_000)
        needed = false
        assertFalse(retry.await())
    }
}
