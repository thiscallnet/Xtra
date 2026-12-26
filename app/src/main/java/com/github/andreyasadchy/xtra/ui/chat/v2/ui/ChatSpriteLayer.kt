package com.github.andreyasadchy.xtra.ui.chat.v2.ui

import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RenderNode
import androidx.annotation.RequiresApi
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.AtlasSprite

/**
 * One independently recordable node per animated row. The parent display list
 * keeps the text, badges and hit targets. Frame changes only replace the quads.
 */
@RequiresApi(31)
internal class ChatSpriteLayer {
    private class Placement(var sprite: AtlasSprite, val destination: Rect = Rect())
    private val placements = ArrayList<Placement>()
    private val node = RenderNode("ChatEmotes")
    private var count = 0

    fun begin(width: Int, height: Int) {
        count = 0
        node.setPosition(0, 0, width, height)
    }

    fun add(sprite: AtlasSprite, x: Int, y: Int) {
        if (count == placements.size) placements += Placement(sprite)
        val slot = placements[count++]
        slot.sprite = sprite
        slot.destination.set(x, y, x + sprite.bounds.width(), y + sprite.bounds.height())
    }

    fun finish(canvas: Canvas) {
        while (placements.size > count) placements.removeAt(placements.lastIndex)
        if (count == 0) {
            node.discardDisplayList()
        } else {
            record()
            canvas.drawRenderNode(node)
        }
    }

    fun update(sprite: AtlasSprite): Boolean {
        if (!node.hasDisplayList() || placements.none { it.sprite === sprite }) return false
        record()
        return true
    }

    private fun record() {
        val canvas = node.beginRecording()
        try {
            for (i in placements.indices) {
                val item = placements[i]
                item.sprite.drawAt(canvas, item.destination)
            }
        } finally {
            node.endRecording()
        }
    }
}
