package com.github.andreyasadchy.xtra.ui.chat.v2.ui

import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RenderNode
import android.view.View
import androidx.annotation.RequiresApi
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.AtlasSprite

/**
 * One independently recordable node per animated row. The parent display list
 * keeps the text, badges and hit targets. Frame changes only replace the quads.
 */
@RequiresApi(31)
internal class ChatSpriteLayer {
    private class Placement(var sprite: AtlasSprite, val destination: Rect = Rect()) {
        var sourceX = 0
        var sourceY = 0
        var paintRevision = 0L
    }
    private var unchanged = false
    private val previousBounds = Rect()
    private val placements = ArrayList<Placement>()
    private val node = RenderNode("ChatEmotes")
    private val bounds = Rect()
    private var count = 0
    private var recordedBatch = 0L

    fun begin() {
        previousBounds.set(bounds)
        unchanged = node.hasDisplayList()
        count = 0
        recordedBatch = 0L
        bounds.setEmpty()
    }

    fun add(sprite: AtlasSprite, x: Int, y: Int) {
        if (count == placements.size) {
            unchanged = false
            placements += Placement(sprite)
        }
        val slot = placements[count++]
        if (unchanged) {
            val old = slot.destination
            unchanged = slot.sprite === sprite && old.left + previousBounds.left == x &&
                old.top + previousBounds.top == y && old.width() == sprite.bounds.width() &&
                old.height() == sprite.bounds.height() && slot.sourceX == sprite.sourceFrame.left &&
                slot.sourceY == sprite.sourceFrame.top && slot.paintRevision == sprite.paintRevision
        }
        slot.sprite = sprite
        slot.destination.set(x, y, x + sprite.bounds.width(), y + sprite.bounds.height())
        bounds.union(slot.destination)
    }

    fun finish(canvas: Canvas, width: Int, height: Int, allowReuse: Boolean = true): Boolean {
        if (placements.size != count) unchanged = false
        while (placements.size > count) placements.removeAt(placements.lastIndex)
        if (!bounds.intersect(0, 0, width, height)) {
            node.discardDisplayList()
            return false
        } else {
            // Keep the row clip, but limit frame damage to the area occupied by emotes.
            node.setPosition(bounds.left, bounds.top, bounds.right, bounds.bottom)
            for (i in placements.indices) placements[i].destination.offset(-bounds.left, -bounds.top)
            // A timeline layout can redraw every visible row between animation ticks.
            // Reuse only the nested commands. Text and row interactions still draw normally.
            val reuse = allowReuse && unchanged && bounds == previousBounds && node.hasDisplayList()
            if (!reuse) record()
            canvas.drawRenderNode(node)
            return reuse
        }
    }

    fun update(sprite: AtlasSprite, row: View): Boolean {
        val parent = row.parent ?: return false
        if (!node.hasDisplayList() || placements.none { it.sprite === sprite }) return false
        val batch = sprite.publishingBatch
        if (batch != 0L && batch == recordedBatch) return true
        record()
        recordedBatch = batch
        // Only the nested node changed. Schedule traversal while retaining both
        // the text row and the containing RecyclerView's display lists.
        parent.onDescendantInvalidated(row, row)
        return true
    }

    private fun record() {
        val canvas = node.beginRecording()
        try {
            for (i in placements.indices) {
                val item = placements[i]
                item.sourceX = item.sprite.sourceFrame.left
                item.sourceY = item.sprite.sourceFrame.top
                item.paintRevision = item.sprite.paintRevision
                item.sprite.drawAt(canvas, item.destination)
            }
        } finally {
            node.endRecording()
        }
    }
}
