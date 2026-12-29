package com.github.andreyasadchy.xtra.ui.chat

import android.os.SystemClock
import com.github.andreyasadchy.xtra.model.chat.Badge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal class ChatSlowMode(private val viewModelScope: CoroutineScope) {
    private var slowModeLastMessageElapsedRealtime: Long? = null
    private var slowModeCountdownJob: Job? = null
    private val slowModeMessageDedupe = SlowModeMessageDedupe()
    private val _slowModeState = MutableStateFlow(SlowModeState())
    val slowModeState: StateFlow<SlowModeState> = _slowModeState

    fun onAcceptedOwnChatMessage(identity: SlowModeMessageIdentity) {
        val intervalSeconds = _slowModeState.value.intervalSeconds ?: return
        val nowElapsedRealtime = SystemClock.elapsedRealtime()
        if (!slowModeMessageDedupe.accept(identity, nowElapsedRealtime)) return
        slowModeLastMessageElapsedRealtime = nowElapsedRealtime
        val current = _slowModeState.value
        val remaining = if (current.applicability == SlowModeApplicability.EXEMPT) {
            0
        } else {
            slowModeRemainingSeconds(
                intervalSeconds,
                slowModeLastMessageElapsedRealtime,
                nowElapsedRealtime,
            )
        }
        _slowModeState.value = current.copy(remainingSeconds = remaining)
        updateSlowModeCountdown()
    }

    fun updateSlowModeFromValue(slow: String?) {
        val intervalSeconds = slow?.toIntOrNull()?.takeIf { it > 0 }
        if (intervalSeconds == null) {
            slowModeCountdownJob?.cancel()
            slowModeCountdownJob = null
            slowModeLastMessageElapsedRealtime = null
            slowModeMessageDedupe.clear()
            _slowModeState.value = SlowModeState(
                applicability = _slowModeState.value.applicability,
            )
            return
        }
        val current = _slowModeState.value
        val remaining = if (current.applicability == SlowModeApplicability.EXEMPT) {
            0
        } else {
            slowModeRemainingSeconds(
                intervalSeconds,
                slowModeLastMessageElapsedRealtime,
                SystemClock.elapsedRealtime(),
            )
        }
        _slowModeState.value = current.copy(
            intervalSeconds = intervalSeconds,
            remainingSeconds = remaining,
        )
        updateSlowModeCountdown()
    }

    fun updateSlowModeApplicability(tags: Map<String, String>) {
        if (!tags.containsKey("mod") && !tags.containsKey("badges") && !tags.containsKey("subscriber")) return
        val badges = tags["badges"].orEmpty()
            .split(',')
            .mapNotNull { it.substringBefore('/').takeIf(String::isNotBlank) }
        val applicability = when {
            tags["mod"] == "1" || "moderator" in badges || "broadcaster" in badges || "vip" in badges -> SlowModeApplicability.EXEMPT
            tags["subscriber"] == "0" -> SlowModeApplicability.APPLIES
            else -> SlowModeApplicability.UNKNOWN
        }
        val current = _slowModeState.value
        val intervalSeconds = current.intervalSeconds
        val remaining = if (intervalSeconds == null || applicability == SlowModeApplicability.EXEMPT) {
            0
        } else {
            slowModeRemainingSeconds(
                intervalSeconds,
                slowModeLastMessageElapsedRealtime,
                SystemClock.elapsedRealtime(),
            )
        }
        _slowModeState.value = current.copy(
            applicability = applicability,
            remainingSeconds = remaining,
        )
        updateSlowModeCountdown()
    }

    fun updateSlowModeApplicabilityFromBadges(badges: List<Badge>?) {
        if (badges == null) return
        val badgeSets = badges.map { it.setId }
        val applicability = when {
            "moderator" in badgeSets || "broadcaster" in badgeSets || "vip" in badgeSets -> SlowModeApplicability.EXEMPT
            "subscriber" in badgeSets -> SlowModeApplicability.UNKNOWN
            else -> SlowModeApplicability.APPLIES
        }
        val current = _slowModeState.value
        val intervalSeconds = current.intervalSeconds
        val remaining = if (intervalSeconds == null || applicability == SlowModeApplicability.EXEMPT) {
            0
        } else {
            slowModeRemainingSeconds(
                intervalSeconds,
                slowModeLastMessageElapsedRealtime,
                SystemClock.elapsedRealtime(),
            )
        }
        _slowModeState.value = current.copy(
            applicability = applicability,
            remainingSeconds = remaining,
        )
        updateSlowModeCountdown()
    }

    private fun updateSlowModeCountdown() {
        val current = _slowModeState.value
        if (!current.enabled || current.applicability == SlowModeApplicability.EXEMPT || !current.coolingDown) {
            slowModeCountdownJob?.cancel()
            slowModeCountdownJob = null
            return
        }
        if (slowModeCountdownJob?.isActive == true) return
        slowModeCountdownJob = viewModelScope.launch {
            while (isActive) {
                val state = _slowModeState.value
                val intervalSeconds = state.intervalSeconds ?: break
                if (state.applicability == SlowModeApplicability.EXEMPT) break
                val remaining = slowModeRemainingSeconds(
                    intervalSeconds,
                    slowModeLastMessageElapsedRealtime,
                    SystemClock.elapsedRealtime(),
                )
                if (_slowModeState.value != state) continue
                if (remaining <= 0) {
                    _slowModeState.value = state.copy(remainingSeconds = 0)
                    break
                }
                if (state.remainingSeconds != remaining) {
                    _slowModeState.value = state.copy(remainingSeconds = remaining)
                }
                delay(1000L)
            }
        }
    }

    fun resetSlowModeState() {
        slowModeCountdownJob?.cancel()
        slowModeCountdownJob = null
        slowModeLastMessageElapsedRealtime = null
        slowModeMessageDedupe.clear()
        _slowModeState.value = SlowModeState()
    }
}
