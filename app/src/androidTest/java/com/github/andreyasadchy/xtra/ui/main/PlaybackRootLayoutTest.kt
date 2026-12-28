package com.github.andreyasadchy.xtra.ui.main

import android.graphics.Color
import android.graphics.Rect
import android.view.View
import android.widget.FrameLayout
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.R
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackRootLayoutTest {
    @Test
    fun onlyACompleteOpaquePlayerCoversTheFeed() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val context = instrumentation.targetContext
            val root = PlaybackRootLayout(context)
            val host = FrameLayout(context).apply { id = R.id.playerContainer }
            val player = FrameLayout(context).apply { id = R.id.playerBackground }
            root.addView(host, -1, -1)
            host.addView(player, -1, -1)
            val size = View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY)
            root.measure(size, size)
            root.layout(0, 0, 200, 200)
            assertFalse(root.playerCoversWindow())
            player.setBackgroundColor(Color.BLACK)
            assertTrue(root.playerCoversWindow())
            player.translationY = 1f
            assertFalse(root.playerCoversWindow())
            player.translationY = 0f
            player.alpha = 0.9f
            assertFalse(root.playerCoversWindow())
            player.alpha = 1f
            host.clipBounds = Rect(0, 0, 100, 100)
            assertFalse(root.playerCoversWindow())
            host.clipBounds = null
            assertTrue(root.playerCoversWindow())
            player.setBackgroundColor(Color.TRANSPARENT)
            assertFalse(root.playerCoversWindow())
            host.removeAllViews()
            assertFalse(root.playerCoversWindow())
        }
    }
}
