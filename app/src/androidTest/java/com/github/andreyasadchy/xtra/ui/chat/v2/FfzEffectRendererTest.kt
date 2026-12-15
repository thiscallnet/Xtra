package com.github.andreyasadchy.xtra.ui.chat.v2

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.FfzEffects
import com.github.andreyasadchy.xtra.ui.chat.v2.ui.FfzEffectRenderer
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FfzEffectRendererTest {
    @Test
    fun mirrorAndColorAreLocalToOneOccurrenceOfASharedDrawable() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val source = Bitmap.createBitmap(2, 1, Bitmap.Config.ARGB_8888).apply {
            setPixel(0, 0, Color.RED)
            setPixel(1, 0, Color.BLUE)
        }
        val image = BitmapDrawable(context.resources, source).apply { setBounds(0, 0, 2, 1) }
        val output = Bitmap.createBitmap(6, 1, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        for (flags in listOf(FfzEffects.FLIP_X, FfzEffects.CURSED, 0)) {
            val save = canvas.save()
            FfzEffectRenderer.draw(canvas, image, flags, 2, 1, null)
            canvas.restoreToCount(save)
            canvas.translate(2f, 0f)
        }
        assertEquals(Color.BLUE, output.getPixel(0, 0))
        assertEquals(Color.RED, output.getPixel(1, 0))
        assertEquals(Color.BLACK, output.getPixel(2, 0))
        assertEquals(Color.RED, output.getPixel(4, 0))
        assertEquals(Color.BLUE, output.getPixel(5, 0))
    }
}
