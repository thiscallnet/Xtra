package com.github.andreyasadchy.xtra.ui.chat.v2

import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.model.ui.ChannelPointReward
import com.github.andreyasadchy.xtra.model.ui.ChannelPointRewardInput
import com.github.andreyasadchy.xtra.model.ui.WatchStreak
import com.github.andreyasadchy.xtra.ui.chat.ChatFragment
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessage
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessageId
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessageKind
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatSegment
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatUser
import com.github.andreyasadchy.xtra.ui.chat.v2.ui.ChatV2RendererController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatSwipeComposerTest {
    @Test
    fun swipesPreserveRewardAndStreakDraftsUntilExplicitCancel() {
        ActivityScenario.launch(ChatEventFixtureActivity::class.java).use { scenario ->
            val chat = ChatFragment.newInstance(null, null, null, null, sharedSessionOnly = true)
            scenario.onActivity { activity ->
                val container = FrameLayout(activity).apply { id = View.generateViewId() }
                activity.setContentView(container)
                activity.supportFragmentManager.beginTransaction().add(container.id, chat).commitNow()
            }
            // Supply a local timeline and simulate messaging capability without an account or a send.
            fun field(name: String) = ChatFragment::class.java.getDeclaredField(name).apply { isAccessible = true }
            val message = ChatMessage(
                ChatMessageId("test"), "", 1L, ChatUser("1", "river", "River", null),
                emptyList(), listOf(ChatSegment.Text("Next game?")), kind = ChatMessageKind.CHAT,
            )
            runBlocking(Dispatchers.Main) {
                val renderer = field("chatV2Renderer").get(chat) as ChatV2RendererController
                renderer.replaceExternalMessages(listOf(message))
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity {
                val root = chat.requireView()
                val input = root.findViewById<EditText>(R.id.editText)
                val overlay = root.findViewById<View>(R.id.channelPointRewardOverlay)
                val title = root.findViewById<TextView>(R.id.channelPointRewardTitle)
                val preview = root.findViewById<View>(R.id.replyView)
                val list = root.findViewById<RecyclerView>(R.id.recyclerView)
                val row = checkNotNull(list.findViewHolderForAdapterPosition(0)).itemView
                fun swipe() {
                    field("messagingEnabled").setBoolean(chat, true)
                    val now = SystemClock.uptimeMillis()
                    val distance = 72f * root.resources.displayMetrics.density
                    for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP)) {
                        val x = if (action == MotionEvent.ACTION_DOWN) 0f else distance
                        val event = MotionEvent.obtain(now, now, action, x, 0f, 0)
                        try {
                            row.dispatchTouchEvent(event)
                        } finally {
                            event.recycle()
                        }
                    }
                }
                fun checkDraft(draft: String) {
                    val originalTitle = title.text.toString()
                    input.setText(draft)
                    swipe()
                    assertTrue(overlay.isShown)
                    assertEquals(originalTitle, title.text.toString())
                    assertEquals(draft, input.text.toString())
                    assertFalse(preview.isShown)
                    root.findViewById<View>(R.id.channelPointRewardCancel).performClick()
                    assertEquals("original", input.text.toString())
                }
                input.setText("original")
                chat.startChannelPointReward(ChannelPointReward("test", "Song", 10, inputType = ChannelPointRewardInput.TEXT))
                checkDraft("Song request")
                chat.startWatchStreakShare(WatchStreak(5))
                checkDraft("Five streams")
                // Positive control: the same swipe works once the overlay is closed.
                root.findViewById<View>(R.id.messageView).visibility = View.VISIBLE
                swipe()
                assertTrue(preview.isShown)
                assertEquals("original", input.text.toString())
            }
        }
    }
}
