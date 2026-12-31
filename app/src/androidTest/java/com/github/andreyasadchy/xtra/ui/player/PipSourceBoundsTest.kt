package com.github.andreyasadchy.xtra.ui.player

import android.graphics.Rect
import android.view.View
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.ui.chat.v2.ChatMessageTextViewTestActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PipSourceBoundsTest {
    @Test
    fun unchangedScrollKeepsTheLastPublishedRectAndMovingTheSourcePublishesAgain() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val root = FrameLayout(InstrumentationRegistry.getInstrumentation().targetContext)
            val player = View(root.context)
            root.addView(player)
            root.layout(0, 0, 800, 900)
            player.layout(10, 20, 310, 620)
            val scratch = Rect()
            val first = player.changedPipHint(true, null, scratch)
            assertEquals(Rect(10, 20, 310, 320), first)
            repeat(100) { assertNull(player.changedPipHint(true, first, scratch)) }
            player.layout(10, 30, 310, 630)
            assertEquals(Rect(10, 30, 310, 330), player.changedPipHint(true, first, scratch))
            assertEquals(Rect(10, 20, 310, 320), first)
            assertEquals(Rect(10, 30, 310, 630), player.changedPipHint(false, first, scratch))
            player.layout(0, 0, 0, 0)
            assertNull(player.changedPipHint(false, first, scratch))
        }
    }

    @Test
    fun detachAndCancellationStopWindowCallbacks() {
        ActivityScenario.launch(ChatMessageTextViewTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val root = activity.root
                val player = View(activity)
                var calls = 0
                val job = CoroutineScope(Dispatchers.Main.immediate).launch {
                    player.observePipBounds { calls++ }
                }
                try {
                    assertEquals(0, calls)
                    root.addView(player)
                    assertEquals(1, calls)
                    root.viewTreeObserver.dispatchOnGlobalLayout()
                    assertEquals(2, calls)
                    root.removeView(player)
                    root.viewTreeObserver.dispatchOnGlobalLayout()
                    assertEquals(2, calls)
                    root.addView(player)
                    assertEquals(3, calls)
                } finally {
                    job.cancel()
                }
                root.viewTreeObserver.dispatchOnGlobalLayout()
                assertEquals(3, calls)
            }
        }
    }
}
