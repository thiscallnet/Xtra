package com.github.andreyasadchy.xtra.ui.chat.v2.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.FrameLayout
import com.github.andreyasadchy.xtra.databinding.CombinedChatListItemBinding
import com.github.andreyasadchy.xtra.ui.chat.ChatBackgroundImageView
import com.github.andreyasadchy.xtra.ui.chat.resolveChatAppearance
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
    fun onlyMatchingOpaqueNormalRowsInheritTheTimelineFill() = withAdapter { adapter ->
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val view = adapter.onCreateViewHolder(RecyclerView(context), 0).view
        fun color() = (view.background as android.graphics.drawable.ColorDrawable).color
        val normal = row("normal").copy(background = Color.BLUE)
        view.bind(normal)
        assertEquals(Color.BLUE, color())
        view.timelineSurface = Color.BLUE
        view.bind(normal.copy(id = ChatMessageId("timeline")))
        assertEquals(Color.TRANSPARENT, color())
        view.interactionSelectionColor = Color.GREEN
        view.setInteractionSelected(true)
        assertEquals(Color.GREEN, color())
        view.setInteractionSelected(false)
        assertEquals(Color.TRANSPARENT, color())
        view.alternatingRows = true
        view.alternatingRows = false
        assertEquals(Color.TRANSPARENT, color())
        view.bind(row("highlight").copy(background = Color.BLUE, backgroundStyle = ChatRowBackground.PERSONAL_HIGHLIGHT))
        assertEquals(Color.BLUE, color())
        view.bind(row("different").copy(background = Color.RED))
        assertEquals(Color.RED, color())
        val translucent = 0x660000FF
        view.timelineSurface = translucent
        view.bind(row("overlay").copy(background = translucent))
        assertEquals(translucent, color())
    }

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

    @Test
    fun alternatingRowsStayWithMessagesAndLeaveHighlightsIntact() = withAdapter { adapter ->
        val context = ContextThemeWrapper(InstrumentationRegistry.getInstrumentation().targetContext, R.style.DarkTheme)
        val prefs = context.prefs()
        val saved = prefs.all[C.CHAT_ALTERNATING_ROWS] as? Boolean
        val savedColor = prefs.getString(C.CHAT_ALTERNATE_COLOR, null)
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
            prefs.edit().putBoolean(C.CHAT_ALTERNATING_ROWS, true).remove(C.CHAT_ALTERNATE_COLOR).commit()
            stripes.refresh()
            val striped = colors()
            assertTrue(striped[1] != striped[0])
            assertEquals(striped[0], striped[2])
            assertEquals(Color.RED, striped[3])
            assertTrue(adapter.appendDelta(listOf(row("e")), 1, 4))
            assertEquals(striped.drop(1), colors().take(3))
            // Change the tint while the decoration is attached and history has shifted by one.
            prefs.edit().putString(C.CHAT_ALTERNATE_COLOR, "#8000FF00").commit()
            stripes.refresh()
            assertEquals(listOf(0xFF008000.toInt(), striped[0], Color.RED), colors().take(3))
            prefs.edit().putString(C.CHAT_ALTERNATE_COLOR, "#0000FF00").commit()
            stripes.refresh()
            assertEquals(striped[0], colors().first())
            prefs.edit().putString(C.CHAT_ALTERNATE_COLOR, "invalid").commit()
            stripes.refresh()
            assertEquals(striped[1], colors().first())
            prefs.edit().putBoolean(C.CHAT_ALTERNATING_ROWS, false).commit()
            stripes.refresh()
            assertEquals(plain[0], colors().first())
        } finally {
            stripes.detach()
            list.adapter = null
            prefs.edit().putString(C.CHAT_ALTERNATE_COLOR, savedColor).commit()
            if (saved == null) prefs.edit().remove(C.CHAT_ALTERNATING_ROWS).commit()
            else prefs.edit().putBoolean(C.CHAT_ALTERNATING_ROWS, saved).commit()
            bitmap.recycle()
        }
    }

    @Test
    fun partiallyVisibleStripeStopsAtComposerBoundary() = withAdapter { adapter ->
        val context = ContextThemeWrapper(InstrumentationRegistry.getInstrumentation().targetContext, R.style.DarkTheme)
        val list = RecyclerView(context).also {
            it.layoutManager = LinearLayoutManager(context)
            it.adapter = adapter
        }
        val image = ChatBackgroundImageView(context)
        val stripes = ChatStripes(list, allowImage = false)
        fun exact(px: Int) = View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)
        fun photo(color: Int) = BitmapDrawable(context.resources,
            Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(color) })
        try {
            stripes.bindBackground(image)
            adapter.replaceAll(listOf(row("a"), row("b"), row("c")))
            list.measure(exact(640), exact(960))
            list.layout(0, 0, 640, 960)
            val second = list.getChildAt(1)
            val boundary = second.top + second.height / 2
            list.measure(exact(640), exact(boundary))
            list.layout(0, 0, 640, boundary)
            assertTrue(list.getChildAt(1).bottom > boundary)

            image.scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
            image.setImageDrawable(photo(Color.RED))
            image.alternate = photo(Color.GREEN)
            image.measure(exact(640), exact(960))
            image.layout(0, 0, 640, 960)
            val pixels = Bitmap.createBitmap(640, 960, Bitmap.Config.ARGB_8888)
            image.draw(Canvas(pixels))
            assertEquals(Color.GREEN, pixels.getPixel(320, boundary - 1))
            assertEquals(Color.RED, pixels.getPixel(320, boundary))
            assertEquals(Color.RED, pixels.getPixel(320, 959))
        } finally {
            stripes.detach()
            list.adapter = null
        }
    }

    @Test
    fun overlayChoosesOnePhotoBeforeApplyingOpacity() = onMain {
        val context = ContextThemeWrapper(InstrumentationRegistry.getInstrumentation().targetContext, R.style.BaseLightTheme)
        val frame = FrameLayout(context)
        val image = ChatBackgroundImageView(context)
        val scrim = View(context)
        frame.addView(image)
        frame.addView(scrim)
        val size = View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY)
        frame.measure(size, size)
        frame.layout(0, 0, 100, 100)
        fun photo(color: Int) = BitmapDrawable(context.resources,
            Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888).apply { eraseColor(color) })
        image.setImageDrawable(photo(Color.RED))
        image.alternate = photo(Color.GREEN)
        image.alternateClip = { it.addRect(0f, 50f, 100f, 100f, android.graphics.Path.Direction.CW) }
        val bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        for (opacity in listOf(0.4f, 1f)) {
            image.alpha = 0.65f * opacity
            scrim.setBackgroundColor(Color.argb((184 * opacity).toInt(), 0, 0, 0))
            // A blue video frame makes any difference in transmitted video measurable.
            bitmap.eraseColor(Color.BLUE)
            frame.draw(Canvas(bitmap))
            val first = bitmap.getPixel(50, 25)
            val second = bitmap.getPixel(50, 75)
            assertTrue(Color.red(first) > 0)
            assertEquals(0, Color.red(second))
            assertEquals(Color.red(first), Color.green(second))
            assertEquals(Color.blue(first), Color.blue(second))
            assertTrue(Color.blue(second) > 0)
        }
    }

    @Test
    fun lightCombinedRowsKeepTintWithAnInheritedPhoto() = onMain {
        val context = ContextThemeWrapper(InstrumentationRegistry.getInstrumentation().targetContext, R.style.BaseLightTheme)
        val prefs = context.prefs()
        val previous = prefs.all
        val uri = "android.resource://${context.packageName}/${R.drawable.ic_pref_image}"
        val list = RecyclerView(context)
        val stripes = ChatStripes(list, allowImage = false) { it.findViewById(R.id.messageText) }
        try {
            prefs.edit().putString(C.PLAYER_BACKGROUND_MODE, "inherit_app")
                .putBoolean(C.APP_BACKGROUND_ENABLED, true).putString(C.APP_BACKGROUND_URI, uri)
                .putString(C.CHAT_ALTERNATE_COLOR, "#205080")
                .putBoolean(C.CHAT_ALTERNATING_ROWS, true).commit()
            val appearance = resolveChatAppearance(context, Color.WHITE, Color.BLACK, Color.GRAY)
            assertTrue(appearance.hasCustomBackground)
            assertEquals(uri, appearance.backgroundUri.toString())
            list.layoutManager = LinearLayoutManager(context)
            list.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                override fun getItemCount() = 2
                override fun onCreateViewHolder(parent: ViewGroup, type: Int): RecyclerView.ViewHolder {
                    val binding = CombinedChatListItemBinding.inflate(LayoutInflater.from(context), parent, false)
                    return object : RecyclerView.ViewHolder(binding.root) {}
                }
                override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                    val binding = CombinedChatListItemBinding.bind(holder.itemView)
                    binding.channelChip.text = "Channel"
                    binding.messageText.alternatingRows = stripes.attached
                    binding.messageText.bind(row("message$position"))
                }
            }
            stripes.refresh()
            val size = View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY)
            list.measure(size, size)
            list.layout(0, 0, 800, 800)
            val bitmap = Bitmap.createBitmap(800, 800, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.WHITE)
            list.draw(Canvas(bitmap))
            assertEquals(Color.WHITE, bitmap.getPixel(2, 1))
            assertEquals(0xFF205080.toInt(), bitmap.getPixel(2, list.getChildAt(1).top + 1))
        } finally {
            stripes.detach()
            list.adapter = null
            val editor = prefs.edit()
            for (key in listOf(
                C.PLAYER_BACKGROUND_MODE, C.APP_BACKGROUND_ENABLED, C.APP_BACKGROUND_URI,
                C.CHAT_ALTERNATING_ROWS, C.CHAT_ALTERNATE_COLOR,
            )) {
                when (val value = previous[key]) {
                    is Boolean -> editor.putBoolean(key, value)
                    is String -> editor.putString(key, value)
                    else -> editor.remove(key)
                }
            }
            editor.commit()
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
