package com.github.andreyasadchy.xtra.ui.player

import android.media.AudioDeviceInfo
import com.github.andreyasadchy.xtra.ui.settings.linkedDelayDelta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoDelayTest {
    @Test
    fun bluetoothOnlyFollowsTheOutputAndExcludesWiredAndLocalPlayback() {
        val delay = PlaybackDelaySettings(180, true)
        for (type in listOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_HEARING_AID, AudioDeviceInfo.TYPE_BLE_BROADCAST)) {
            assertTrue(delay.appliesTo(type))
        }
        for (type in listOf(null, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES)) {
            assertFalse(delay.appliesTo(type))
            assertTrue(delay.copy(bluetoothOnly = false).appliesTo(type))
        }
    }

    @Test
    fun linkingPreservesDifferenceEvenAtEitherLimit() {
        assertEquals(120, linkedDelayDelta(200, 400, 320))
        assertEquals(-200, linkedDelayDelta(400, 200, 0))
        assertEquals(600, linkedDelayDelta(200, 400, 1000))
        assertEquals(0, linkedDelayDelta(500, 0, 0))
    }

    @Test
    fun audioAndVideoCanHaveDifferentDelays() {
        val settings = PlaybackDelaySettings(180, false, 300)
        assertEquals(14_400, settings.audioFrames(48_000, 1f))
        assertEquals(28_800, settings.audioFrames(48_000, 2f))
        assertEquals(0, settings.copy(audioMs = -1).audioFrames(48_000, 1f))
        assertEquals(180_000L, settings.videoUs(1f))
    }

    @Test
    fun delayIsBoundedAndUsesWallTimeAcrossPlaybackSpeeds() {
        val delay = PlaybackDelaySettings(180, false)
        assertEquals(0L, delay.copy(videoMs = 0).videoUs(1f))
        assertEquals(0L, delay.copy(videoMs = -1).videoUs(1f))
        assertEquals(1_000_000L, delay.copy(videoMs = Int.MAX_VALUE).videoUs(1f))
        assertEquals(180_000L, delay.videoUs(1f))
        assertEquals(90_000L, delay.videoUs(.5f))
        assertEquals(360_000L, delay.videoUs(2f))
    }
}
