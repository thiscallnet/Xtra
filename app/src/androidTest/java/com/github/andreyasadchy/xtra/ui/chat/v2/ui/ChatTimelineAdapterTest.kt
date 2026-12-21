package com.github.andreyasadchy.xtra.ui.chat.v2.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.View
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.ui.chat.ChatStripes
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatRowBackground
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.ChatAssetLoader
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.ChatAssetRepository
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessageId
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatPiece
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatRowUiModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4

@RunWith(AndroidJUnit4::class)
class ChatTimelineAdapterTest {
    @Test
    fun styleChangesNotifyOnceAndIgnoreRepeats() = withAdapter { adapter ->
        adapter.replaceAll(List(100) { row(it.toString()) })
        val ranges = mutableListOf<Pair<Int, Int>>()
        adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onItemRangeChanged(positionStart: Int, itemCount: Int) {
                ranges += positionStart to itemCount
            }
        })
        adapter.updateStyle(16f, true, 8)
        adapter.updateStyle(16f, true, 8)
        assertEquals(listOf(0 to 100), ranges)
    }

    @Test
    fun replySwipesTrackBoundMessageAndRespectCancellation() = withAdapter { adapter ->
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val view = adapter.onCreateViewHolder(RecyclerView(context), 0).view
        val replies = mutableListOf<String>()
        view.swipeReplyAction = { id -> { replies.add(id.value) } }
        val dp = context.resources.displayMetrics.density
        fun touch(action: Int, x: Int, y: Int = 0) {
            val event = MotionEvent.obtain(0, 40, action, (100 + x) * dp, (20 + y) * dp, 0)
            try {
                view.onTouchEvent(event)
            } finally {
                event.recycle()
            }
        }
        fun drag(x: Int, y: Int = 0) {
            touch(MotionEvent.ACTION_DOWN, 0)
            touch(MotionEvent.ACTION_MOVE, x, y)
        }
        view.bind(row("first"))
        drag(-70)
        touch(MotionEvent.ACTION_UP, -70)
        view.bind(row("second"))
        drag(70)
        touch(MotionEvent.ACTION_UP, 70)
        drag(30)
        touch(MotionEvent.ACTION_UP, 30)
        drag(70, 90)
        touch(MotionEvent.ACTION_UP, 70, 90)
        drag(70)
        touch(MotionEvent.ACTION_UP, 0)
        drag(70)
        touch(MotionEvent.ACTION_CANCEL, 70)
        drag(70)
        view.bind(row("recycled"))
        touch(MotionEvent.ACTION_UP, 70)
        drag(70)
        view.swipeReplyAction = null
        touch(MotionEvent.ACTION_UP, 70)
        assertEquals(listOf("first", "second"), replies)
    }

    @Test
    fun appendAndDeltaPublishTheSameIntermediateSnapshots() = withAdapter { adapter ->
        val initial = listOf(row("a"), row("b"), row("c"))
        val next = listOf(row("b"), row("c"), row("d"))
        for (delta in listOf(false, true)) {
            adapter.replaceAll(initial)
            val observer = RecordingObserver(adapter)
            adapter.registerAdapterDataObserver(observer)
            if (delta) {
                val tail = listOf(next.last())
                assertFalse(adapter.appendDelta(tail, evictedHeadCount = 1, expectedSize = 99))
                assertEquals(initial, adapter.currentList)
                assertTrue(adapter.appendDelta(tail, evictedHeadCount = 1, expectedSize = 3))
            } else {
                assertTrue(adapter.append(next, evictedHeadCount = 1, appendedCount = 1))
            }
            assertEquals(next, adapter.currentList)
            assertEquals(listOf("remove:0:1", "insert:2:1"), observer.events)
            assertEquals(listOf("b,c", "b,c,d"), observer.snapshots)
            adapter.unregisterAdapterDataObserver(observer)
        }
    }

    @Test
    fun retainedRowMutationRequiresReconciliation() = withAdapter { adapter ->
        val initial = listOf(row("a", "old"), row("b"))
        adapter.replaceAll(initial)
        val changed = listOf(row("a", "changed"), row("c"))
        assertFalse(adapter.append(changed, evictedHeadCount = 1, appendedCount = 1))
        assertEquals(initial, adapter.currentList)
        adapter.replaceAll(changed)
        assertEquals(changed, adapter.currentList)
        adapter.replaceAll(changed.reversed())
        assertEquals(changed.reversed(), adapter.currentList)
    }

    @Test
    fun replaceAllCommitsBeforeAHighVolumeDeltaBurst() = withAdapter { adapter ->
        val initial = List(600) { row("initial-$it") }
        var committed = false
        adapter.replaceAll(initial) { committed = true }
        assertTrue(committed)
        val tail = List(100) { row("tail-$it") }
        for (item in tail) {
            assertTrue(adapter.appendDelta(listOf(item), evictedHeadCount = 1, expectedSize = initial.size))
        }
        assertEquals(initial.drop(tail.size) + tail, adapter.currentList)
    }

    @Test
    fun viewportKeepsTheExistingAnchorWhenAppendingWhileScrolledUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val recyclerView = RecyclerView(context)
        recyclerView.layoutManager = LinearLayoutManager(context)
        val anchor = ChatViewportAnchor(ChatMessageId("b"), 37)
        val controller = ChatViewportController(
            recyclerView,
            ChatViewportState(FollowMode.USER_SCROLLED_UP, anchor = anchor),
        )
        val rows = listOf(row("a"), row("b"), row("c"), row("d"))

        onMain { controller.onSnapshotCommitted(anchor, rows, appendedCount = 1) }

        assertEquals(anchor, controller.state.anchor)
        assertEquals(1, controller.state.newMessageCount)
        assertEquals(FollowMode.USER_SCROLLED_UP, controller.state.followMode)
    }

    @Test
    fun alternatingRowsStayWithMessagesAndLeaveHighlightsIntact() = withAdapter { adapter ->
        val context = ContextThemeWrapper(InstrumentationRegistry.getInstrumentation().targetContext, R.style.DarkTheme)
        val prefs = context.prefs()
        val saved = prefs.all[C.CHAT_ALTERNATING_ROWS] as? Boolean
        val list = RecyclerView(context).also {
            it.layoutManager = LinearLayoutManager(context)
            it.itemAnimator = null
            it.adapter = adapter
        }
        val stripes = ChatStripes(list, allowImage = false)
        adapter.stripes = stripes
        val bitmap = Bitmap.createBitmap(640, 960, Bitmap.Config.ARGB_8888)
        fun colors(): List<Int> {
            list.measure(View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY))
            list.layout(0, 0, 640, 960)
            bitmap.eraseColor(Color.BLACK)
            list.draw(Canvas(bitmap))
            return (0 until list.childCount).map {
                val child = list.getChildAt(it)
                bitmap.getPixel(638, child.top + child.height / 2)
            }
        }
        try {
            prefs.edit().putBoolean(C.CHAT_ALTERNATING_ROWS, false).commit()
            stripes.refresh()
            adapter.replaceAll(listOf(row("a"), row("b"), row("c"), row("d").copy(
                background = Color.RED, backgroundStyle = ChatRowBackground.PERSONAL_HIGHLIGHT,
            )))
            val plain = colors()
            assertEquals(plain[0], plain[1])
            prefs.edit().putBoolean(C.CHAT_ALTERNATING_ROWS, true).commit()
            stripes.refresh()
            val striped = colors()
            assertTrue(striped[1] != striped[0])
            assertEquals(striped[0], striped[2])
            assertEquals(Color.RED, striped[3])
            assertTrue(adapter.appendDelta(listOf(row("e")), 1, 4))
            assertEquals(striped.drop(1), colors().take(3))
            prefs.edit().putBoolean(C.CHAT_ALTERNATING_ROWS, false).commit()
            stripes.refresh()
            assertEquals(plain[0], colors().first())
        } finally {
            stripes.detach()
            list.adapter = null
            if (saved == null) prefs.edit().remove(C.CHAT_ALTERNATING_ROWS).commit()
            else prefs.edit().putBoolean(C.CHAT_ALTERNATING_ROWS, saved).commit()
            bitmap.recycle()
        }
    }

    private fun withAdapter(block: (ChatTimelineAdapter) -> Unit) = onMain {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val adapter = ChatTimelineAdapter(
            assets = ChatAssetRepository(scope, ChatAssetLoader { null }),
            textSizeSp = 14f,
            animateGifs = false,
        )
        try {
            block(adapter)
        } finally {
            adapter.dispose()
            scope.cancel()
        }
    }

    private fun onMain(block: () -> Unit) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(block)
    }

    private fun row(id: String, text: String = id) = ChatRowUiModel(
        id = ChatMessageId(id),
        channelId = "channel",
        timestampText = null,
        pieces = listOf(ChatPiece.Text(text)),
        background = 0,
        accessibilityText = text,
        reply = null,
        source = null,
        isAction = false,
    )

    private class RecordingObserver(private val adapter: ChatTimelineAdapter) : RecyclerView.AdapterDataObserver() {
        val events = mutableListOf<String>()
        val snapshots = mutableListOf<String>()

        override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) {
            events += "remove:$positionStart:$itemCount"
            snapshots += adapter.currentList.joinToString(",") { it.id.value }
        }

        override fun onItemRangeInserted(positionStart: Int, itemCount: Int) {
            events += "insert:$positionStart:$itemCount"
            snapshots += adapter.currentList.joinToString(",") { it.id.value }
        }
    }
}
