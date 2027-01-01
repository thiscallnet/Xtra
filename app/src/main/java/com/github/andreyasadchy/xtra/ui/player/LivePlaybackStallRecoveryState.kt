package com.github.andreyasadchy.xtra.ui.player

import androidx.media3.common.PlaybackException
import kotlinx.coroutines.delay

// Fail closed if the service cannot establish that an HTTP failure is recoverable.
internal fun isProxyAvailabilityStatus(status: Int): Boolean =
    status == 404 || status == 408 || status == 410 || status in 500..599

internal fun isProxySourceFailure(code: Int): Boolean = when (code) {
    PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
    PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
    PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED,
    PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
    PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> true
    else -> false
}

// Null hands control to the normal Twitch path, including any configured HTTP proxy.
internal fun recoveryProxyIndex(urls: List<String>, current: Int, enabled: Boolean, advance: Boolean): Int? {
    if (!enabled || urls.isEmpty()) return null
    if (current !in urls.indices) return 0
    return (if (advance) current + 1 else current).takeIf { it in urls.indices }
}

/** Tracks retry and buffering state for an active live source. */
internal class LivePlaybackStallRecoveryState(
    private val stallTimeoutMs: Long = DEFAULT_STALL_TIMEOUT_MS,
) {
    private var generation = 0L
    private var bufferingSinceMs: Long? = null
    private val interruptions = ArrayDeque<LongRange>()
    private var played = false
    private var customProxy = false
    private var hasBackup = false
    private var attempts = 0
    private var recoveryInFlight = false
    private var endedRecoveryAttempts = 0
    private var playbackStartedAtMs: Long? = null

    @Synchronized
    fun currentGeneration(): Long = generation

    /** Starts a user initiated source or quality generation and clears its recovery budget. */
    @Synchronized
    fun beginUserGeneration(): Long {
        generation++
        played = false
        interruptions.clear()
        bufferingSinceMs = null
        attempts = 0
        recoveryInFlight = false
        endedRecoveryAttempts = 0
        playbackStartedAtMs = null
        return generation
    }

    /** Starts a recovery generation while retaining the outage's retry count. */
    @Synchronized
    fun beginRecoveryGeneration(): Long {
        generation++
        played = false
        interruptions.clear()
        bufferingSinceMs = null
        recoveryInFlight = true
        return generation
    }

    /** Call only after actual playback resumes, not on READY/onPrepared alone. */
    @Synchronized
    fun onPlaybackStarted(sourceGeneration: Long, nowMs: Long? = null): Boolean {
        if (sourceGeneration != generation) return false
        bufferingSinceMs = null
        played = true
        playbackStartedAtMs = nowMs
        recoveryInFlight = false
        return true
    }

    /** Releases a retry claim after the source request finishes. */
    @Synchronized
    fun finishRecoveryAttempt(sourceStarted: Boolean) {
        recoveryInFlight = false
        if (!sourceStarted) bufferingSinceMs = null
    }

    @Synchronized
    fun onBufferingChanged(
        sourceGeneration: Long,
        isBuffering: Boolean,
        nowMs: Long,
        proxy: Boolean = false,
        backupAvailable: Boolean = false,
    ): Boolean {
        if (sourceGeneration != generation) return false
        if (isBuffering) {
            if (bufferingSinceMs == null) {
                bufferingSinceMs = nowMs
                customProxy = proxy
                hasBackup = backupAvailable
                interruptions.removeAll { it.last <= nowMs - WINDOW_MS }
            }
            return true
        }
        val start = bufferingSinceMs
        if (customProxy && played && start != null && nowMs > start) {
            interruptions.addLast(start..nowMs)
        }
        bufferingSinceMs = null
        return false
    }

    // As the current stall grows, at most one millisecond leaves the window per
    // millisecond added. Find the first cumulative deadline even across partial expiry.
    private fun timeoutMs(start: Long): Long {
        if (!customProxy) return stallTimeoutMs
        if (!played) return if (hasBackup) PROXY_STARTUP_MS else stallTimeoutMs
        if (interruptions.isEmpty()) return PROXY_STALL_MS
        val cutoff = start + SIGNIFICANT_MS - WINDOW_MS
        val third = interruptions.count { it.last - maxOf(it.first, cutoff) >= SIGNIFICANT_MS } >= 2
        var low = 0L
        var high = if (third) SIGNIFICANT_MS else PROXY_STALL_MS
        while (low < high) {
            val duration = (low + high) / 2
            val windowStart = start + duration - WINDOW_MS
            val previous = interruptions.sumOf { (it.last - maxOf(it.first, windowStart)).coerceAtLeast(0L) }
            if (previous + duration >= PROXY_STALL_MS) high = duration else low = duration + 1
        }
        return low
    }

    @Synchronized
    fun remainingMs(nowMs: Long): Long? = bufferingSinceMs?.let {
        (timeoutMs(it) - (nowMs - it)).coerceAtLeast(0L)
    }

    /** Returns the attempt number once per continuous buffering episode. */
    @Synchronized
    fun claimStalledRecovery(sourceGeneration: Long, nowMs: Long): Int? {
        val startedAt = bufferingSinceMs ?: return null
        if (sourceGeneration != generation || recoveryInFlight ||
            nowMs - startedAt < timeoutMs(startedAt)
        ) {
            return null
        }
        resetAttemptsAfterStablePlayback(nowMs)
        attempts++
        recoveryInFlight = true
        bufferingSinceMs = null
        return attempts
    }

    /** Terminal errors and stalled sources share one unbounded retry counter. */
    @Synchronized
    fun claimErrorRecovery(recoveryPending: Boolean = false, nowMs: Long? = null): Int? {
        if (recoveryPending || recoveryInFlight) return null
        resetAttemptsAfterStablePlayback(nowMs)
        attempts++
        recoveryInFlight = true
        bufferingSinceMs = null
        return attempts
    }

    @Synchronized
    private fun resetAttemptsAfterStablePlayback(nowMs: Long?) {
        val startedAt = playbackStartedAtMs ?: return
        val currentTime = nowMs ?: return
        if (currentTime >= startedAt && currentTime - startedAt >= STABLE_PLAYBACK_RESET_MS) {
            attempts = 0
        }
        playbackStartedAtMs = null
    }

    @Synchronized
    fun recoveryAttempts(): Int = attempts

    /** Claims a retry for a live item that reached STATE_ENDED. */
    @Synchronized
    fun claimEndedRecovery(sourceGeneration: Long, nowMs: Long): Int? {
        if (sourceGeneration != generation) return null
        val startedAtMs = playbackStartedAtMs
        if (startedAtMs != null && nowMs >= startedAtMs &&
            nowMs - startedAtMs >= ENDED_RECOVERY_STABILITY_MS
        ) {
            endedRecoveryAttempts = 0
        }
        playbackStartedAtMs = null
        endedRecoveryAttempts++
        return endedRecoveryAttempts
    }

    @Synchronized
    fun resetEndedRecoveryBudget() {
        endedRecoveryAttempts = 0
        playbackStartedAtMs = null
    }

    @Synchronized
    fun endedRecoveryAttempts(): Int = endedRecoveryAttempts

    companion object {
        private const val PROXY_STARTUP_MS = 8_000L
        private const val PROXY_STALL_MS = 12_000L
        private const val SIGNIFICANT_MS = 2_000L
        private const val WINDOW_MS = 60_000L
        const val DEFAULT_STALL_TIMEOUT_MS = 30_000L
        const val ENDED_RECOVERY_STABILITY_MS = 120_000L
        const val STABLE_PLAYBACK_RESET_MS = 120_000L

        fun recoveryDelayMs(attempt: Int, decoderFailure: Boolean): Long {
            if (decoderFailure) return DECODER_FAILURE_RECOVERY_DELAY_MS
            return (INITIAL_RECOVERY_DELAY_MS * (1L shl (attempt - 1).coerceIn(0, 5)))
                .coerceAtMost(MAX_RECOVERY_DELAY_MS)
        }

        private const val INITIAL_RECOVERY_DELAY_MS = 1_500L
        private const val DECODER_FAILURE_RECOVERY_DELAY_MS = 1_500L
        private const val MAX_RECOVERY_DELAY_MS = 30_000L
    }
}

/** Wait for the network without charging offline time against the source retry budget. */
internal suspend fun awaitBackgroundRecovery(
    delayMs: Long,
    stillNeeded: () -> Boolean,
    networkValidated: () -> Boolean,
): Boolean {
    delay(delayMs)
    while (stillNeeded()) {
        if (networkValidated()) return true
        delay(2_000L)
    }
    return false
}
