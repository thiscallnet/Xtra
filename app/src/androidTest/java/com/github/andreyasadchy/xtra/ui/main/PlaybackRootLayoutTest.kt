package com.github.andreyasadchy.xtra.ui.main

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.ui.chat.v2.ChatMessageTextViewTestActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class PlaybackRootLayoutTest {
    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun firstCommittedFrameRestoresCoveredFeed() {
        ActivityScenario.launch(ChatMessageTextViewTestActivity::class.java).use { scenario ->
            lateinit var root: PlaybackRootLayout
            lateinit var host: FrameLayout
            lateinit var feed: View
            lateinit var player: View
            scenario.onActivity { activity ->
                root = PlaybackRootLayout(activity)
                root.setBackgroundColor(Color.YELLOW)
                feed = View(activity).apply { id = R.id.navHostFragment }
                host = FrameLayout(activity).apply { id = R.id.playerContainer }
                player = View(activity).apply { id = R.id.playerBackground }
                root.addView(feed, -1, -1)
                root.addView(host, -1, -1)
                activity.root.addView(root, 160, 160)
            }

            fun frame(label: String, expected: Int, change: () -> Unit) {
                val done = CountDownLatch(1)
                val pixel = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
                var result = -1
                scenario.onActivity { activity ->
                    check(root.isHardwareAccelerated)
                    val decor = activity.window.decorView
                    val observer = decor.viewTreeObserver
                    // Hold subsequent traversals so an incidental redraw cannot repair a stale frame.
                    var drawn = false
                    val gate = ViewTreeObserver.OnPreDrawListener { !drawn }
                    val mark = ViewTreeObserver.OnDrawListener { drawn = true }
                    observer.addOnPreDrawListener(gate)
                    observer.addOnDrawListener(mark)
                    observer.registerFrameCommitCallback {
                        val xy = IntArray(2)
                        root.getLocationInWindow(xy)
                        val sample = Rect(40, 40, 41, 41).apply { offset(xy[0], xy[1]) }
                        PixelCopy.request(activity.window, sample, pixel, { status ->
                            result = status
                            observer.removeOnDrawListener(mark)
                            observer.removeOnPreDrawListener(gate)
                            done.countDown()
                        }, Handler(Looper.getMainLooper()))
                    }
                    change()
                    decor.invalidate()
                }
                assertTrue(label, done.await(10, TimeUnit.SECONDS))
                assertEquals(label, PixelCopy.SUCCESS, result)
                val actual = pixel.getPixel(0, 0)
                for (shift in listOf(0, 8, 16)) {
                    val delta = ((expected shr shift) and 255) - ((actual shr shift) and 255)
                    assertTrue("$label: ${actual.toUInt().toString(16)}", kotlin.math.abs(delta) <= 3)
                }
            }

            frame("feed", Color.RED) { feed.setBackgroundColor(Color.RED) }
            frame("covered", Color.BLUE) {
                player.setBackgroundColor(Color.BLUE)
                host.addView(player, -1, -1)
            }
            frame("hidden update", Color.BLUE) { feed.setBackgroundColor(Color.GREEN) }
            scenario.onActivity { assertEquals(0, root.background.alpha) }
            frame("property fade", Color.rgb(0, 128, 128)) { player.alpha = 0.5f }
            frame("opaque again", Color.BLUE) { player.alpha = 1f }
            frame("drag", Color.GREEN) { player.translationY = 80f }
            frame("maximize", Color.BLUE) { player.translationY = 0f }
            frame("minimize", Color.GREEN) { player.setBackgroundColor(Color.TRANSPARENT) }
            frame("replace", Color.MAGENTA) {
                host.removeAllViews()
                player = View(root.context).apply {
                    id = R.id.playerBackground
                    setBackgroundColor(Color.MAGENTA)
                }
                host.addView(player, -1, -1)
            }
            frame("reattach", Color.MAGENTA) {
                val parent = root.parent as FrameLayout
                parent.removeView(root)
                parent.addView(root, 160, 160)
            }
            frame("close", Color.GREEN) { host.removeAllViews() }
            frame("window fill", Color.YELLOW) { feed.visibility = View.GONE }
        }
    }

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
