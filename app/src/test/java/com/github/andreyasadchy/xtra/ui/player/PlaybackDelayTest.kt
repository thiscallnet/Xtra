package com.github.andreyasadchy.xtra.ui.player

import android.content.SharedPreferences
import android.content.SharedPreferences.OnSharedPreferenceChangeListener
import androidx.media3.common.util.UnstableApi
import com.github.andreyasadchy.xtra.util.C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

@UnstableApi
class PlaybackDelayTest {
    @Test
    fun freshRendererPairsShareOneListenerAndOneReadPerSetting() {
        val store = DelayPreferences()
        val players = List(500) { PlaybackDelay(store.preferences) }
        assertEquals(1, store.listeners.size)
        assertEquals(3, store.reads)
        assertNotSame(players.first().trackProvider, players.last().trackProvider)
        for (player in players) {
            assertEquals(0L, player.videoUs(0, 1f))
            assertFalse(player.audioEnabled())
        }
        store.notifyChange("unrelated")
        assertEquals(3, store.reads)

        store.values[C.PLAYER_VIDEO_DELAY_MS] = 180
        store.notifyChange(C.PLAYER_VIDEO_DELAY_MS)
        assertEquals(6, store.reads)
        store.values[C.PLAYER_AUDIO_DELAY_MS] = 300
        store.notifyChange(C.PLAYER_AUDIO_DELAY_MS)
        for (player in players) {
            assertEquals(180_000L, player.videoUs(0, 1f))
            assertTrue(player.audioEnabled())
            assertEquals(14_400, player.audioFrames(48_000, 1f))
        }
        assertEquals(9, store.reads)
    }

    @Test
    fun bluetoothOnlyAndClearUpdateExistingPlayersInTheirOwnStore() {
        val store = DelayPreferences()
        store.values[C.PLAYER_VIDEO_DELAY_MS] = 120
        val player = PlaybackDelay(store.preferences)
        val other = PlaybackDelay(DelayPreferences().preferences)
        assertEquals(120_000L, player.videoUs(0, 1f))
        assertEquals(0L, other.videoUs(0, 1f))
        store.values[C.PLAYER_VIDEO_DELAY_BLUETOOTH_ONLY] = true
        store.notifyChange(C.PLAYER_VIDEO_DELAY_BLUETOOTH_ONLY)
        assertEquals(0L, player.videoUs(0, 1f))
        store.values[C.PLAYER_VIDEO_DELAY_BLUETOOTH_ONLY] = false
        store.notifyChange(C.PLAYER_VIDEO_DELAY_BLUETOOTH_ONLY)
        assertEquals(120_000L, player.videoUs(0, 1f))
        store.values.clear()
        store.notifyChange(null)
        assertEquals(0L, player.videoUs(0, 1f))
        assertEquals(12, store.reads)
    }

    private class DelayPreferences {
        val listeners = mutableListOf<OnSharedPreferenceChangeListener>()
        val values = mutableMapOf<String, Any>()
        var reads = 0
        val preferences = Proxy.newProxyInstance(
            javaClass.classLoader, arrayOf(SharedPreferences::class.java),
        ) { proxy, method, args ->
            when (method.name) {
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args[0]
                "registerOnSharedPreferenceChangeListener" -> listeners.add(args[0] as OnSharedPreferenceChangeListener)
                "getInt", "getBoolean" -> {
                    reads++
                    values[args[0] as String] ?: args[1]
                }
                else -> error("Unexpected call: $method")
            }
        } as SharedPreferences

        fun notifyChange(key: String?) {
            listeners.forEach { it.onSharedPreferenceChanged(preferences, key) }
        }
    }
}
