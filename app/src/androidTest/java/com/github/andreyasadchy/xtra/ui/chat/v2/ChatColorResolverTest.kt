package com.github.andreyasadchy.xtra.ui.chat.v2

import android.graphics.Color
import androidx.core.graphics.ColorUtils
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatColorResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatColorResolverTest {
    @Test
    fun readableNamesMeetTextContrastOnPlainAndHighlightedRows() {
        val resolver = ChatColorResolver(readable = true)
        val light = Color.parseColor("#F8F5FC")
        val backgrounds = listOf(light, Color.parseColor("#19161F"), Color.parseColor("#766C81"), Color.GRAY)
        for (background in backgrounds) {
            for (raw in listOf("#FF3F9F", "#FF5213", "#00A452", "#727272", "#FFFFFF", null)) {
                val name = resolver.resolve(raw, "user", background)
                assertTrue("$raw on $background", ColorUtils.calculateContrast(name, background) >= 4.5)
            }
        }
        val original = Color.parseColor("#FF3F9F")
        assertEquals(original, ChatColorResolver(readable = false).resolve("#FF3F9F", "user", light))
        val before = FloatArray(3)
        val after = FloatArray(3)
        ColorUtils.colorToHSL(original, before)
        ColorUtils.colorToHSL(resolver.resolve("#FF3F9F", "user", light), after)
        assertEquals(before[0], after[0], 1f)
    }

    @Test
    fun midToneBackgroundUsesBlackDirectionWhenWhiteCannotMeetContrast() {
        val background = Color.rgb(0xA0, 0xA0, 0xA0)
        val original = Color.rgb(0x00, 0x80, 0x80)

        val resolved = ChatColorResolver(readable = true).resolve("#008080", "mid-tone", background)

        assertNotEquals(original, resolved)
        assertTrue(Color.red(resolved) <= 8)
        assertTrue(Color.green(resolved) < Color.green(original))
        assertTrue(Color.blue(resolved) < Color.blue(original))
        assertTrue(ColorUtils.calculateContrast(resolved, background) >= 4.5)
    }

    @Test
    fun whiteBackgroundDarkensAnUnreadableColor() {
        val background = Color.WHITE
        val original = Color.rgb(0xA0, 0xA0, 0xA0)

        val resolved = ChatColorResolver(readable = true).resolve("#A0A0A0", "white", background)

        assertNotEquals(original, resolved)
        assertTrue(ColorUtils.calculateContrast(resolved, background) >= 4.5)
    }

    @Test
    fun blackBackgroundKeepsAnAlreadyReadableColor() {
        val original = Color.rgb(0xFF, 0x00, 0x00)

        val resolved = ChatColorResolver(readable = true).resolve("#FF0000", "red", Color.BLACK)

        assertEquals(original, resolved)
    }
}
