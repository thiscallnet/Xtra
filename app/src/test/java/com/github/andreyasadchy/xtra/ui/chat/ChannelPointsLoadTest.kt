package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.model.ui.ChannelPointReward
import com.github.andreyasadchy.xtra.model.ui.ChannelPoints
import com.github.andreyasadchy.xtra.model.ui.WatchStreakReward
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class ChannelPointsLoadTest {
    @Test
    fun balanceOnlyRefreshPreservesCatalogUntilCompleteReplacement() {
        val points = ChannelPoints(
            20, "custom", listOf(ChannelPointReward("1", "Hydrate", 10)), listOf(WatchStreakReward(5, 100)),
        )
        assertEquals(ChannelPoints(0), mergePointsSnapshot(null, null, 0))
        assertEquals(points.copy(balance = 30), mergePointsSnapshot(points, null, 30))
        assertEquals(ChannelPoints(40), mergePointsSnapshot(points, ChannelPoints(30), 40))
    }

    @Test
    fun transientFailureRecoversAndPersistentFailureStops() = runTest {
        var attempts = 0
        retryPointsLoad { ++attempts == 2 }
        assertEquals(2, attempts)
        attempts = 0
        retryPointsLoad { ++attempts == 4 }
        assertEquals(3, attempts)
    }

    @Test
    fun headerAndRewardCardsShareRetriesAndLateBindingsReuseTheResult() = runTest {
        var attempts = 0
        val icon = SharedPointsIcon(this) {
            if (++attempts < 3) null else "custom"
        }
        val displayed = MutableList(31) { "fallback" }
        val bindings = displayed.indices.map { index -> icon.bind { displayed[index] = it } }
        bindings.forEach { it.join() }
        assertEquals(List(31) { "custom" }, displayed)

        var rebuiltCard = "fallback"
        icon.bind { rebuiltCard = it }.join()
        assertEquals("custom", rebuiltCard)
        assertEquals(3, attempts)
    }

    @Test
    fun cancellingDuringBackoffPreventsStaleRetry() = runTest {
        var attempts = 0
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            retryPointsLoad { ++attempts == 2 }
        }
        job.cancelAndJoin()
        assertEquals(1, attempts)
    }
}
