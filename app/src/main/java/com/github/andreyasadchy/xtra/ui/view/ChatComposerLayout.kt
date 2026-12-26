package com.github.andreyasadchy.xtra.ui.view

import android.content.Context
import android.graphics.Canvas
import android.text.Layout
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import androidx.core.view.isVisible
import com.github.andreyasadchy.xtra.R

/** Measure against the inline gap even when expanded, so shortening a draft collapses it. */
class ChatComposerLayout(context: Context, attrs: AttributeSet) : ViewGroup(context, attrs) {
    private val editor by lazy { findViewById<EditText>(R.id.editText) }
    private val scroll by lazy { findViewById<HorizontalScrollView>(R.id.composerScroll) }
    private val actions by lazy { findViewById<ViewGroup>(R.id.composerActions) }
    private val gap by lazy { findViewById<View>(R.id.composerGap) }
    private val balance by lazy { findViewById<View>(R.id.channelPointsText) }
    private val emotes by lazy { findViewById<View>(R.id.emotes) }
    private val field = requireNotNull(context.getDrawable(R.drawable.chat_composer_field)).mutate()
    private val inset = (4 * resources.displayMetrics.density).toInt()
    private var stacked = false
    private var previousOverflow = 0

    // Edits can cross the inline width without changing the full-width editor's line count.
    // TextView doesn't request another measure in that case.
    fun onDraftChanged() {
        if (!isLayoutRequested && shouldStack() != stacked) requestLayout()
    }

    private fun shouldStack(): Boolean {
        val text = editor.text
        val available = gap.measuredWidth - editor.compoundPaddingLeft - editor.compoundPaddingRight
        return available <= 0 || (text.isNotEmpty() &&
            ('\n' in text || Layout.getDesiredWidth(text, editor.paint) > available))
    }

    override fun dispatchDraw(canvas: Canvas) {
        // Keep the action hit boxes intact. A wrapped editor occupies its own row.
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        val edge = if (emotes.isVisible) emotes else gap
        val start = if (stacked || !rtl) inset else edge.left - scroll.scrollX
        val end = if (stacked || rtl) width - inset else edge.right - scroll.scrollX
        field.setBounds(start, inset, end, (if (stacked) editor.bottom else height) - inset)
        field.draw(canvas)
        super.dispatchDraw(canvas)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val density = resources.displayMetrics.density
        val compact = width < 320 * density
        val size = ((if (compact) 40 else 48) * density).toInt()
        balance.isVisible = !compact
        for (i in 0 until actions.childCount) {
            val child = actions.getChildAt(i)
            if (child === gap) continue
            val wide = child.id == R.id.channelPoints && !compact
            val buttonWidth = if (wide) LayoutParams.WRAP_CONTENT else size
            val params = child.layoutParams
            if (params.width != buttonWidth || params.height != size) {
                params.width = buttonWidth
                params.height = size
                child.layoutParams = params
            }
        }
        scroll.measure(exact(width), exact(size))

        stacked = shouldStack()
        val toolbar = if (stacked) size else 0
        val budget = resolveSize(editor.maxHeight, heightMeasureSpec).coerceAtMost(editor.maxHeight)
        val limit = (budget - toolbar).coerceAtLeast(0)
        editor.measure(exact(if (stacked) width else gap.measuredWidth), MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
        val height = maxOf(size, editor.measuredHeight + toolbar)
        setMeasuredDimension(width, resolveSize(height, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        scroll.layout(0, height - scroll.measuredHeight, width, height)
        // Reveal Send on entering overflow, but preserve manual scrolling while typing.
        val overflow = (actions.width - width).coerceAtLeast(0)
        if (overflow != previousOverflow) {
            scroll.scrollTo(if (layoutDirection == LAYOUT_DIRECTION_RTL) 0 else overflow, 0)
            previousOverflow = overflow
        }
        val left = if (stacked) 0 else gap.left
        val top = if (stacked) 0 else (height - editor.measuredHeight) / 2
        editor.layout(left, top, left + editor.measuredWidth, top + editor.measuredHeight)
    }

    private fun exact(size: Int) = MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY)
}
