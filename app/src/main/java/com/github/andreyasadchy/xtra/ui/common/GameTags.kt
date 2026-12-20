package com.github.andreyasadchy.xtra.ui.common

import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import androidx.constraintlayout.helper.widget.Flow
import androidx.constraintlayout.widget.ConstraintLayout
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.model.ui.Tag

/** Reuses a fixed tag hierarchy so category tile binding never creates or removes views. */
internal class GameTagViews(
    private val tagsLayout: ConstraintLayout,
    private val tagViews: List<TextView>,
    private val toggle: TextView,
) {
    private val boundTags = arrayOfNulls<Tag>(MAX_TAGS)
    private var onTagClick: ((Tag) -> Unit)? = null

    private var expanded = false

    init {
        toggle.setOnClickListener {
            expanded = !expanded
            updateVisibility()
        }
        tagViews.forEachIndexed { index, view ->
            view.setOnClickListener {
                boundTags[index]?.takeIf { tag -> tag.id != null }?.let { tag ->
                    onTagClick?.invoke(tag)
                }
            }
        }
    }

    fun bind(tags: List<Tag>, onTagClick: (Tag) -> Unit) {
        if (boundTags.indices.any { boundTags[it] != tags.getOrNull(it) }) expanded = false
        this.onTagClick = onTagClick
        tagViews.forEachIndexed { index, view ->
            val tag = tags.getOrNull(index)
            boundTags[index] = tag
            view.text = tag?.name.orEmpty()
            view.isFocusable = tag?.id != null
            view.isClickable = tag?.id != null
        }
        updateVisibility()
        tagsLayout.visibility = if (tags.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun updateVisibility() {
        val remaining = boundTags.count { it != null } - PREVIEW_COUNT
        tagViews.forEachIndexed { index, view ->
            view.visibility = if (boundTags[index] != null && (index < PREVIEW_COUNT || expanded)) View.VISIBLE else View.GONE
        }
        toggle.visibility = if (remaining > 0) View.VISIBLE else View.GONE
        toggle.text = if (expanded) toggle.context.getString(R.string.category_less) else "+$remaining"
    }

    fun clear() {
        expanded = false
        toggle.visibility = View.GONE
        boundTags.fill(null)
        onTagClick = null
        tagViews.forEach { view ->
            view.text = null
            view.visibility = View.GONE
            view.isFocusable = false
            view.isClickable = false
        }
        tagsLayout.visibility = View.GONE
    }

    private companion object {
        const val MAX_TAGS = 10
        const val PREVIEW_COUNT = 2
    }
}

internal fun createGameTagViews(tagsLayout: ConstraintLayout): GameTagViews {
    val context = tagsLayout.context
    val flow = Flow(context).apply {
        id = View.generateViewId()
        layoutParams = ConstraintLayout.LayoutParams(
            ConstraintLayout.LayoutParams.MATCH_PARENT,
            ConstraintLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            topToTop = tagsLayout.id
            bottomToBottom = tagsLayout.id
            startToStart = tagsLayout.id
            endToEnd = tagsLayout.id
        }
        setWrapMode(Flow.WRAP_CHAIN)
        setHorizontalStyle(Flow.CHAIN_PACKED)
        setHorizontalBias(0f)
        setHorizontalAlign(Flow.HORIZONTAL_ALIGN_START)
        setVerticalAlign(Flow.VERTICAL_ALIGN_TOP)
    }
    tagsLayout.addView(flow)

    flow.setHorizontalGap(context.resources.getDimensionPixelSize(R.dimen.stream_tag_gap))
    flow.setVerticalGap(context.resources.getDimensionPixelSize(R.dimen.stream_tag_gap))

    val inflater = LayoutInflater.from(context)
    val tagViews = List(10) {
        (inflater.inflate(R.layout.item_stream_tag, tagsLayout, false) as TextView).apply {
            id = View.generateViewId()
            maxWidth = resources.getDimensionPixelSize(R.dimen.game_category_tag_max_width)
            tagsLayout.addView(this)
        }
    }
    val toggle = (inflater.inflate(R.layout.item_stream_tag, tagsLayout, false) as TextView).apply {
        id = View.generateViewId()
        setTextColor(com.google.android.material.color.MaterialColors.getColor(tagsLayout, androidx.appcompat.R.attr.colorPrimary))
        isFocusable = true
        tagsLayout.addView(this)
    }
    flow.referencedIds = (tagViews + toggle).map(TextView::getId).toIntArray()
    return GameTagViews(tagsLayout, tagViews, toggle)
}

internal fun bindGameTags(
    views: GameTagViews,
    tags: List<Tag>,
    onTagClick: (Tag) -> Unit,
) {
    views.bind(tags, onTagClick)
}

internal fun clearGameTags(views: GameTagViews) {
    views.clear()
}
