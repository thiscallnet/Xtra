package com.github.andreyasadchy.xtra.ui.player.hud

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.core.graphics.ColorUtils
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HudContrastTest {
    @Test
    fun edgeGradientsProtectControlsWithoutObscuringTheCenter() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val bitmap = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.WHITE)
            HudScrimView(instrumentation.targetContext).apply {
                layout(0, 0, bitmap.width, bitmap.height)
                draw(Canvas(bitmap))
            }
            // At 1 px/dp the replay labels are centered in the bottom 48px.
            val labelCenter = bitmap.height - HudDefaultLayout.TIMELINE_TOUCH_TARGET_HEIGHT.toInt() / 2
            for (y in listOf(24, labelCenter, labelCenter - 6)) {
                val contrast = ColorUtils.calculateContrast(Color.WHITE, bitmap.getPixel(160, y))
                assertTrue("edge y=$y contrast=$contrast", contrast >= 4.5)
            }
            assertTrue(Color.red(bitmap.getPixel(160, 90)) > 200)
        }
    }

    @Test
    fun movableLabelsStayReadableAwayFromTheEdgeGradients() {
        val backing = HudMetadataBackgroundDrawable(1f)
        for (height in listOf(14, 28, 84)) {
            val bitmap = Bitmap.createBitmap(160, height, Bitmap.Config.ARGB_8888)
            backing.setBounds(0, 0, bitmap.width, height)
            for (video in listOf(Color.BLACK, Color.WHITE)) {
                bitmap.eraseColor(video)
                backing.draw(Canvas(bitmap))
                for (x in listOf(8, 80, 151)) {
                    val background = bitmap.getPixel(x, height / 2)
                    val contrast = ColorUtils.calculateContrast(0xCCFFFFFF.toInt(), background)
                    assertTrue("height=$height x=$x contrast=$contrast", contrast >= 4.5)
                }
            }
        }
    }
}
