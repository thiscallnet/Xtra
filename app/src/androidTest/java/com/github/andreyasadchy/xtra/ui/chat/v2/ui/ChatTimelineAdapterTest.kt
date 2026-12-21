package com.github.andreyasadchy.xtra.ui.chat.v2.ui

import android.view.MotionEvent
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
    fun scrollWorkload() = withAdapter { adapter ->
        val list = RecyclerView(InstrumentationRegistry.getInstrumentation().targetContext)
        list.layoutManager = LinearLayoutManager(list.context)
        list.itemAnimator = null
        list.adapter = adapter
        adapter.replaceAll(List(600) { row(it.toString(), "Viewer $it: scrolling over an earlier chat message") })
        val exact = android.view.View.MeasureSpec.EXACTLY
        list.measure(1080 or exact, 1200 or exact)
        list.layout(0, 0, 1080, 1200)
        // Stay within one screen of cached rows across different densities and font scales.
        val step = minOf(60, list.getChildAt(0).height * 4 / 3)
        val metrics = com.github.andreyasadchy.xtra.util.ChatRenderDiagnostics
        repeat(6) { round ->
            metrics.snapshotAndReset()
            val ns = kotlin.system.measureNanoTime {
                repeat(10) {
                    repeat(18) { list.scrollBy(0, step) }
                    repeat(18) { list.scrollBy(0, -step) }
                }
            }
            val binds = metrics.snapshotAndReset().binds
            android.util.Log.i("ScrollWorkload", "round=$round ns=$ns binds=$binds")
            assertEquals(0, (list.layoutManager as LinearLayoutManager).findFirstVisibleItemPosition())
            assertTrue("Scroll reversals should reuse measured rows", binds < 100)
        }
        list.adapter = null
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
