package com.github.andreyasadchy.xtra.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackSpeedOptionsTest {
    @Test
    fun missingPreferencesKeepTheElevenDefaults() {
        val expected = listOf("0.25", "0.5", "0.75", "1.0", "1.25", "1.5", "1.75", "2.0", "3.0", "4.0", "8.0")
        assertEquals(expected, playbackSpeedLabels(null))
        assertEquals(expected, speedOptionItems(null).filter { it.enabled }.map { it.key })
    }

    @Test
    fun recoveryEnablesOnlyNormalSpeedWithoutReorderingOrDroppingHiddenItems() {
        assertEquals("2.7:0,1.0:1,0.5:0", serializeSpeedOptions(speedOptionItems("2.7:0,1:false,0.5:0")))
        assertEquals("2.7:0,1.0:1", serializeSpeedOptions(speedOptionItems("2.7:0")))
        assertEquals("1.0:1", serializeSpeedOptions(speedOptionItems("bad,0,-1,NaN,17")))
        assertEquals(listOf("1.0"), playbackSpeedLabels(""))
        assertEquals(listOf("1.0"), playbackSpeedLabels(" \n0\nNaN\nInfinity\n17"))
    }

    @Test
    fun validCustomSpeedsDoNotRequireNormalSpeed() {
        val items = speedOptionItems("3:true,1.0:0,1.375,3.0:1,16:1")
        assertEquals("3.0:1,1.0:0,1.375:1,16.0:1", serializeSpeedOptions(items))
        assertEquals(listOf("3.0", "1.375", "16.0"), playbackSpeedLabels("3\n\nbad\n1.375\n16"))
    }

    @Test
    fun currentSpeedMatchesMedia3PrecisionWithoutChangingLegacyLabels() {
        val speeds = playbackSpeedLabels("0.75\n1.3333333333333333")
        val current = (4.0 / 3.0).toFloat()
        assertEquals(1, speeds.indexOfPlaybackSpeed(current))
        assertEquals("1.3333333333333333", speeds[1])
        assertEquals(-1, speeds.indexOfPlaybackSpeed(1f))
        assertEquals(2, (speeds + current.toString()).indexOfPlaybackSpeed(current))
    }

    @Test
    fun acceptsDecimalCommaButRejectsUnplayableSpeeds() {
        assertEquals(1.375, parsePlaybackSpeed("1,375")!!, 0.0)
        for (invalid in listOf("", "0", "1e-100", "-1", "16.000001", "NaN", "Infinity", "1,5.0")) {
            assertNull(invalid, parsePlaybackSpeed(invalid))
        }
    }
}
