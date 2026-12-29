package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.model.chat.Prediction
import com.github.andreyasadchy.xtra.util.chat.PredictionStateStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatPredictionCountdownTest {
    private val prediction = Prediction(
        id = "current",
        createdAt = null,
        outcomes = null,
        predictionWindowSeconds = null,
        status = "ACTIVE",
        title = null,
        winningOutcomeId = null,
        locksAt = System.currentTimeMillis() + 60_000L,
    )

    @Test
    fun staleDeadlineCannotClearOrExpireReplacement() {
        val store = PredictionStateStore()
        store.restore(prediction) {}
        val token = Any()
        val seconds = MutableStateFlow<Int?>(9)
        assertFalse(updatePredictionCountdownState(store, { token }, Any(), 0, seconds) {
            error("Stale countdown expired the replacement")
        })
        assertEquals(9, seconds.value)
        assertTrue(updatePredictionCountdownState(store, { token }, token, 1001, seconds) {
            error("Countdown expired too early")
        })
        assertEquals(2, seconds.value)
        var expired: Prediction? = null
        assertFalse(updatePredictionCountdownState(store, { token }, token, 0, seconds) { expired = it })
        assertSame(prediction, expired)
        assertNull(seconds.value)
    }

    @Test
    fun clearAndLockCancelTheCountdown() = runTest {
        val countdown = ChatPredictionCountdown(this, PredictionStateStore()) { error("Unexpected expiry") }
        countdown.update(prediction)
        assertTrue(countdown.predictionSecondsLeft.value!! > 0)
        countdown.clear()
        assertNull(countdown.predictionSecondsLeft.value)
        countdown.update(prediction)
        countdown.update(prediction.copy(status = "LOCKED"))
        assertNull(countdown.predictionSecondsLeft.value)
    }
}
