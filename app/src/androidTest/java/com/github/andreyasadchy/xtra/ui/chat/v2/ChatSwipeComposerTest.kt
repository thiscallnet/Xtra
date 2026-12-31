package com.github.andreyasadchy.xtra.ui.chat.v2

import android.os.SystemClock
import android.text.Spanned
import android.text.style.ClickableSpan
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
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
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetKey
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetSpec
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessage
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessageId
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessageKind
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatSegment
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatUser
import com.github.andreyasadchy.xtra.ui.chat.v2.ui.ChatMessageTextView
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
            val emote = ChatAssetSpec(ChatAssetKey("fixture-kappa"), 56, 56, 64)
            val message = ChatMessage(
                ChatMessageId("test"), "", 1L, ChatUser("1", "river", "River", 0xffed769c.toInt()),
                emptyList(), listOf(ChatSegment.Text("https://example.com ")) + List(20) {
                    listOf(
                        ChatSegment.Text("MIC MUTED "),
                        ChatSegment.Emote(emote, "Kappa", false),
                        ChatSegment.Text(" "),
                    )
                }.flatten(), kind = ChatMessageKind.CHAT,
            )
            runBlocking(Dispatchers.Main) {
                val renderer = field("chatV2Renderer").get(chat) as ChatV2RendererController
                renderer.replaceExternalMessages(listOf(message))
            }
            // The main queue can be idle while the renderer is still preparing the row.
            val deadline = SystemClock.uptimeMillis() + 5_000L
            var rowReady = false
            while (!rowReady && SystemClock.uptimeMillis() < deadline) {
                scenario.onActivity {
                    val list = chat.requireView().findViewById<RecyclerView>(R.id.recyclerView)
                    rowReady = list.findViewHolderForAdapterPosition(0)?.itemView?.isLaidOut == true
                }
                if (!rowReady) SystemClock.sleep(16)
            }
            assertTrue("The fixture chat row was never laid out", rowReady)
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
                val content = root.findViewById<ViewGroup>(R.id.replyContent)
                val quote = content.getChildAt(0) as ChatMessageTextView
                assertEquals((row as TextView).text.toString(), quote.text.toString())
                assertEquals(row.contentDescription, quote.contentDescription)
                fun links(view: TextView) = (view.text as Spanned).getSpans(0, view.length(), ClickableSpan::class.java)
                assertTrue(links(row).isNotEmpty())
                assertTrue(links(quote).isEmpty())
                // Constrain both dimensions so the quote also overflows on landscape devices.
                root.layoutParams = root.layoutParams.apply {
                    width = (320 * root.resources.displayMetrics.density).toInt()
                    height = (220 * root.resources.displayMetrics.density).toInt()
                }
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity {
                val root = chat.requireView()
                val preview = root.findViewById<View>(R.id.replyView)
                val input = root.findViewById<EditText>(R.id.editText)
                val content = root.findViewById<ViewGroup>(R.id.replyContent)
                val quote = content.getChildAt(0) as ChatMessageTextView
                assertTrue(quote.lineCount > 1)
                val offset = quote.text.indexOf("example.com")
                assertTrue(offset >= 0)
                val x = quote.totalPaddingLeft + quote.layout.getPrimaryHorizontal(offset)
                val y = quote.totalPaddingTop + quote.layout.getLineBaseline(quote.layout.getLineForOffset(offset)).toFloat()
                val down = SystemClock.uptimeMillis()
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val time = if (action == MotionEvent.ACTION_DOWN) down else down + 1500L
                    val event = MotionEvent.obtain(down, time, action, x, y, 0)
                    try {
                        assertFalse(quote.dispatchTouchEvent(event))
                    } finally {
                        event.recycle()
                    }
                }
                assertTrue(content.canScrollVertically(1))
                assertTrue(input.isShown)
                content.scrollTo(0, quote.height)
                assertTrue(content.canScrollVertically(-1))
                assertFalse(content.canScrollVertically(1))
                assertEquals(0, quote.layout.getEllipsisCount(quote.lineCount - 1))
                root.findViewById<View>(R.id.replyClose).performClick()
                assertFalse(preview.isShown)
                assertEquals(0, content.childCount)
                assertEquals("original", input.text.toString())
            }
        }
    }
}
