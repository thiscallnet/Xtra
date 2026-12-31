package com.github.andreyasadchy.xtra.ui.player

import android.os.SystemClock
import android.util.Log
import android.view.View
import androidx.annotation.OptIn
import androidx.core.view.isVisible
import androidx.media3.common.C as Media3C
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import com.github.andreyasadchy.xtra.BuildConfig
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.PlayerLayoutBinding

@OptIn(UnstableApi::class)
internal class LiveBufferHealthDisplay(
    private val alternate: () -> Boolean,
) {
    private val liveBufferHealthTrend = LiveBufferHealthTrend()
    private var lastLiveBufferHealthDiagnosticMs = 0L
    private var hasEstablishedLiveBufferHealth = false
    private var renderedLiveBufferHealthReading: LiveBufferHealthTrend.Reading? = null
    private val liveBufferHealthWindow = Timeline.Window()

    fun update(
        currentPlayer: Player?,
        controls: PlayerLayoutBinding,
        live: Boolean,
        recording: LiveRewindVod?,
    ) {
        val nowMs = SystemClock.elapsedRealtime()
        val livePlayer = currentPlayer?.takeIf {
            live &&
                it.videoSize.width > 0 && it.videoSize.height > 0
        }
        val state = livePlayer?.playbackState
        // These endpoints are needed only for the live buffer HUD. MediaController extrapolates
        // position, so use the current window to keep its displayed live offset counting down.
        val positionMs = livePlayer?.currentPosition ?: 0L
        val bufferedPositionMs = livePlayer?.bufferedPosition?.takeIf { it >= 0L }
        val bufferMs = bufferedPositionMs?.let { (it - positionMs).coerceAtLeast(0L) }
        val currentOffsetMs = livePlayer?.let { playback ->
            // A rewound recording uses stream-relative positions, not a live Media3 window.
            if (recording != null) return@let recording.liveOffsetMs(positionMs, nowMs)
            val timeline = playback.currentTimeline
            val window = playback.currentMediaItemIndex.takeIf { it in 0 until timeline.windowCount }
                ?.let { timeline.getWindow(it, liveBufferHealthWindow) }
            if (window != null && window.windowStartTimeMs != Media3C.TIME_UNSET) {
                window.currentUnixTimeMs - window.windowStartTimeMs - positionMs
            } else playback.currentLiveOffset
        }?.takeIf { it >= 0L }
        if (state == Player.STATE_READY) {
            hasEstablishedLiveBufferHealth = bufferMs != null && currentOffsetMs != null
        }
        val reading = if (state == Player.STATE_READY ||
            (hasEstablishedLiveBufferHealth && state == Player.STATE_BUFFERING)
        ) {
            // The live edge keeps moving during a stall. A previous offset is no longer valid.
            liveBufferHealthTrend.update(bufferMs, currentOffsetMs, nowMs)
        } else {
            reset(controls)
            return
        }

        val healthView = controls.bufferHealthGroup
        val wasVisible = healthView.isVisible
        if (reading == null) {
            if (healthView.visibility != View.GONE) healthView.visibility = View.GONE
            renderedLiveBufferHealthReading = null
        } else {
            if (healthView.visibility != View.VISIBLE) healthView.visibility = View.VISIBLE
            if (BuildConfig.DEBUG && nowMs - lastLiveBufferHealthDiagnosticMs >= 1_000L) {
                lastLiveBufferHealthDiagnosticMs = nowMs
                Log.d("XtraBufferHealth", "alternate=${alternate()} " +
                    "positionMs=$positionMs bufferedPositionMs=$bufferedPositionMs " +
                    "bufferMs=$bufferMs cachedBufferMs=${currentPlayer?.totalBufferedDuration} " +
                    "offsetMs=$currentOffsetMs display=${reading.bufferSeconds}/${reading.liveOffsetSeconds}")
            }
            if (reading != renderedLiveBufferHealthReading) {
                renderedLiveBufferHealthReading = reading
                val trendSuffix = if (reading.isDecreasing) "↓" else ""
                healthView.text = "${reading.bufferSeconds}s$trendSuffix / ${reading.liveOffsetSeconds}s"
                val buffered = healthView.resources.getQuantityString(
                    R.plurals.player_buffered_seconds,
                    reading.bufferSeconds,
                    reading.bufferSeconds,
                )
                val trendDescription = if (reading.isDecreasing) {
                    healthView.context.getString(R.string.player_buffer_decreasing)
                } else {
                    ""
                }
                val behindLive = healthView.resources.getQuantityString(
                    R.plurals.player_live_behind_seconds,
                    reading.liveOffsetSeconds,
                    reading.liveOffsetSeconds,
                )
                healthView.contentDescription = healthView.context.getString(
                    R.string.player_buffer_health_description,
                    buffered,
                    trendDescription,
                    behindLive,
                )
            }
        }
        if (healthView.isVisible != wasVisible) {
            controls.root.refreshAvailabilityIfChanged()
        }
    }

    fun reset(controls: PlayerLayoutBinding?) {
        hasEstablishedLiveBufferHealth = false
        liveBufferHealthTrend.reset()
        renderedLiveBufferHealthReading = null
        if (controls != null && controls.bufferHealthGroup.visibility != View.GONE) {
            controls.bufferHealthGroup.visibility = View.GONE
            controls.root.refreshAvailabilityIfChanged()
        }
    }

    fun invalidateReading() {
        renderedLiveBufferHealthReading = null
    }
}
