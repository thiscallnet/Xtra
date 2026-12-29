package com.github.andreyasadchy.xtra.ui.chat.v2.ui

import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RenderNode
import android.os.Trace
import android.view.View
import androidx.annotation.RequiresApi
import com.github.andreyasadchy.xtra.BuildConfig
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.AtlasSprite

/** Keep damage on one line and batch nearby copies only across disjoint placements. */
@RequiresApi(31)
internal class ChatSpriteLayer {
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
        var bitmapGroup = false
        private var recordedBitmapGroup = false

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

        fun finish(canvas: Canvas, width: Int, height: Int, allowReuse: Boolean): Boolean {
            if (!bounds.intersect(0, 0, width, height)) {
                node.discardDisplayList()
                return false
            }
            originX = bounds.left
            originY = bounds.top
            val resized = node.setPosition(bounds.left, bounds.top, bounds.right, bounds.bottom)
            val reuse = allowReuse && !moved && !resized && recordedBitmapGroup == bitmapGroup && recordedCount == count && recordedPaint == sprite.paintRevision &&
                recordedFrame == sprite.frameRect && node.hasDisplayList()
            if (!bitmapGroup && count > 1 && vertices.size < count * 12) {
                vertices = FloatArray(count * 12)
                uv = FloatArray(vertices.size)
            }
            for (i in 0 until count) {
                val rect = destinations[i]
                rect.offset(-bounds.left, -bounds.top)
                if (!bitmapGroup && !reuse && count > 1) quad(vertices, i * 12, rect)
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

        fun record() {
            val canvas = node.beginRecording()
            if (BuildConfig.PERF_DIAGNOSTICS) Trace.beginSection(if (count > 1) "ChatAtlas.batch" else "ChatAtlas.single")
            try {
                if (count == 1 || bitmapGroup) {
                    for (i in 0 until count) sprite.drawAt(canvas, destinations[i])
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
            recordedBitmapGroup = bitmapGroup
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

    fun add(sprite: AtlasSprite, x: Int, y: Int, groupTextures: Boolean = true) {
        if (groupTextures) {
            val right = x + sprite.bounds.width()
            val bottom = y + sprite.bounds.height()
            // Bound lookup cost on spam rows. Moving this placement earlier is safe
            // only if it cannot paint over any group we pass in reverse order.
            for (i in size - 1 downTo maxOf(0, size - 4)) {
                val run = runs[i]
                val bounds = run.bounds
                if (run.sprite === sprite) {
                    if (bounds.top != y || bounds.bottom != bottom) break
                    if (maxOf(x - bounds.right, bounds.left - right) > 4 * sprite.bounds.width()) break
                    run.add(x, y)
                    return
                }
                if (bounds.intersects(x, y, right, bottom)) break
            }
        } else if (size > 0 && runs[size - 1].sprite === sprite) {
            runs[size - 1].add(x, y)
            return
        }
        if (size == runs.size) runs.add(Run(sprite))
        else if (runs[size].sprite !== sprite) runs[size] = Run(sprite)
        val run = runs[size++]
        run.bitmapGroup = groupTextures
        run.count = 0
        run.add(x, y)
    }

    /** Returns the number of sprite groups whose display lists were retained. */
    fun finish(canvas: Canvas, width: Int, height: Int, allowReuse: Boolean = true): Int {
        while (runs.size > size) runs.removeAt(runs.lastIndex)
        var reused = 0
        for (i in runs.indices) if (runs[i].finish(canvas, width, height, allowReuse)) reused++
        return reused
    }

    fun update(sprite: AtlasSprite, row: View): Boolean {
        val parent = row.parent ?: return false
        var found = false
        for (i in 0 until size) {
            val run = runs[i]
            if (run.sprite !== sprite) continue
            if (run.node.hasDisplayList()) run.record()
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
