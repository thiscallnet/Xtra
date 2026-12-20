package com.github.andreyasadchy.xtra.util.chat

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
