package com.github.andreyasadchy.xtra.ui.player

import android.os.SystemClock
import androidx.media3.common.Player
import com.github.andreyasadchy.xtra.graphql.type.BroadcastType
import com.github.andreyasadchy.xtra.graphql.type.VideoSort
import com.github.andreyasadchy.xtra.repository.GraphQLRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlin.math.abs
import kotlin.math.max
import kotlin.time.Instant

// Main-thread only. The old catalog is still selectable during validation.
// Once the service command is sent, cancelling its caller cannot undo it.
internal class RewindQualityValidation {
    private var validating: Job? = null

    suspend fun validate(check: suspend () -> Boolean): Boolean {
        val job = currentCoroutineContext().job
        validating = job
        return try {
            val playable = check()
            job.ensureActive()
            playable
        } finally {
            if (validating === job) validating = null
        }
    }

    fun cancelIfValidating(switch: Job?): Boolean {
        val job = validating ?: return false
        if (job !== switch || !job.isActive) return false
        job.cancel()
        return true
    }
}

const val LIVE_EDGE_THRESHOLD_MS = 15_000L
const val LIVE_REWIND_DURATION_QUANTUM_MS = 10_000L
const val LIVE_REWIND_MAX_CREATED_AT_DELTA_MS = 3 * 60 * 1000L
const val LIVE_TAP_SEEK_STEP_MS = 10_000L
const val LIVE_TAP_SEEK_DEBOUNCE_MS = 450L
const val LIVE_TAP_SEEK_FEEDBACK_HIDE_DELAY_MS = 800L

enum class LiveTapSeekZone {
    LEFT,
    CENTER,
    RIGHT,
}

fun liveTapSeekZone(x: Float, width: Int): LiveTapSeekZone? {
    if (width <= 0 || x < 0f || x >= width) return null
    val fraction = x / width
    return when {
        fraction < 0.4f -> LiveTapSeekZone.LEFT
        fraction > 0.6f -> LiveTapSeekZone.RIGHT
        else -> LiveTapSeekZone.CENTER
    }
}

class LiveTapSeekDoubleTapState {
    private var firstZone: LiveTapSeekZone? = null
    private var pendingZone: LiveTapSeekZone? = null
    private var pendingSecondDownTime = Long.MIN_VALUE
    private var lastAcceptedPairSecondDownTime = Long.MIN_VALUE

    fun recordFirstTap(zone: LiveTapSeekZone?, downTime: Long) {
        firstZone = if (downTime == lastAcceptedPairSecondDownTime) null else zone
        pendingZone = null
        pendingSecondDownTime = Long.MIN_VALUE
    }

    fun recordSecondTapDown(zone: LiveTapSeekZone?, downTime: Long) {
        pendingZone = firstZone?.takeIf { it == zone }
        pendingSecondDownTime = if (pendingZone == null) Long.MIN_VALUE else downTime
        firstZone = null
    }

    fun acceptSecondTap(): LiveTapSeekZone? {
        val acceptedZone = pendingZone
        if (acceptedZone != null) {
            lastAcceptedPairSecondDownTime = pendingSecondDownTime
        }
        clearPendingTap()
        return acceptedZone
    }

    fun rejectSecondTap() {
        clearPendingTap()
    }

    fun clearCandidate() {
        firstZone = null
        clearPendingTap()
    }

    fun reset() {
        clearCandidate()
        lastAcceptedPairSecondDownTime = Long.MIN_VALUE
    }

    private fun clearPendingTap() {
        pendingZone = null
        pendingSecondDownTime = Long.MIN_VALUE
    }
}

enum class LiveTapSeekDirection {
    BACKWARD,
    FORWARD,
}

data class MediaSessionSeekCommandAdditions(
    val seekInCurrentMediaItem: Boolean,
    val seekToPrevious: Boolean,
    val seekToNext: Boolean,
)

data class LiveRewindServiceState(
    val active: Boolean,
    val transitioning: Boolean,
    val vodId: String?,
) {
    val isResolved: Boolean
        get() = !transitioning && (!active || !vodId.isNullOrBlank())
}

fun mediaSessionSeekCommandAdditions(
    systemMediaControlsEnabled: Boolean,
    systemSeekButtonsEnabled: Boolean,
    liveRewindActive: Boolean,
    liveRewindTransitioning: Boolean,
    seekable: Boolean,
): MediaSessionSeekCommandAdditions {
    val systemSeekEnabled = systemMediaControlsEnabled && systemSeekButtonsEnabled && seekable
    return MediaSessionSeekCommandAdditions(
        seekInCurrentMediaItem = liveRewindActive && !liveRewindTransitioning && seekable,
        seekToPrevious = systemSeekEnabled,
        seekToNext = systemSeekEnabled,
    )
}

fun mediaNotificationControllerSeekCommandAdditions(isMediaNotificationController: Boolean): Set<Int> =
    if (isMediaNotificationController) {
        setOf(Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_NEXT)
    } else {
        emptySet()
    }

data class LiveTapSeekTarget(
    val positionMs: Long,
    val atLiveEdge: Boolean,
    val effectiveDeltaMs: Long,
)

sealed interface TransportSeekDecision {
    data object UseNativeCommand : TransportSeekDecision
    data class SeekTo(val positionMs: Long) : TransportSeekDecision
    data class Rejected(val reason: String) : TransportSeekDecision
}

fun transportSeekDecision(
    nativeSeekAvailable: Boolean,
    currentItemAvailable: Boolean,
    seekInCurrentMediaItemAvailable: Boolean,
    seekable: Boolean,
    blockedReason: String?,
    currentPositionMs: Long?,
    durationMs: Long?,
    direction: LiveTapSeekDirection,
    stepMs: Long,
): TransportSeekDecision {
    if (blockedReason != null) return TransportSeekDecision.Rejected(blockedReason)
    if (nativeSeekAvailable) return TransportSeekDecision.UseNativeCommand
    if (!currentItemAvailable) return TransportSeekDecision.Rejected("no_item")
    if (!seekInCurrentMediaItemAvailable) return TransportSeekDecision.Rejected("seek_command_unavailable")
    if (!seekable) return TransportSeekDecision.Rejected("unseekable")
    val currentPosition = currentPositionMs?.takeIf { it >= 0L }
        ?: return TransportSeekDecision.Rejected("unknown_position")
    val targetPosition = transportSeekTargetMs(currentPosition, durationMs, direction, stepMs)
        ?: return TransportSeekDecision.Rejected("invalid_seek_target")
    return TransportSeekDecision.SeekTo(targetPosition)
}

fun transportSeekTargetMs(
    currentPositionMs: Long,
    durationMs: Long?,
    direction: LiveTapSeekDirection,
    stepMs: Long,
): Long? {
    if (currentPositionMs < 0L || stepMs < 0L) return null
    val safeDurationMs = durationMs?.takeIf { it >= 0L }
    val positionMs = safeDurationMs?.let { currentPositionMs.coerceAtMost(it) } ?: currentPositionMs
    return when (direction) {
        LiveTapSeekDirection.BACKWARD -> (positionMs - stepMs).coerceAtLeast(0L)
        LiveTapSeekDirection.FORWARD -> {
            val duration = safeDurationMs
            if (duration == null) {
                if (stepMs > Long.MAX_VALUE - positionMs) Long.MAX_VALUE else positionMs + stepMs
            } else {
                val remainingMs = duration - positionMs
                if (stepMs >= remainingMs) duration else positionMs + stepMs
            }
        }
    }
}

fun liveTapSeekTargetMs(
    currentPositionMs: Long,
    edgeMs: Long,
    pendingTargetMs: Long?,
    direction: LiveTapSeekDirection,
    stepMs: Long = LIVE_TAP_SEEK_STEP_MS,
): LiveTapSeekTarget {
    val safeEdgeMs = edgeMs.coerceAtLeast(0L)
    val baseMs = (pendingTargetMs ?: currentPositionMs).coerceIn(0L, safeEdgeMs)
    val safeStepMs = stepMs.coerceAtLeast(0L)
    val deltaMs = if (direction == LiveTapSeekDirection.BACKWARD) -safeStepMs else safeStepMs
    val targetMs = (baseMs + deltaMs).coerceIn(0L, safeEdgeMs)
    return LiveTapSeekTarget(
        positionMs = targetMs,
        atLiveEdge = direction == LiveTapSeekDirection.FORWARD && targetMs == safeEdgeMs,
        effectiveDeltaMs = targetMs - currentPositionMs.coerceIn(0L, safeEdgeMs),
    )
}

class LiveTapSeekAccumulator {
    private var pendingTarget: LiveTapSeekTarget? = null
    private var burstOriginMs: Long? = null

    fun addTap(
        currentPositionMs: Long,
        edgeMs: Long,
        direction: LiveTapSeekDirection,
        stepMs: Long = LIVE_TAP_SEEK_STEP_MS,
    ): LiveTapSeekTarget {
        val safeEdgeMs = edgeMs.coerceAtLeast(0L)
        val target = liveTapSeekTargetMs(
            currentPositionMs = currentPositionMs,
            edgeMs = safeEdgeMs,
            pendingTargetMs = pendingTarget?.let { target ->
                if (target.atLiveEdge) safeEdgeMs else target.positionMs
            },
            direction = direction,
            stepMs = stepMs,
        ).let { target ->
            val originMs = burstOriginMs ?: currentPositionMs.coerceIn(0L, safeEdgeMs).also {
                burstOriginMs = it
            }
            target.copy(effectiveDeltaMs = target.positionMs - originMs)
        }
        pendingTarget = target
        return target
    }

    fun takePendingTarget(): LiveTapSeekTarget? = pendingTarget.also {
        pendingTarget = null
        burstOriginMs = null
    }

    fun clear() {
        pendingTarget = null
        burstOriginMs = null
    }

    fun hasPendingTarget(): Boolean = pendingTarget != null
}

fun liveTapSeekFeedbackDirection(
    target: LiveTapSeekTarget,
    latestDirection: LiveTapSeekDirection,
): LiveTapSeekDirection = if (target.atLiveEdge) {
    LiveTapSeekDirection.FORWARD
} else if (target.effectiveDeltaMs < 0L) {
    LiveTapSeekDirection.BACKWARD
} else if (target.effectiveDeltaMs > 0L) {
    LiveTapSeekDirection.FORWARD
} else {
    latestDirection
}

data class LiveRewindVod(
    val id: String,
    val reportedDurationMs: Long,
    val sampledAtElapsedRealtimeMs: Long,
    val createdAt: String,
    val animatedPreviewUrl: String?,
) {
    fun predictedDurationMs(nowMs: Long = SystemClock.elapsedRealtime()): Long =
        (reportedDurationMs + (nowMs - sampledAtElapsedRealtimeMs).coerceAtLeast(0L))
            .coerceAtLeast(0L)

    // The scrubber rounds its edge to ten-second steps. The delay readout must not.
    fun liveOffsetMs(positionMs: Long, nowMs: Long): Long = predictedDurationMs(nowMs) - positionMs
}

data class LiveRewindVodCandidate(
    val id: String,
    val createdAtMs: Long,
    val durationMs: Long,
    val createdAt: String,
    val animatedPreviewUrl: String?,
)

fun predictedLiveEdgeMs(
    reportedDurationMs: Long,
    sampledAtElapsedRealtimeMs: Long,
    nowElapsedRealtimeMs: Long,
): Long = (reportedDurationMs + (nowElapsedRealtimeMs - sampledAtElapsedRealtimeMs).coerceAtLeast(0L))
    .coerceAtLeast(0L)

fun shouldReturnToLive(targetMs: Long, edgeMs: Long): Boolean =
    (edgeMs - targetMs.coerceIn(0L, edgeMs)) <= LIVE_EDGE_THRESHOLD_MS

fun shouldReturnToLiveAfterLiveTap(target: LiveTapSeekTarget, edgeMs: Long): Boolean =
    target.atLiveEdge ||
        (target.effectiveDeltaMs >= 0L && shouldReturnToLive(target.positionMs, edgeMs))

fun isLiveRewindGenerationCurrent(requestGeneration: Long, currentGeneration: Long): Boolean =
    requestGeneration == currentGeneration

fun hasLiveStreamSessionChanged(
    oldId: String?,
    oldCreatedAt: String?,
    newId: String?,
    newCreatedAt: String?,
): Boolean =
    (oldId != null && newId != null && oldId != newId) ||
        (oldCreatedAt != null && newCreatedAt != null && oldCreatedAt != newCreatedAt)

fun isSameLiveStreamSession(
    expectedId: String?,
    expectedCreatedAt: String?,
    actualId: String?,
    actualCreatedAt: String?,
): Boolean =
    (expectedId == null || actualId == expectedId) &&
        (expectedCreatedAt == null || actualCreatedAt == expectedCreatedAt)

fun isLiveRewindSourceActiveOrSwitching(
    mode: LivePlaybackMode,
    physicalSourceSwitching: Boolean,
): Boolean = mode is LivePlaybackMode.Rewound || physicalSourceSwitching

fun canUseLiveSource(
    playbackType: String?,
    liveRewindActive: Boolean,
    liveRewindTransitioning: Boolean,
): Boolean = playbackType == PlaybackContract.STREAM &&
    !liveRewindActive &&
    !liveRewindTransitioning

fun canUseLiveClipSource(
    playbackType: String?,
    liveRewindActive: Boolean,
    liveRewindTransitioning: Boolean,
): Boolean = canUseLiveSource(playbackType, liveRewindActive, liveRewindTransitioning)

fun isCurrentLiveClipSource(expectedMediaId: String?, actualMediaId: String?): Boolean =
    expectedMediaId != null && expectedMediaId == actualMediaId

internal fun <T> restorePreviousLiveRewindSource(
    previousSource: T,
    restore: (T) -> Boolean,
    onRestoreFailure: () -> Unit,
): Boolean {
    val restored = restore(previousSource)
    if (!restored) onRestoreFailure()
    return restored
}

fun shouldMarkLiveStreamOffline(
    statusKnown: Boolean,
    streamWasLive: Boolean,
    streamPresent: Boolean,
): Boolean = statusKnown && streamWasLive && !streamPresent

enum class LiveRewindSourceTransition {
    NONE,
    TO_VOD,
    TO_LIVE,
}

data class LiveRewindSession(
    val id: String?,
    val createdAt: String?,
)

data class LiveRewindLiveTransitionResult(
    val state: LiveRewindSourceState,
    val shouldDiscoverRecordingVod: Boolean,
)

data class LiveRewindSourceState(
    val mode: LivePlaybackMode = LivePlaybackMode.Live,
    val transition: LiveRewindSourceTransition = LiveRewindSourceTransition.NONE,
    val vod: LiveRewindVod? = null,
    val offline: Boolean = false,
    val frozenEdgeMs: Long? = null,
    val committedSession: LiveRewindSession? = null,
    val pendingSession: LiveRewindSession? = null,
) {
    fun beginDiscovery(): LiveRewindSourceState = copy(transition = LiveRewindSourceTransition.NONE)

    fun requestVod(vod: LiveRewindVod): LiveRewindSourceState = copy(
        transition = LiveRewindSourceTransition.TO_VOD,
        vod = vod,
        offline = false,
    )

    fun completeVod(): LiveRewindSourceState = copy(
        mode = LivePlaybackMode.Rewound(requireNotNull(vod).id),
        transition = LiveRewindSourceTransition.NONE,
    )

    fun requestLive(): LiveRewindSourceState = copy(transition = LiveRewindSourceTransition.TO_LIVE)

    fun observeSession(session: LiveRewindSession): LiveRewindSourceState = if (mode is LivePlaybackMode.Rewound) {
        copy(
            pendingSession = session,
            transition = LiveRewindSourceTransition.TO_LIVE,
            offline = false,
        )
    } else {
        copy(
            mode = LivePlaybackMode.Live,
            committedSession = session,
            pendingSession = null,
            transition = LiveRewindSourceTransition.NONE,
            vod = null,
            offline = false,
            frozenEdgeMs = null,
        )
    }

    fun observeNewSessionWhileRewound(
        session: LiveRewindSession,
        frozenEdgeMs: Long,
    ): LiveRewindSourceState = observeSession(session).let { state ->
        if (mode is LivePlaybackMode.Rewound) {
            state.copy(frozenEdgeMs = this.frozenEdgeMs ?: frozenEdgeMs)
        } else {
            state
        }
    }

    fun recoverSession(session: LiveRewindSession): LiveRewindSourceState {
        if (!offline) return this
        pendingSession?.let { pending ->
            if (isSameLiveStreamSession(
                    expectedId = pending.id,
                    expectedCreatedAt = pending.createdAt,
                    actualId = session.id,
                    actualCreatedAt = session.createdAt,
                )
            ) return copy(offline = false)
            return this
        }
        val committed = committedSession ?: return this
        if (!isSameLiveStreamSession(
                expectedId = committed.id,
                expectedCreatedAt = committed.createdAt,
                actualId = session.id,
                actualCreatedAt = session.createdAt,
            )
        ) return this
        return copy(offline = false, frozenEdgeMs = null)
    }

    fun completeLive(): LiveRewindSourceState = copy(
        mode = LivePlaybackMode.Live,
        transition = LiveRewindSourceTransition.NONE,
        vod = null,
        offline = false,
        frozenEdgeMs = null,
    )

    fun completeLiveTransition(): LiveRewindLiveTransitionResult {
        val pending = pendingSession
        val sessionChanged = pending != null
        return LiveRewindLiveTransitionResult(
            state = copy(
                mode = LivePlaybackMode.Live,
                committedSession = pending ?: committedSession,
                pendingSession = null,
                transition = LiveRewindSourceTransition.NONE,
                vod = if (sessionChanged) null else vod,
                offline = if (sessionChanged) false else offline,
                frozenEdgeMs = if (sessionChanged) null else frozenEdgeMs,
            ),
            shouldDiscoverRecordingVod = sessionChanged,
        )
    }

    fun liveTransitionFailed(): LiveRewindSourceState = copy(transition = LiveRewindSourceTransition.NONE)

    fun streamEnded(edgeMs: Long): LiveRewindSourceState = copy(
        offline = true,
        frozenEdgeMs = frozenEdgeMs ?: edgeMs,
    )

    fun canGoLive(): Boolean = !offline
}

/**
 * A recording VOD exposes the live edge in ten-second chunks while it is
 * still being written. Do not display or seek into the incomplete tail.
 * Once the stream has ended, keep its exact frozen endpoint because the final
 * recording may be shorter than the last ten-second chunk.
 */
fun freezeLiveEdge(predictedEdgeMs: Long, frozenEdgeMs: Long?): Long =
    frozenEdgeMs?.coerceAtLeast(0L)
        ?: (predictedEdgeMs.coerceAtLeast(0L) / LIVE_REWIND_DURATION_QUANTUM_MS) *
        LIVE_REWIND_DURATION_QUANTUM_MS

fun selectCurrentRecordingVod(
    candidates: List<LiveRewindVodCandidate>,
    streamStartMs: Long,
    nowWallClockMs: Long,
): LiveRewindVodCandidate? {
    val streamAgeMs = (nowWallClockMs - streamStartMs).coerceAtLeast(0L)
    val durationToleranceMs = max(120_000L, streamAgeMs / 10L)
    return candidates
        .asSequence()
        .filter { candidate ->
            abs(candidate.createdAtMs - streamStartMs) <= LIVE_REWIND_MAX_CREATED_AT_DELTA_MS &&
                abs(candidate.durationMs - streamAgeMs) <= durationToleranceMs
        }
        .minWithOrNull(
            compareBy<LiveRewindVodCandidate> {
                abs(it.createdAtMs - streamStartMs)
            }.thenByDescending { it.createdAtMs },
        )
}

sealed class LivePlaybackMode {
    data object Live : LivePlaybackMode()
    data class Rewound(val vodId: String) : LivePlaybackMode()
}

fun liveRewindTimelinePositionMs(
    mode: LivePlaybackMode,
    edgeMs: Long,
    playerPositionMs: Long,
    scrubPositionMs: Long?,
    playbackRequested: Boolean = true,
    pausedLivePositionMs: Long? = null,
): Long = (scrubPositionMs ?: if (mode is LivePlaybackMode.Live && playbackRequested) {
    edgeMs
} else if (mode is LivePlaybackMode.Live) {
    pausedLivePositionMs ?: playerPositionMs
} else {
    playerPositionMs
})
    .coerceIn(0L, edgeMs)

fun liveRewindPausedPositionMs(
    mode: LivePlaybackMode,
    edgeMs: Long,
    playbackRequested: Boolean,
    existingPositionMs: Long?,
): Long? = if (mode is LivePlaybackMode.Live && !playbackRequested) {
    (existingPositionMs ?: edgeMs).coerceIn(0L, edgeMs)
} else {
    null
}

fun shouldSeekToLiveAfterPausedLive(
    mode: LivePlaybackMode,
    playbackRequested: Boolean,
    pausedLivePositionMs: Long?,
): Boolean = mode is LivePlaybackMode.Live && playbackRequested && pausedLivePositionMs != null

fun shouldSeekToLiveAfterLiveTarget(
    mode: LivePlaybackMode,
    returnToLive: Boolean,
): Boolean = returnToLive && mode is LivePlaybackMode.Live

/** Twitch's checked-in schema has no recording-state field on Video. */
suspend fun GraphQLRepository.findCurrentRecordingVod(
    networkLibrary: String?,
    headers: Map<String, String>,
    channelId: String?,
    channelLogin: String?,
    streamCreatedAt: String?,
): LiveRewindVod? {
    val streamStartMs = streamCreatedAt
        ?.let { Instant.parseOrNull(it)?.toEpochMilliseconds() }
        ?.takeIf { it > 0L }
        ?: return null

    return loadRecordingCandidates(networkLibrary, headers, channelId, channelLogin).currentRecording(streamStartMs)
}

internal suspend fun GraphQLRepository.loadRecordingCandidates(
    networkLibrary: String?,
    headers: Map<String, String>,
    channelId: String?,
    channelLogin: String?,
): List<LiveRewindVodCandidate> {
    val response = loadQueryUserVideos(
        networkLibrary = networkLibrary,
        headers = headers,
        id = channelId,
        login = channelLogin.takeIf { channelId.isNullOrBlank() },
        sort = VideoSort.TIME,
        types = listOf(BroadcastType.ARCHIVE),
        first = 5,
        after = null,
    )

    return response.data?.user?.videos?.edges.orEmpty()
        .asSequence()
        .mapNotNull { edge ->
            val video = edge?.node ?: return@mapNotNull null
            val id = video.id ?: return@mapNotNull null
            val createdAt = video.createdAt?.toString() ?: return@mapNotNull null
            val createdAtMs = Instant.parseOrNull(createdAt)?.toEpochMilliseconds()
                ?.takeIf { it > 0L }
                ?: return@mapNotNull null
            val durationMs = video.lengthSeconds?.toLong()?.times(1000L)
                ?.takeIf { it > 0L }
                ?: return@mapNotNull null
            LiveRewindVodCandidate(
                id = id,
                createdAtMs = createdAtMs,
                durationMs = durationMs,
                createdAt = createdAt,
                animatedPreviewUrl = video.animatedPreviewURL,
            )
        }
        .toList()
}

internal fun List<LiveRewindVodCandidate>.currentRecording(streamStartMs: Long): LiveRewindVod? {
    val candidate = selectCurrentRecordingVod(
        candidates = this,
        streamStartMs = streamStartMs,
        nowWallClockMs = System.currentTimeMillis(),
    ) ?: return null
    return LiveRewindVod(
        id = candidate.id,
        reportedDurationMs = candidate.durationMs,
        sampledAtElapsedRealtimeMs = SystemClock.elapsedRealtime(),
        createdAt = candidate.createdAt,
        animatedPreviewUrl = candidate.animatedPreviewUrl,
    )
}
