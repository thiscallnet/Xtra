package com.github.andreyasadchy.xtra.ui.tv

import android.content.Context
import android.view.KeyEvent
import android.view.View
import androidx.test.core.app.ActivityScenario
import com.github.andreyasadchy.xtra.ui.chat.v2.ChatMessageTextViewTestActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TvFocusGeometryTest {
    private class Control(context: Context) : View(context) {
        var reads = 0

        override fun getLocationOnScreen(outLocation: IntArray) {
            reads++
            super.getLocationOnScreen(outLocation)
        }
    }

    @Test
    fun linksAndRoutesFromOnePositionReadPerVisibleControl() {
        ActivityScenario.launch(ChatMessageTextViewTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val root = activity.root
                val spacing = (40 * root.resources.displayMetrics.density).toInt()
                val controls = List(12) { index ->
                    Control(activity).apply {
                        id = View.generateViewId()
                        isFocusableInTouchMode = true
                        root.addView(this, 20, 20)
                        val x = index % 4 * 60 + if (index / 4 == 1) 30 else 0
                        val y = index / 4 * spacing
                        layout(x, y, x + 20, y + 20)
                    }
                }
                controls[0].visibility = View.GONE
                controls[1].isEnabled = false
                assertSame(controls[2], TvFocusHelper.VisualFocus(root, controls).firstCandidate)
                controls[0].visibility = View.VISIBLE
                controls[1].isEnabled = true
                fun press(key: Int, action: Int = KeyEvent.ACTION_DOWN): View? {
                    controls.forEach { it.reads = 0 }
                    val focus = TvFocusHelper.VisualFocus(root, controls)
                    var moved: View? = null
                    assertTrue(focus.routeDirectionalFocus(KeyEvent(action, key), controls[4]) { moved = it })
                    controls.forEach { assertEquals(if (it.isShown) 1 else 0, it.reads) }
                    return moved
                }

                assertSame(controls[5], press(KeyEvent.KEYCODE_DPAD_RIGHT))
                assertEquals(controls[5].id, controls[4].nextFocusRightId)
                // Halfway between two controls, the leftmost wins the tie.
                assertEquals(controls[0].id, controls[4].nextFocusUpId)
                assertSame(controls[0], press(KeyEvent.KEYCODE_DPAD_UP))
                assertSame(controls[8], press(KeyEvent.KEYCODE_DPAD_DOWN))
                assertSame(null, press(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.ACTION_UP))
                assertTrue(controls[8].hasFocus())

                controls[4].translationX = 12f
                assertSame(controls[1], press(KeyEvent.KEYCODE_DPAD_UP))
                controls[1].visibility = View.GONE
                assertSame(controls[0], press(KeyEvent.KEYCODE_DPAD_UP))
            }
        }
    }
}
