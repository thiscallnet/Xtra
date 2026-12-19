package com.github.andreyasadchy.xtra.ui.chat

import android.content.Context
import android.util.AttributeSet
import android.widget.LinearLayout
import android.widget.TextView
import com.github.andreyasadchy.xtra.R

internal class PinnedMessageAuthorLayout(context: Context, attrs: AttributeSet) : LinearLayout(context, attrs) {
    private val badges by lazy { findViewById<LinearLayout>(R.id.pinnedMessageSenderBadges) }
    private val sender by lazy { findViewById<TextView>(R.id.pinnedMessageSender) }
    private val time by lazy { findViewById<TextView>(R.id.pinnedMessageSentAt) }
    private val timeGap by lazy { time.paddingStart }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Badge count can change asynchronously. Reserve the time and up to five em
        // of the name before allowing the weighted sender to shrink on a single line.
        val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        badges.measure(unspecified, unspecified)
        val nameWidth = sender.paint.measureText(sender.text.toString()).coerceAtMost(5 * sender.textSize)
        val timeWidth = if (time.visibility == GONE) 0f else timeGap + time.paint.measureText(time.text.toString())
        val stack = MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED &&
            badges.measuredWidth + nameWidth + timeWidth > MeasureSpec.getSize(widthMeasureSpec)
        val inset = if (stack) timeGap else 0
        setPadding(0, inset, 0, inset)
        orientation = if (stack) VERTICAL else HORIZONTAL
        time.setPaddingRelative(if (stack) 0 else timeGap, 0, 0, 0)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
