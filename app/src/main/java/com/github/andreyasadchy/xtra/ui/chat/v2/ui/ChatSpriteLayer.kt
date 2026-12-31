package com.github.andreyasadchy.xtra.ui.chat.v2.ui

import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RenderNode
import android.os.Trace
import android.view.View
import androidx.annotation.RequiresApi
import com.github.andreyasadchy.xtra.BuildConfig
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.AtlasSprite
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.FrameAtlas
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** Main-thread, scoped to one timeline. Only unmodified, running sprites can share a recording. */
@RequiresApi(31)
internal class SharedSpriteFrames {
    // Only currently bound runs should keep a recording (and its bitmap) alive.
    private val frames = WeakHashMap<FrameAtlas, WeakReference<Frame>>()
    var recordings = 0
        private set
    var hits = 0
        private set

    inner class Frame(val width: Int, val height: Int) {
        val node = RenderNode("ChatSharedFrame").also { it.setPosition(0, 0, width, height) }
        private val source = Rect()
        private val destination = Rect(0, 0, width, height)

        fun refresh(sprite: AtlasSprite) {
            if (source == sprite.frameRect && node.hasDisplayList()) {
                hits++
                return
            }
            val canvas = node.beginRecording()
            try {
                sprite.drawAt(canvas, destination)
            } finally {
                node.endRecording()
            }
            source.set(sprite.frameRect)
            recordings++
        }
    }

    fun find(sprite: AtlasSprite): Frame? {
        if (sprite.paintRevision != 0L || !sprite.isRunning) return null
        val w = sprite.bounds.width()
        val h = sprite.bounds.height()
        val atlas = sprite.getConstantState()
        // Keep only one size per sheet. Fall back for mixed sizes and large working sets.
        val cached = frames[atlas]?.get()
        if (cached != null) return cached.takeIf { it.width == w && it.height == h }
        if (frames.size >= 64) {
            frames.values.removeAll { it.get() == null }
            if (frames.size >= 64) return null
        }
        return Frame(w, h).also { frames[atlas] = WeakReference(it) }
    }
}

/** Preserve painter order. Only consecutive copies of the same drawable share a mesh. */
@RequiresApi(31)
internal class ChatSpriteLayer(private val shared: SharedSpriteFrames? = null) {
    private class Run(val sprite: AtlasSprite) {
        val node = RenderNode("ChatEmotes")
        val bounds = Rect()
        val destinations = ArrayList<Rect>()
        var count = 0
        private var vertices = FloatArray(0)
        private var uv = FloatArray(0)
        private val recordedFrame = Rect()
        private var recordedPaint = -1L
        private var recordedCount = 0
        private var moved = false
        private var originX = 0
        private var originY = 0
        private var frame: SharedSpriteFrames.Frame? = null

        fun add(x: Int, y: Int) {
            if (count == 0) {
                bounds.setEmpty()
                moved = false
            }
            if (count == destinations.size) destinations.add(Rect())
            val rect = destinations[count++]
            // Destinations from the previous pass are local to the clipped node.
            if (rect.left + originX != x || rect.top + originY != y ||
                rect.width() != sprite.bounds.width() || rect.height() != sprite.bounds.height()
            ) moved = true
            rect.set(x, y, x + sprite.bounds.width(), y + sprite.bounds.height())
            bounds.union(rect)
        }

        fun finish(canvas: Canvas, width: Int, height: Int, allowReuse: Boolean, shared: SharedSpriteFrames?): Boolean {
            frame = null
            if (!bounds.intersect(0, 0, width, height)) {
                node.discardDisplayList()
                return false
            }
            originX = bounds.left
            originY = bounds.top
            if (count == 1 && shared != null && bounds == destinations[0]) {
                shared.find(sprite)?.let {
                    frame = it
                    node.discardDisplayList()
                    destinations[0].offset(-originX, -originY)
                    it.refresh(sprite)
                    val save = canvas.save()
                    canvas.translate(originX.toFloat(), originY.toFloat())
                    canvas.drawRenderNode(it.node)
                    canvas.restoreToCount(save)
                    return false
                }
            }
            val resized = node.setPosition(bounds.left, bounds.top, bounds.right, bounds.bottom)
            val reuse = allowReuse && !moved && !resized && recordedCount == count && recordedPaint == sprite.paintRevision &&
                recordedFrame == sprite.frameRect && node.hasDisplayList()
            if (count > 1 && vertices.size < count * 12) {
                vertices = FloatArray(count * 12)
                uv = FloatArray(vertices.size)
            }
            for (i in 0 until count) {
                val rect = destinations[i]
                rect.offset(-bounds.left, -bounds.top)
                if (!reuse && count > 1) quad(vertices, i * 12, rect)
            }
            if (!reuse) record()
            canvas.drawRenderNode(node)
            return reuse
        }

        private fun quad(data: FloatArray, offset: Int, rect: Rect) {
            val l = rect.left.toFloat()
            val r = rect.right.toFloat()
            val t = rect.top.toFloat()
            val b = rect.bottom.toFloat()
            data[offset] = l
            data[offset + 1] = t
            data[offset + 2] = r
            data[offset + 3] = t
            data[offset + 4] = l
            data[offset + 5] = b
            data[offset + 6] = l
            data[offset + 7] = b
            data[offset + 8] = r
            data[offset + 9] = t
            data[offset + 10] = r
            data[offset + 11] = b
        }

        fun update(): Boolean {
            val cached = frame
            if (cached == null) {
                if (node.hasDisplayList()) record()
            } else {
                if (!sprite.isRunning || sprite.paintRevision != 0L) return false
                cached.refresh(sprite)
            }
            return true
        }

        private fun record() {
            val canvas = node.beginRecording()
            if (BuildConfig.PERF_DIAGNOSTICS) Trace.beginSection(if (count > 1) "ChatAtlas.batch" else "ChatAtlas.single")
            try {
                if (count == 1) {
                    sprite.drawAt(canvas, destinations[0])
                } else {
                    val source = sprite.frameRect
                    for (i in 0 until count) quad(uv, i * 12, source)
                    sprite.drawBatch(canvas, vertices, uv, count * 12)
                }
            } finally {
                if (BuildConfig.PERF_DIAGNOSTICS) Trace.endSection()
                node.endRecording()
            }
            recordedCount = count
            recordedPaint = sprite.paintRevision
            recordedFrame.set(sprite.frameRect)
        }
    }

    private val runs = ArrayList<Run>()
    private var size = 0
    private var notifiedBatch = 0L

    fun begin() {
        size = 0
        notifiedBatch = 0L
    }

    fun add(sprite: AtlasSprite, x: Int, y: Int) {
        if (size == 0 || runs[size - 1].sprite !== sprite) {
            if (size == runs.size) runs.add(Run(sprite))
            else if (runs[size].sprite !== sprite) runs[size] = Run(sprite)
            runs[size++].count = 0
        }
        runs[size - 1].add(x, y)
    }

    /** Returns the number of sprite groups whose display lists were retained. */
    fun finish(canvas: Canvas, width: Int, height: Int, allowReuse: Boolean = true): Int {
        while (runs.size > size) runs.removeAt(runs.lastIndex)
        var reused = 0
        for (i in runs.indices) if (runs[i].finish(canvas, width, height, allowReuse, shared)) reused++
        return reused
    }

    fun update(sprite: AtlasSprite, row: View): Boolean {
        val parent = row.parent ?: return false
        var found = false
        for (i in 0 until size) {
            val run = runs[i]
            if (run.sprite !== sprite) continue
            if (!run.update()) return false
            found = true
        }
        if (!found) return false
        // Every changed run records independently, but traversal is shared by the row.
        val batch = sprite.publishingBatch
        if (batch == 0L || batch != notifiedBatch) parent.onDescendantInvalidated(row, row)
        notifiedBatch = batch
        return true
    }
}
