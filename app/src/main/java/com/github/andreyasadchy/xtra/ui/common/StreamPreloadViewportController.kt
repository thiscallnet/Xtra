package com.github.andreyasadchy.xtra.ui.common

import android.graphics.Rect
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.media3.common.util.UnstableApi
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.repository.preload.StreamPreloadCandidate
import com.github.andreyasadchy.xtra.repository.preload.StreamPreloadCoordinator
import kotlin.math.abs
import kotlin.math.max

/** Reports actual visible stream cards without doing any network work itself. */
@OptIn(UnstableApi::class)
class StreamPreloadViewportController(
    private val fragment: Fragment,
    private val coordinator: Lazy<StreamPreloadCoordinator>?,
    private val viewportKey: String,
    private val recyclerView: RecyclerView,
    private val streamAtPosition: ((Int) -> Stream?)? = null,
    private val isParentScrolling: () -> Boolean = { false },
    private val previewAtPosition: ((Int, FrameLayout) -> StreamPreviewCandidate?)? = null,
) {
    private val viewportRect = Rect()
    private val childRect = Rect()
    private var scrollState = RecyclerView.SCROLL_STATE_IDLE
    private var parentScrolling = false
    private var scrollingReported = false
    private var started = false
    private var resumed = false
    private var publishPosted = false
    private val publishRunnable = Runnable {
        publishPosted = false
        publish()
    }
    private val scrollListener = object : RecyclerView.OnScrollListener() {
        override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
            scrollState = newState
            updateScrollingState()
            if (!isScrolling()) requestPublish()
        }

        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
            requestPublish()
        }
    }
    private val scrollChangedListener = ViewTreeObserver.OnScrollChangedListener { requestPublish() }
    private val layoutChangeListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> requestPublish() }
    private val attachStateListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) {
            requestPublish()
        }

        override fun onViewDetachedFromWindow(view: View) {
            detachViewport()
        }
    }

    fun start() {
        if (started) return
        started = true
        resumed = fragment.isResumed
        recyclerView.addOnScrollListener(scrollListener)
        recyclerView.addOnLayoutChangeListener(layoutChangeListener)
        recyclerView.addOnAttachStateChangeListener(attachStateListener)
        recyclerView.viewTreeObserver.addOnScrollChangedListener(scrollChangedListener)
        updateScrollingState()
        requestPublish()
    }

    fun stop() {
        if (!started) return
        started = false
        recyclerView.removeOnScrollListener(scrollListener)
        recyclerView.removeOnLayoutChangeListener(layoutChangeListener)
        recyclerView.removeOnAttachStateChangeListener(attachStateListener)
        if (recyclerView.viewTreeObserver.isAlive) {
            recyclerView.viewTreeObserver.removeOnScrollChangedListener(scrollChangedListener)
        }
        recyclerView.removeCallbacks(publishRunnable)
        publishPosted = false
        scrollingReported = false
        detachViewport()
    }

    fun onResume() {
        resumed = true
        scrollState = recyclerView.scrollState
        updateScrollingState()
        requestPublish()
    }

    fun onPause() {
        resumed = false
        recyclerView.removeCallbacks(publishRunnable)
        publishPosted = false
        scrollingReported = false
        detachViewport()
    }

    fun onParentScrollStateChanged() {
        updateScrollingState()
        requestPublish()
    }

    fun onParentScrollStateChanged(scrolling: Boolean) {
        if (parentScrolling == scrolling) return
        parentScrolling = scrolling
        updateScrollingState()
        if (!scrolling) requestPublish()
    }

    private fun requestPublish() {
        // The window scroll listener also sees gestures in adjacent pager pages.
        if (!started || !resumed) return
        updateScrollingState()
        if (publishPosted) return
        publishPosted = true
        recyclerView.postOnAnimation(publishRunnable)
    }

    private fun publish() {
        if (!started) return
        updateScrollingState()
        if (!fragment.isAdded || fragment.view == null ||
            !fragment.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
            !recyclerView.isAttachedToWindow
        ) {
            detachViewport()
            return
        }
        val scrolling = isScrolling()
        // Preloads are suspended during gestures. With no preview to track,
        // leave card lookup and geometry to the mandatory idle publication.
        if (scrolling && previewCoordinator.canDeferViewportScan(viewportKey)) return
        if (!recyclerView.getGlobalVisibleRect(viewportRect) || viewportRect.width() <= 0 || viewportRect.height() <= 0) {
            coordinator?.value?.updateViewport(viewportKey, emptyList(), scrolling = scrolling)
            previewCoordinator.updateViewport(viewportKey, emptyList(), scrolling = scrolling)
            return
        }
        val horizontal = (recyclerView.layoutManager as? LinearLayoutManager)?.orientation == RecyclerView.HORIZONTAL
        val viewportCenter = if (horizontal) viewportRect.centerX() else viewportRect.centerY()
        val viewportSize = if (horizontal) viewportRect.width() else viewportRect.height()
        val preloads = if (!scrolling && coordinator != null) ArrayList<StreamPreloadCandidate>(recyclerView.childCount) else null
        val previews = buildList<StreamPreviewCandidate>(recyclerView.childCount) {
            repeat(recyclerView.childCount) { childIndex ->
                val child = recyclerView.getChildAt(childIndex)
                val position = recyclerView.getChildAdapterPosition(child)
                if (position == RecyclerView.NO_POSITION) return@repeat
                val stream = streamAtPosition?.invoke(position)
                if (stream == null && previewAtPosition == null) return@repeat
                if (!child.getGlobalVisibleRect(childRect)) return@repeat
                val fullArea = (child.width.toLong() * child.height.toLong()).coerceAtLeast(1L)
                val visibleArea = childRect.width().toLong() * childRect.height().toLong()
                val visibleFraction = (visibleArea.toDouble() / fullArea).toFloat().coerceIn(0f, 1f)
                if (visibleFraction <= 0f) return@repeat
                val childCenter = if (horizontal) childRect.centerX() else childRect.centerY()
                val halfSpan = max(1, viewportSize / 2 + if (horizontal) child.width else child.height)
                val centerProximity = 1f - (abs(childCenter - viewportCenter).toFloat() / halfSpan).coerceIn(0f, 1f)
                val surface = child.findViewById<FrameLayout>(R.id.previewHost)
                val login = stream?.channelLogin?.trim().orEmpty()
                if (preloads != null && stream != null && login.isNotEmpty()) {
                    preloads.add(
                        StreamPreloadCandidate(
                            streamKey = streamKey(stream),
                            channelLogin = login,
                            visibleFraction = visibleFraction,
                            centerProximity = centerProximity,
                            title = stream.title,
                            channelName = stream.channelName,
                            channelLogo = stream.channelImage,
                        ),
                    )
                }
                if (surface == null) return@repeat
                if (previewAtPosition != null) {
                    previewAtPosition.invoke(position, surface)?.let {
                        add(it.copy(visibleFraction = visibleFraction, centerProximity = centerProximity, surface = surface))
                    }
                } else if (stream != null && login.isNotEmpty()) {
                    add(
                        StreamPreviewCandidate(
                            streamKey = streamKey(stream),
                            channelLogin = login,
                            visibleFraction = visibleFraction,
                            centerProximity = centerProximity,
                            title = stream.title,
                            channelName = stream.channelName,
                            channelLogo = stream.channelImage,
                            surface = surface,
                        ),
                    )
                }
            }
        }
        if (preloads != null) coordinator?.value?.updateViewport(viewportKey, preloads, scrolling = false)
        previewCoordinator.updateViewport(viewportKey, previews, scrolling)
    }

    private fun isScrolling(): Boolean =
        scrollState != RecyclerView.SCROLL_STATE_IDLE || parentScrolling || isParentScrolling()

    private fun updateScrollingState() {
        if (!started || !resumed) return
        val scrolling = isScrolling()
        if (scrolling == scrollingReported) return
        scrollingReported = scrolling
        if (scrolling) {
            coordinator?.value?.setViewportScrolling(viewportKey, true)
            previewCoordinator.onScrolling(viewportKey)
        }
    }

    private fun streamKey(stream: Stream): String =
        stream.channelId?.takeIf { it.isNotBlank() }?.let { "channel:$it" }
            ?: stream.channelLogin?.trim()?.lowercase()?.takeIf { it.isNotBlank() }?.let { "login:$it" }
            ?: stream.id?.takeIf { it.isNotBlank() }?.let { "stream:$it" }
            ?: "unknown"

    // A shelf can disappear before its first posted viewport publication.
    // Cleanup must not instantiate the media stack just to remove an unused key.
    private fun detachViewport() {
        if (coordinator?.isInitialized() == true) coordinator.value.detachViewport(viewportKey)
        if (preview.isInitialized()) preview.value.detachViewport(viewportKey)
    }

    private val preview = lazy {
        (recyclerView.context.applicationContext as com.github.andreyasadchy.xtra.XtraApp)
            .xtraModule.streamPreviewCoordinator
    }
    private val previewCoordinator: StreamPreviewCoordinator by preview
}
