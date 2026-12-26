package com.github.andreyasadchy.xtra.ui.chat.v2

import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.databinding.FragmentChatBinding
import com.github.andreyasadchy.xtra.ui.chat.ChatFragment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ChatComposerLayoutTest {
    @Test
    fun expandingWhileSuggestionsChangeKeepsSendVisible() {
        ActivityScenario.launch(ChatEventFixtureActivity::class.java).use { scenario ->
            lateinit var chat: FragmentChatBinding
            val clipped = mutableListOf<String>()
            val tapped = CountDownLatch(1)
            scenario.onActivity { activity ->
                val density = activity.resources.displayMetrics.density
                val container = FrameLayout(activity).apply { id = View.generateViewId() }
                activity.setContentView(container, FrameLayout.LayoutParams((360 * density).toInt(), (240 * density).toInt()))
                val fragment = ChatFragment.newInstance(null, null, null, null, sharedSessionOnly = true)
                activity.supportFragmentManager.beginTransaction().add(container.id, fragment).commitNow()
                chat = FragmentChatBinding.bind(fragment.requireView())
                with(chat) {
                    messageView.isVisible = true
                    chatIdentity.isVisible = true
                    channelPoints.isVisible = true
                    channelPointsText.text = "12,345"
                    // This local listener is the only destination of the simulated tap.
                    send.setOnClickListener { tapped.countDown() }
                    editText.setText("Hi")
                }
            }
            fun awaitFrame() {
                val frame = CountDownLatch(1)
                scenario.onActivity {
                    chat.root.doOnPreDraw { frame.countDown() }
                    chat.root.invalidate()
                }
                assertTrue(frame.await(5, TimeUnit.SECONDS))
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            }
            awaitFrame()
            scenario.onActivity {
                with(chat) {
                    assertTrue(editText.width < messageView.width)
                    messageView.viewTreeObserver.addOnPreDrawListener {
                        val button = Rect()
                        val field = Rect()
                        send.getGlobalVisibleRect(button)
                        editText.getGlobalVisibleRect(field)
                        if (button.width() != send.width || button.height() != send.height || Rect.intersects(field, button)) {
                            clipped += "editor=$field send=$button expected ${send.width}x${send.height}"
                        }
                        true
                    }
                    editText.append(" everyone, can you see this message?")
                    recommendationStrip.isVisible = true
                }
            }
            awaitFrame()
            scenario.onActivity {
                with(chat) {
                    assertEquals(messageView.width, editText.width)
                    assertTrue(editText.bottom <= composerScroll.top)
                    recommendationStrip.isVisible = false
                    editText.text.delete(2, editText.length())
                }
            }
            awaitFrame()
            scenario.onActivity {
                assertEquals(chat.composerGap.width, chat.editText.width)
                // In a narrow split the action strip itself scrolls. Send must still receive a tap.
                chat.root.layoutParams = chat.root.layoutParams.apply {
                    width = (180 * chat.root.resources.displayMetrics.density).toInt()
                }
                chat.editText.append("\nThis draft wraps across several lines in a narrow chat.")
            }
            awaitFrame()
            scenario.onActivity {
                assertTrue(clipped.take(3).toString(), clipped.isEmpty())
                assertTrue(chat.editText.bottom <= chat.composerScroll.top)
                assertTrue(chat.composerActions.width > chat.messageView.width)
                val rect = Rect()
                chat.send.getDrawingRect(rect)
                chat.messageView.offsetDescendantRectToMyCoords(chat.send, rect)
                chat.send.isEnabled = true
                val now = SystemClock.uptimeMillis()
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val event = MotionEvent.obtain(now, now, action, rect.exactCenterX(), rect.exactCenterY(), 0)
                    try {
                        assertTrue(chat.messageView.dispatchTouchEvent(event))
                    } finally {
                        event.recycle()
                    }
                }
            }
            assertTrue(tapped.await(2, TimeUnit.SECONDS))
        }
    }
}
