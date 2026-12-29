package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.model.chat.Prediction
import com.github.andreyasadchy.xtra.util.chat.PredictionState
import com.github.andreyasadchy.xtra.util.chat.PredictionStateStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal fun updatePredictionCountdownState(
    predictionStateStore: PredictionStateStore,
    currentDeadlineToken: () -> Any?,
    deadlineToken: Any,
    remainingMs: Long,
    predictionSecondsLeft: MutableStateFlow<Int?>,
    onExpired: (Prediction?) -> Unit,
): Boolean = predictionStateStore.withLock { current ->
    if (currentDeadlineToken() !== deadlineToken) {
        return@withLock false
    }

    if (remainingMs <= 0L) {
        predictionSecondsLeft.value = null
        onExpired(current)
        false
    } else {
        val remainingSeconds = ((remainingMs + 999L) / 1_000L).toInt()
        if (predictionSecondsLeft.value != remainingSeconds) {
            predictionSecondsLeft.value = remainingSeconds
        }
        true
    }
}

internal class ChatPredictionCountdown(
    private val scope: CoroutineScope,
    private val predictionStateStore: PredictionStateStore,
    private val onExpired: (Prediction?) -> Unit,
) {
    val predictionSecondsLeft = MutableStateFlow<Int?>(null)
    private var predictionCountdownJob: Job? = null
    private var predictionDeadlineToken: Any? = null

    fun clear() {
        predictionSecondsLeft.value = null
        predictionCountdownJob?.cancel()
        predictionCountdownJob = null
        predictionDeadlineToken = null
    }

    fun update(value: Prediction) {
        predictionCountdownJob?.cancel()
        predictionCountdownJob = null
        predictionDeadlineToken = null
        if (!PredictionState.isBettingOpen(value)) {
            predictionSecondsLeft.value = null
            return
        }
        val start = value.startedAt ?: value.createdAt
        val duration = value.predictionWindowSeconds
        val endsAt = value.lockedAt ?: value.locksAt
            ?: start?.let { duration?.let { seconds -> it + seconds * 1_000L } }
        val remainingMillis = endsAt?.minus(System.currentTimeMillis())
        val secondsLeft = remainingMillis?.let { remaining ->
            ((remaining + 999L) / 1_000L).toInt().coerceAtLeast(0)
        }
        predictionSecondsLeft.value = secondsLeft
        if (remainingMillis != null && remainingMillis > 0L) {
            val deadlineToken = Any()
            predictionDeadlineToken = deadlineToken
            startPredictionCountdown(endsAt, deadlineToken)
        } else if (remainingMillis != null) {
            onExpired(predictionStateStore.snapshot())
        }
    }

    private fun startPredictionCountdown(
        endsAt: Long,
        deadlineToken: Any,
    ) {
        predictionCountdownJob?.cancel()
        predictionCountdownJob = scope.launch {
            while (isActive) {
                val remainingMs = endsAt - System.currentTimeMillis()
                val keepRunning = updatePredictionCountdownState(
                    predictionStateStore = predictionStateStore,
                    currentDeadlineToken = { predictionDeadlineToken },
                    deadlineToken = deadlineToken,
                    remainingMs = remainingMs,
                    predictionSecondsLeft = predictionSecondsLeft,
                    onExpired = onExpired,
                )

                if (!keepRunning) {
                    break
                }
                /*
                 * Wake at the next visible second boundary.
                 * We always recalculate from absolute endsAt, therefore delays
                 * do not accumulate countdown drift.
                 */
                val delayMs = remainingMs % 1_000L
                delay(
                    if (delayMs == 0L) {
                        1_000L
                    } else {
                        delayMs
                    }
                )
            }
        }
    }
}
