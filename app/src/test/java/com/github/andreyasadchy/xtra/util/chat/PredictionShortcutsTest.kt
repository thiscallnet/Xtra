package com.github.andreyasadchy.xtra.util.chat

import com.github.andreyasadchy.xtra.model.chat.Prediction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PredictionShortcutsTest {
    private fun options(balance: Int?, confirmed: Int = 0, history: List<PredictionSample> = emptyList()) =
        PredictionShortcuts.suggest(balance, confirmed, "current", history)

    @Test
    fun percentagesUseWalletWithoutDuplicatingTheCap() {
        assertEquals(listOf(1000, 2500, 5000, 10000), options(10000).map { it.points })
        val rich = options(1_000_000)
        assertEquals(listOf(1, 5, 10, null), rich.map { it.percent })
        assertEquals(listOf(10000, 50000, 100000, 250000), rich.map { it.points })
        assertTrue(rich.last().maximum)
        assertEquals(240000, options(990000, 10000).last().points)
    }

    @Test
    fun additionsReplaceOneSampleAndRetainTheOriginalWallet() {
        val first = PredictionShortcuts.record(emptyList(), PredictionSample("a", 5000, 100000))
        val next = PredictionShortcuts.record(first, PredictionSample("a", 10000, 95000))
        assertEquals(listOf(PredictionSample("a", 10000, 100000)), next)
        assertEquals(next, PredictionShortcuts.record(next, first.single()))
        assertEquals(next, PredictionShortcuts.record(next, next.single()))
        assertTrue(options(95000, 5000, first).any { it.points == 5000 })
        assertTrue(options(80000, history = next).none { it.points == 10000 })
    }

    @Test
    fun repeatedTotalsAndSharesAdaptToFutureWalletsOnly() {
        val totals = listOf(PredictionSample("a", 10000, 100000), PredictionSample("b", 10000, 200000))
        assertTrue(options(80000, history = totals).any { it.points == 10000 })
        assertTrue(options(75000, 5000, totals).any { it.points == 5000 })
        val shares = listOf(PredictionSample("a", 7000, 100000), PredictionSample("b", 14000, 200000))
        assertTrue(options(80000, history = shares).any { it.percent == 7 && it.points == 5600 })
        assertTrue(options(80000, history = shares.take(1) + shares.last().copy(id = "current")).none { it.percent == 7 })
    }

    @Test
    fun repeatStakeComesFirstWhenAffordableAndStaysOnTheSameSide() {
        val more = options(12000, confirmed = 5000)
        assertEquals(5000, more.first().points)
        assertEquals(10000, PredictionBetPolicy.totalAfterAdditionalBet(5000, more.first().points))
        assertTrue(options(4999, confirmed = 5000).none { it.points == 5000 })
        assertTrue(options(200000, confirmed = 150000).all { it.points <= 100000 })
        fun allowed(side: String, pending: Boolean) = PredictionBetPolicy.canBetOutcome(
            "blue", side, pending, 5000, PredictionShortcuts.MIN, PredictionShortcuts.MAX,
        )
        assertTrue(allowed("blue", false))
        assertTrue(!allowed("red", false))
        assertTrue(!allowed("blue", true))
    }

    @Test
    fun expiredPredictionIsStillOngoingForThePointsSheet() {
        val prediction = Prediction("id", 1000, null, 10, "ACTIVE", "title", null, locksAt = 11000)
        assertTrue(PredictionState.isBettingOpen(prediction, 10999))
        assertTrue(!PredictionState.isBettingOpen(prediction, 11000))
        assertTrue(PredictionState.isOngoing(prediction))
        val locked = prediction.copy(status = "LOCKED")
        assertTrue(!PredictionState.isBettingOpen(locked, 10999))
        assertTrue(PredictionState.isOngoing(locked))
    }

    @Test
    fun respectsBoundsAndHistoryLimit() {
        assertTrue(options(null).isEmpty())
        assertTrue(options(9).isEmpty())
        assertTrue(options(100000, 249991).isEmpty())
        assertEquals(10, options(10).single().points)
        assertEquals(listOf(125000, 250000), options(Int.MAX_VALUE).map { it.points })
        val history = (1..30).fold(emptyList<PredictionSample>()) { past, id ->
            PredictionShortcuts.record(past, PredictionSample(id.toString(), 500, null))
        }
        assertEquals(20, history.size)
        assertEquals("30", history.first().id)
    }
}
