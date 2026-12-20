package com.github.andreyasadchy.xtra.ui.common

import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.widget.FrameLayout
import androidx.media3.ui.PlayerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.FragmentVideosListItemBinding
import com.github.andreyasadchy.xtra.repository.preload.StreamPreviewLifecycle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StreamPreviewSurfaceTest {

    @Test
    fun compactVideoRowsSupportTheRegularVideoBinding() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val context = ContextThemeWrapper(instrumentation.targetContext, R.style.DarkTheme)
            val inflater = LayoutInflater.from(context)
            val parent = FrameLayout(context)
            val compact = FragmentVideosListItemBinding.bind(
                inflater.inflate(R.layout.fragment_videos_list_item_compact, parent, false),
            )
            val regular = FragmentVideosListItemBinding.inflate(inflater, parent, false)
            assertEquals(regular.duration.javaClass, compact.duration.javaClass)
            assertEquals(regular.views.javaClass, compact.views.javaClass)
        }
    }

    @Test
    fun deferOnlyAfterScrollWasReportedAndNothingNeedsGeometry() {
        fun defer(scrolling: Boolean = true, count: Int = 1, active: Boolean = false, pending: Boolean = false) =
            canDeferViewportScan(scrolling, count, active, pending)

        assertEquals(true, defer())
        assertEquals(false, defer(scrolling = false))
        assertEquals(false, defer(count = 2))
        assertEquals(false, defer(active = true))
        assertEquals(false, defer(pending = true))
    }

    @Test
    fun movingCardsPreserveGraceAcrossThresholdsRecyclingAndDuplicateChannels() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val host = FrameLayout(instrumentation.targetContext)
            val card = StreamPreviewCandidate("a", "Alice", 0.12f, 0.2f, surface = host)
            val lifecycle = StreamPreviewLifecycle(offscreenGraceMs = 650)
            lifecycle.track("live:alice", 0)
            lifecycle.observeScrollingCards(listOf(card), 10)
            assertNull(lifecycle.nextExpiryAtMs())
            val edge = card.copy(visibleFraction = 0.119f)
            lifecycle.observeScrollingCards(listOf(edge), 20)
            lifecycle.observeScrollingCards(emptyList(), 40)
            assertEquals(670L, lifecycle.nextExpiryAtMs())
            lifecycle.observeScrollingCards(listOf(edge, card.copy(surface = FrameLayout(host.context))), 50)
            assertNull(lifecycle.nextExpiryAtMs())
            val vod = card.copy(videoId = "42")
            lifecycle.track("vod:42", 60)
            lifecycle.observeScrollingCards(listOf(vod), 70)
            lifecycle.expire(800, scrolling = true)
            assertEquals(setOf("live:alice", "vod:42"), lifecycle.activeIdentities())
            lifecycle.expire(800)
            assertEquals(setOf("vod:42"), lifecycle.activeIdentities())
        }
    }

    @Test
    fun firstFrameRevealsThePlayerAndItsHost() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val playerView = PlayerView(context).apply {
                alpha = 0f
                visibility = android.view.View.GONE
            }
            val host = FrameLayout(context).apply {
                alpha = 0f
                visibility = android.view.View.GONE
            }

            revealPreviewSurface(playerView, host)

            assertEquals(1f, playerView.alpha)
            assertEquals(android.view.View.VISIBLE, playerView.visibility)
            assertEquals(1f, host.alpha)
            assertEquals(android.view.View.VISIBLE, host.visibility)
        }
    }
}
