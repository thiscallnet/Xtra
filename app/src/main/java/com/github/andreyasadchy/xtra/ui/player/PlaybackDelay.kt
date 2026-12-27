package com.github.andreyasadchy.xtra.ui.player

import android.content.SharedPreferences
import android.media.AudioDeviceInfo
import android.media.AudioTrack
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.DefaultAudioSink
import com.github.andreyasadchy.xtra.util.C
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.roundToLong

internal data class PlaybackDelaySettings(val videoMs: Int, val bluetoothOnly: Boolean, val audioMs: Int = 0) {
    fun appliesTo(type: Int?): Boolean = !bluetoothOnly || when (type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLE_SPEAKER,
        AudioDeviceInfo.TYPE_HEARING_AID,
        AudioDeviceInfo.TYPE_BLE_BROADCAST -> true
        else -> false
    }

    // Renderer positions are in media time. Bluetooth latency is in wall time.
    fun videoUs(speed: Float): Long = (videoMs.coerceIn(0, 1000) * 1000.0 * speed).roundToLong()
    fun audioFrames(sampleRate: Int, speed: Float): Int =
        (audioMs.coerceIn(0, 1000) * sampleRate.toDouble() * speed / 1000).roundToLong().toInt()
}

private class PlaybackDelayObserver private constructor(private val preferences: SharedPreferences) :
    SharedPreferences.OnSharedPreferenceChangeListener {
    @Volatile var settings: PlaybackDelaySettings
        private set

    init {
        synchronized(this) {
            preferences.registerOnSharedPreferenceChangeListener(this)
            settings = readSettings()
        }
    }

    private fun readSettings() = PlaybackDelaySettings(
        preferences.getInt(C.PLAYER_VIDEO_DELAY_MS, 0),
        preferences.getBoolean(C.PLAYER_VIDEO_DELAY_BLUETOOTH_ONLY, false),
        preferences.getInt(C.PLAYER_AUDIO_DELAY_MS, 0),
    )

    @Synchronized
    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences, key: String?) {
        if (key == null || key == C.PLAYER_VIDEO_DELAY_MS ||
            key == C.PLAYER_AUDIO_DELAY_MS || key == C.PLAYER_VIDEO_DELAY_BLUETOOTH_ONLY) {
            settings = readSettings()
        }
    }

    companion object {
        // The proxy preference adapter retains listeners strongly. Share only the
        // observer, and avoid keeping a store alive through the observer's back-reference.
        private val observers = WeakHashMap<SharedPreferences, WeakReference<PlaybackDelayObserver>>()

        @Synchronized
        fun forPreferences(preferences: SharedPreferences): PlaybackDelayObserver =
            observers[preferences]?.get() ?: PlaybackDelayObserver(preferences).also {
                observers[preferences] = WeakReference(it)
            }
    }
}

@UnstableApi
internal class PlaybackDelay(preferences: SharedPreferences) {
    private val observer = PlaybackDelayObserver.forPreferences(preferences)
    private val settings get() = observer.settings
    @Volatile private var output = WeakReference<AudioTrack>(null)

    // Keep the sink's own output provider. Replacing it would bypass the
    // PCM-only capabilities required by live caption capture.
    val trackProvider = DefaultAudioSink.AudioTrackProvider { config, attributes, session, context ->
        DefaultAudioSink.AudioTrackProvider.DEFAULT.getAudioTrack(config, attributes, session, context).also {
            output = WeakReference(it)
        }
    }

    // Only query Android for an active, Bluetooth-only correction. The actual
    // output can change without a headset connecting or disconnecting.
    private var nextRouteCheckUs = 0L
    private var routedType: Int? = null
    private var lastOutput: WeakReference<AudioTrack>? = null

    fun videoUs(elapsedRealtimeUs: Long, speed: Float): Long {
        val current = settings
        if (current.videoMs <= 0 || !enabled(current, elapsedRealtimeUs)) return 0L
        return current.videoUs(speed)
    }

    fun audioEnabled(): Boolean {
        val current = settings
        return current.audioMs > 0 &&
            (!current.bluetoothOnly || enabled(current, android.os.SystemClock.elapsedRealtime() * 1000))
    }

    fun audioFrames(sampleRate: Int, speed: Float) = settings.audioFrames(sampleRate, speed)

    private fun enabled(current: PlaybackDelaySettings, elapsedRealtimeUs: Long): Boolean {
        if (current.bluetoothOnly) {
            val track = output
            if (track !== lastOutput || elapsedRealtimeUs >= nextRouteCheckUs) {
                lastOutput = track
                routedType = track.get()?.routedDevice?.type
                nextRouteCheckUs = elapsedRealtimeUs + 500_000L
            }
        }
        return current.appliesTo(routedType)
    }
}
