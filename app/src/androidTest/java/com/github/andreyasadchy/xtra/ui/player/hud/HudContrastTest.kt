package com.github.andreyasadchy.xtra.ui.player.hud

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.View
import androidx.core.graphics.ColorUtils
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.ui.chat.v2.ChatMessageTextViewTestActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HudContrastTest {
    @Test
    fun timelineAndHandleShareTheHudColor() {
        ActivityScenario.launch(ChatMessageTextViewTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val hud = activity.layoutInflater.inflate(R.layout.player_layout, activity.root, false)
                val bar = hud.findViewById<HudTimeBar>(R.id.progressBar)
                val bitmap = Bitmap.createBitmap(320, 96, Bitmap.Config.ARGB_8888)
                bar.layout(0, 0, bitmap.width, bitmap.height)
                bar.setDuration(60_000)
                bar.setPosition(30_000)
                bar.draw(Canvas(bitmap))
                val played = activity.getColor(R.color.hud_timeline_played)
                assertEquals(played, bar.edgeMarkerColor())
                assertEquals(played, bitmap.getPixel(80, bitmap.height - 1))
                assertTrue(played != bitmap.getPixel(240, bitmap.height - 1))
            }
        }
    }

    @Test
    fun qualityBackingFadesAtTheEdgesAndProtectsWhiteText() {
        ActivityScenario.launch(ChatMessageTextViewTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val hud = activity.layoutInflater.inflate(R.layout.player_layout, activity.root, false)
                val quality = hud.findViewById<View>(R.id.quality)
                val width = quality.layoutParams.width
                val height = quality.layoutParams.height
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.WHITE)
                quality.background.setBounds(0, 0, width, height)
                quality.background.draw(Canvas(bitmap))
                val center = bitmap.getPixel(width / 2, height / 2)
                assertTrue(ColorUtils.calculateContrast(Color.WHITE, center) >= 4.5)
                assertTrue(Color.red(bitmap.getPixel(0, height / 2)) > Color.red(center) + 50)
            }
        }
    }

    @Test
    fun shadowFollowsTheIconWithoutPaintingTheWholeButton() {
        ActivityScenario.launch(ChatMessageTextViewTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val hud = activity.layoutInflater.inflate(R.layout.player_layout, activity.root, false)
                val button = hud.findViewById<HudImageButton>(R.id.playPause)
                val size = (56 * activity.resources.displayMetrics.density).toInt()
                val exact = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY)
                button.measure(exact, exact)
                button.layout(0, 0, size, size)
                val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                bitmap.eraseColor(Color.WHITE)
                button.draw(canvas)
                assertEquals(Color.WHITE, bitmap.getPixel(size / 10, size / 2))
                assertTrue((0 until size).any { Color.red(bitmap.getPixel(it, size / 2)) < 180 })

                button.setImageDrawable(ColorDrawable(Color.TRANSPARENT))
                bitmap.eraseColor(Color.WHITE)
                button.draw(canvas)
                assertTrue((0 until size).all { bitmap.getPixel(it, size / 2) == Color.WHITE })
            }
        }
    }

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
                if (video == Color.WHITE) {
                    val center = Color.red(bitmap.getPixel(80, height / 2))
                    assertTrue(Color.red(bitmap.getPixel(0, height / 2)) > center + 50)
                    assertTrue(Color.red(bitmap.getPixel(80, 0)) > center + 50)
                }
                val padding = if (height <= 28) 4 else 8
                for (x in listOf(padding, bitmap.width / 2, bitmap.width - padding - 1)) {
                    val background = bitmap.getPixel(x, height / 2)
                    val contrast = ColorUtils.calculateContrast(0xCCFFFFFF.toInt(), background)
                    assertTrue("height=$height x=$x contrast=$contrast", contrast >= 4.5)
                }
            }
        }
    }
}
