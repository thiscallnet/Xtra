package com.github.andreyasadchy.xtra.util

import android.util.Log
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.LivePlaybackSpeedControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.common.util.Util
import androidx.media3.common.util.UnstableApi
import com.github.andreyasadchy.xtra.BuildConfig
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max

/** Changes live buffering only after playback demonstrates that the current policy is too aggressive. */
class AdaptiveLivePlaybackController(
    initialPolicy: LivePlaybackPolicy,
    @Volatile private var adaptiveEnabled: Boolean = initialPolicy.lowLatency,
    private var policySet: LivePlaybackPolicySet = LivePlaybackPolicies.forSettings(LivePlaybackSettings.defaults()),
) {
    enum class State { NORMAL, LOW_LATENCY, BUFFERED, RECOVERING }

    @Volatile internal var audioDelayActive = false

    private val policy = AtomicReference(initialPolicy)
    private var state = if (adaptiveEnabled && initialPolicy.lowLatency) State.LOW_LATENCY else State.NORMAL
    private var recentRebuffers = 0
    private var lastHandledRebufferRealtimeMs = Long.MIN_VALUE
    private var stableSinceRealtimeMs = Long.MIN_VALUE

    @Synchronized
    fun reset(
        initialPolicy: LivePlaybackPolicy,
        enabled: Boolean,
        policies: LivePlaybackPolicySet? = null,
    ) {
        if (policies != null) policySet = policies
        adaptiveEnabled = enabled
        state = if (enabled && initialPolicy.lowLatency) State.LOW_LATENCY else State.NORMAL
        recentRebuffers = 0
        lastHandledRebufferRealtimeMs = Long.MIN_VALUE
        stableSinceRealtimeMs = Long.MIN_VALUE
        policy.set(initialPolicy)
    }

    fun currentPolicy(): LivePlaybackPolicy = policy.get()

    @Synchronized
    fun onRebuffer(realtimeMs: Long): Boolean {
        if (!adaptiveEnabled || realtimeMs == lastHandledRebufferRealtimeMs) return false
        if (lastHandledRebufferRealtimeMs == Long.MIN_VALUE ||
            realtimeMs - lastHandledRebufferRealtimeMs > REBUFFER_WINDOW_MS
        ) {
            recentRebuffers = 0
        }
        recentRebuffers++
        lastHandledRebufferRealtimeMs = realtimeMs
        stableSinceRealtimeMs = Long.MIN_VALUE
        if (BuildConfig.DEBUG) {
            Log.d(TAG, "rebuffer state=$state count=$recentRebuffers realtimeMs=$realtimeMs")
        }
        val next = when {
            state == State.LOW_LATENCY -> State.BUFFERED
            state == State.BUFFERED && recentRebuffers >= 2 -> State.RECOVERING
            else -> state
        }
        return setState(next)
    }

    @Synchronized
    fun onStableSample(bufferedMs: Long, realtimeMs: Long): Boolean {
        if (!adaptiveEnabled || state == State.NORMAL) return false
        if (lastHandledRebufferRealtimeMs != Long.MIN_VALUE &&
            realtimeMs - lastHandledRebufferRealtimeMs < RECOVERY_COOLDOWN_MS
        ) return false
        if (bufferedMs < stableBufferFloorMs()) {
            stableSinceRealtimeMs = Long.MIN_VALUE
            return false
        }
        if (stableSinceRealtimeMs == Long.MIN_VALUE) stableSinceRealtimeMs = realtimeMs
        if (realtimeMs - stableSinceRealtimeMs < STABLE_PROMOTION_MS) return false
        return setState(
            when (state) {
                State.RECOVERING -> State.BUFFERED
                State.BUFFERED -> State.LOW_LATENCY
                else -> state
            },
        )
    }

    private fun stableBufferFloorMs(): Long = when (state) {
        State.RECOVERING -> 6_000L
        State.BUFFERED -> 4_000L
        else -> 1_000L
    }

    private fun setState(next: State): Boolean {
        if (state == next) return false
        val previous = state
        state = next
        stableSinceRealtimeMs = Long.MIN_VALUE
        policy.set(
            policySet.forAdaptiveState(next),
        )
        if (BuildConfig.DEBUG) {
            val nextPolicy = policy.get()
            Log.d(
                TAG,
                "state $previous -> $next targetMs=${nextPolicy.targetOffsetMs}",
            )
        }
        return true
    }

    companion object {
        private const val TAG = "AdaptiveLivePlayback"
        private const val REBUFFER_WINDOW_MS = 60_000L
        private const val RECOVERY_COOLDOWN_MS = 30_000L
        private const val STABLE_PROMOTION_MS = 90_000L
    }
}

/** One shared Media3 load control with per-player allocators and adaptive live thresholds. */
class AdaptiveLiveLoadControl(
    private val controller: AdaptiveLivePlaybackController,
    initialPolicy: LivePlaybackPolicy,
    private val onPolicyChanged: () -> Unit = {},
    private val nonLivePolicy: LivePlaybackPolicy = initialPolicy,
    private val delegate: LoadControl = initialPolicy.buffers.buildLoadControl(),
    private val hiddenAudioBufferLimitUs: () -> Long? = { null },
) : LoadControl {
    private val loadingByPlayer = ConcurrentHashMap<PlayerId, Boolean>()
    // ExoPlayer snapshots these values at construction. Leave preloads and multiview unchanged.
    internal var fastRewindEnabled = false
    @Volatile private var policyChangedListener: () -> Unit = onPolicyChanged

    fun setOnPolicyChangedListener(listener: () -> Unit) {
        policyChangedListener = listener
    }

    override fun onPrepared(playerId: PlayerId) {
        delegate.onPrepared(playerId)
        loadingByPlayer[playerId] = false
    }

    override fun onTracksSelected(
        parameters: LoadControl.Parameters,
        trackGroups: TrackGroupArray,
        trackSelections: Array<out ExoTrackSelection?>,
    ) {
        delegate.onTracksSelected(parameters, trackGroups, trackSelections)
    }

    override fun onStopped(playerId: PlayerId) {
        delegate.onStopped(playerId)
        loadingByPlayer.remove(playerId)
    }

    override fun onReleased(playerId: PlayerId) {
        delegate.onReleased(playerId)
        loadingByPlayer.remove(playerId)
    }

    override fun getAllocator(playerId: PlayerId): Allocator = delegate.getAllocator(playerId)

    override fun getBackBufferDurationUs(playerId: PlayerId): Long =
        // Allow a little headroom for the default 10-second skip and controller latency.
        if (fastRewindEnabled && playerId.name != PlayerId.PRELOAD.name) 12_000_000L
        else delegate.getBackBufferDurationUs(playerId)

    override fun retainBackBufferFromKeyframe(playerId: PlayerId): Boolean =
        (fastRewindEnabled && playerId.name != PlayerId.PRELOAD.name) || delegate.retainBackBufferFromKeyframe(playerId)

    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean {
        if (parameters.playerId.name == PlayerId.PRELOAD.name) {
            return delegate.shouldContinueLoading(parameters)
        }
        val isLive = parameters.targetLiveOffsetUs != C.TIME_UNSET
        if (handleRebuffer(parameters)) policyChangedListener()
        val policy = if (isLive) controller.currentPolicy() else nonLivePolicy
        val buffers = policy.buffers
        val hiddenLimit = if (isLive) hiddenAudioBufferLimitUs() else null
        if (hiddenLimit != null) {
            // A stalled player cannot drain the queue. Allow the muxed fallback until
            // the same speed-adjusted playout threshold used for startup is met.
            val shouldLoad = (parameters.bufferedDurationUs < hiddenLimit || !hasStartupBuffer(parameters, policy)) &&
                delegate.shouldContinueLoading(parameters)
            loadingByPlayer[parameters.playerId] = shouldLoad
            return shouldLoad
        }
        val minBufferUs = if (parameters.playbackSpeed > 1f) {
            Util.getMediaDurationForPlayoutDuration(
                buffers.minBufferMs * 1_000L,
                parameters.playbackSpeed,
            ).coerceAtMost(buffers.maxBufferMs * 1_000L)
        } else buffers.minBufferMs * 1_000L
        val maxBufferUs = buffers.maxBufferMs * 1_000L
        val currentlyLoading = loadingByPlayer[parameters.playerId] ?: false
        val nextLoading = when {
            parameters.bufferedDurationUs < max(500_000L, minBufferUs) -> true
            parameters.bufferedDurationUs >= maxBufferUs -> false
            else -> currentlyLoading
        }
        val delegateAllowsLoading = delegate.shouldContinueLoading(parameters)
        val shouldLoad = nextLoading && delegateAllowsLoading
        loadingByPlayer[parameters.playerId] = shouldLoad
        return shouldLoad
    }

    override fun shouldContinuePreloading(
        playerId: PlayerId,
        timeline: Timeline,
        mediaPeriodId: MediaPeriodId,
        bufferedDurationUs: Long,
    ): Boolean = loadingByPlayer.values.none { it }

    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean {
        if (parameters.playerId.name == PlayerId.PRELOAD.name) {
            return delegate.shouldStartPlayback(parameters)
        }
        if (handleRebuffer(parameters)) policyChangedListener()
        val policy = if (parameters.targetLiveOffsetUs != C.TIME_UNSET) controller.currentPolicy() else nonLivePolicy
        return hasStartupBuffer(parameters, policy)
    }

    private fun hasStartupBuffer(parameters: LoadControl.Parameters, policy: LivePlaybackPolicy): Boolean {
        val buffers = policy.buffers
        val requiredUs = if (parameters.rebuffering) {
            buffers.bufferForPlaybackAfterRebufferMs * 1_000L
        } else buffers.bufferForPlaybackMs * 1_000L
        val playoutDurationUs = Util.getPlayoutDurationForMediaDuration(
            parameters.bufferedDurationUs,
            parameters.playbackSpeed,
        )
        val startupThresholdUs = if (parameters.targetLiveOffsetUs != C.TIME_UNSET) {
            liveStartupThresholdUs(requiredUs, policy.targetOffsetMs)
        } else {
            requiredUs
        }
        return playoutDurationUs >= startupThresholdUs
    }

    private fun handleRebuffer(parameters: LoadControl.Parameters): Boolean =
        parameters.rebuffering &&
            parameters.targetLiveOffsetUs != C.TIME_UNSET &&
            parameters.lastRebufferRealtimeMs != C.TIME_UNSET &&
            controller.onRebuffer(parameters.lastRebufferRealtimeMs)
}

/** Keeps Media3's seek override separate from Xtra's adaptive target. */
@OptIn(UnstableApi::class)
class AdaptiveLivePlaybackSpeedControl(
    private val delegate: LivePlaybackSpeedControl,
    private val audioDelayActive: () -> Boolean = { false },
) : LivePlaybackSpeedControl {
    private val adaptiveTargetOffsetUs = AtomicLong(C.TIME_UNSET)
    private val media3OverrideOffsetUs = AtomicLong(C.TIME_UNSET)
    private val rebufferTargetAdaptationEnabled = AtomicBoolean(true)
    private val lastSpeedDiagnosticRealtimeMs = AtomicLong(C.TIME_UNSET)
    private var appliedAdaptiveTargetOffsetUs = C.TIME_UNSET

    fun setAdaptiveTargetLiveOffsetUs(offsetUs: Long) {
        adaptiveTargetOffsetUs.set(offsetUs)
    }

    fun setRebufferTargetAdaptationEnabled(enabled: Boolean) {
        rebufferTargetAdaptationEnabled.set(enabled)
    }

    override fun setLiveConfiguration(liveConfiguration: MediaItem.LiveConfiguration) {
        delegate.setLiveConfiguration(liveConfiguration)
        applyAdaptiveTargetIfAllowed()
        if (BuildConfig.DEBUG) {
            Log.d(
                TAG,
                "liveConfiguration targetMs=${liveConfiguration.targetOffsetMs} " +
                    "minOffsetMs=${liveConfiguration.minOffsetMs} maxOffsetMs=${liveConfiguration.maxOffsetMs} " +
                    "minSpeed=${liveConfiguration.minPlaybackSpeed} maxSpeed=${liveConfiguration.maxPlaybackSpeed}",
            )
        }
    }

    override fun setTargetLiveOffsetOverrideUs(liveOffsetUs: Long) {
        media3OverrideOffsetUs.set(liveOffsetUs)
        appliedAdaptiveTargetOffsetUs = C.TIME_UNSET
        delegate.setTargetLiveOffsetOverrideUs(liveOffsetUs)
        if (liveOffsetUs == C.TIME_UNSET) applyAdaptiveTargetIfAllowed()
    }

    override fun notifyRebuffer() {
        if (rebufferTargetAdaptationEnabled.get()) delegate.notifyRebuffer()
    }

    override fun getAdjustedPlaybackSpeed(liveOffsetUs: Long, bufferedDurationUs: Long): Float {
        applyAdaptiveTargetIfAllowed()
        // Each automatic speed adjustment starts a fresh audio clock checkpoint
        // and would insert the sync padding again. Manual speed is independent.
        val speed = if (audioDelayActive()) 1f else delegate.getAdjustedPlaybackSpeed(liveOffsetUs, bufferedDurationUs)
        if (BuildConfig.DEBUG) {
            val now = SystemClock.elapsedRealtime()
            val previous = lastSpeedDiagnosticRealtimeMs.get()
            if ((previous == C.TIME_UNSET || now - previous >= SPEED_DIAGNOSTIC_INTERVAL_MS) &&
                lastSpeedDiagnosticRealtimeMs.compareAndSet(previous, now)
            ) {
                Log.d(
                    TAG,
                    "speed=$speed liveOffsetMs=${liveOffsetUs / 1_000L} " +
                        "bufferedMs=${bufferedDurationUs / 1_000L} " +
                        "targetMs=${getTargetLiveOffsetUs().takeIf { it != C.TIME_UNSET }?.div(1_000L) ?: -1L}",
                )
            }
        }
        return speed
    }

    override fun getTargetLiveOffsetUs(): Long {
        applyAdaptiveTargetIfAllowed()
        val delegateTargetUs = delegate.getTargetLiveOffsetUs()
        if (delegateTargetUs != C.TIME_UNSET) return delegateTargetUs

        // Media3 clears its internal target when the media configuration fixes
        // playback speed at 1.0x. Keep exposing the selected offset so the load
        // controller can still apply the live buffering policy.
        return media3OverrideOffsetUs.get().takeIf { it != C.TIME_UNSET }
            ?: adaptiveTargetOffsetUs.get()
    }

    private fun applyAdaptiveTargetIfAllowed() {
        if (media3OverrideOffsetUs.get() != C.TIME_UNSET) return
        val targetUs = adaptiveTargetOffsetUs.get()
        if (targetUs != C.TIME_UNSET && targetUs != appliedAdaptiveTargetOffsetUs) {
            delegate.setTargetLiveOffsetOverrideUs(targetUs)
            appliedAdaptiveTargetOffsetUs = targetUs
            if (BuildConfig.DEBUG) {
                Log.d(TAG, "adaptiveTarget targetMs=${targetUs / 1_000L}")
            }
        }
    }

    private companion object {
        const val TAG = "AdaptiveLivePlayback"
        const val SPEED_DIAGNOSTIC_INTERVAL_MS = 1_000L
    }
}

internal fun liveStartupThresholdUs(requiredBufferUs: Long, policyTargetOffsetMs: Long): Long =
    minOf(requiredBufferUs, policyTargetOffsetMs * 1_000L / 2L)
