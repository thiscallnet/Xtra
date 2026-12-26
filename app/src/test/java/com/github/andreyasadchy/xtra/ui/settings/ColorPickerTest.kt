package com.github.andreyasadchy.xtra.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ColorPickerTest {
    @Test
    fun wheelFollowsClockwiseHueAndClampsDragsToRim() {
        fun pick(x: Float, y: Float) = WheelSelection.fromTouch(x, y, radius = 100f, previousHue = 210f)
        assertEquals(WheelSelection(210f, 0f), pick(0f, 0f))
        assertEquals(WheelSelection(0f, 0.5f), pick(50f, 0f))
        assertEquals(WheelSelection(90f, 1f), pick(0f, 100f))
        assertEquals(WheelSelection(180f, 1f), pick(-120f, 0f))
        assertEquals(WheelSelection(270f, 0.25f), pick(0f, -25f))
        assertEquals(WheelSelection(315f, 1f), pick(100f, -100f))
    }

    @Test
    fun hexFormatsRoundTripIncludingTransparentBlackAndLeadingZeroes() {
        for (color in listOf(0, 0x00123456, 0x01000000, 0x1ABB86FC, 0x802080FF.toInt(), -1)) {
            assertEquals(color, parsePickerColor(formatColor(color, true), true))
        }
        assertEquals(0xFF00ABCD.toInt(), parsePickerColor(" 00abCd ", true))
        assertEquals("#00ABCD", formatColor(0xFF00ABCD.toInt(), false))
        assertEquals("#FF00ABCD", formatColor(0xFF00ABCD.toInt(), true))
    }

    @Test
    fun invalidColorsDoNotOverrideTheLastValidSelection() {
        for (invalid in listOf(null, "", "#123", "abcdef0", "#123456789", "#FFFFFFGG", "##ABCDEF")) {
            assertNull(parsePickerColor(invalid, true))
        }
        assertNull(parsePickerColor("#80AABBCC", false))
    }
}
