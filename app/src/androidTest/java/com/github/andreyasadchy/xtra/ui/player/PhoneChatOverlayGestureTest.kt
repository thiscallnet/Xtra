package com.github.andreyasadchy.xtra.ui.player

import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneChatOverlayGestureTest {
    @Test
    fun clampedMovesSkipOnlyUnchangedAssignments() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val context = instrumentation.targetContext
            val parent = FrameLayout(context)
            val chat = object : View(context) {
                var assignments = 0

                override fun setLayoutParams(params: ViewGroup.LayoutParams) {
                    assignments++
                    super.setLayoutParams(params)
                }
            }
            val handle = View(context)
            val params = FrameLayout.LayoutParams(1200, 1200)
            parent.addView(chat, params)
            parent.layout(0, 0, 4000, 4000)
            chat.layout(0, 0, 1200, 1200)
            val controller = PhoneChatOverlayGestureController(context, chat, parent, handle, {})
            controller.setActive(true)
            var time = 0L
            fun touch(action: Int, coordinate: Float) {
                val event = MotionEvent.obtain(0L, time++, action, coordinate, coordinate, 0)
                try {
                    assertTrue(handle.dispatchTouchEvent(event))
                } finally {
                    event.recycle()
                }
            }

            try {
                touch(MotionEvent.ACTION_DOWN, 0f)
                chat.assignments = 0
                touch(MotionEvent.ACTION_MOVE, -1f)
                assertEquals(1, chat.assignments)
                repeat(120) { touch(MotionEvent.ACTION_MOVE, -2f - it) }
                assertEquals(1, chat.assignments)

                touch(MotionEvent.ACTION_MOVE, 500f)
                assertEquals(2, chat.assignments)
                assertEquals(500, params.leftMargin)
                assertEquals(500, params.topMargin)

                // A reconfiguration can change params without changing the last pointer position.
                params.gravity = Gravity.BOTTOM
                params.rightMargin = 4
                params.bottomMargin = 5
                touch(MotionEvent.ACTION_MOVE, 500f)
                assertEquals(3, chat.assignments)
                assertEquals(Gravity.TOP or Gravity.START, params.gravity)
                assertEquals(0, params.rightMargin)
                assertEquals(0, params.bottomMargin)

                chat.layoutDirection = View.LAYOUT_DIRECTION_RTL
                params.marginStart = 0
                touch(MotionEvent.ACTION_MOVE, 500f)
                assertEquals(4, chat.assignments)
            } finally {
                controller.detach()
            }
        }
    }
}
