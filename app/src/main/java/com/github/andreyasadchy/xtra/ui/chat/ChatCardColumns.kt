package com.github.andreyasadchy.xtra.ui.chat

import android.content.Context
import android.content.res.Configuration
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import androidx.core.view.isVisible
import com.github.andreyasadchy.xtra.R
import kotlin.math.roundToInt

/** The player handles rotation in place. Keep the same list, tab and selection across resizes. */
class ChatCardColumns(context: Context, attrs: AttributeSet) : LinearLayout(context, attrs) {
    private val user by lazy { findViewById<View>(R.id.userLayout) }
    private val content by lazy { findViewById<View>(R.id.contentPane) }
    private val identity by lazy { findViewById<LinearLayout>(R.id.identityRow) }
    private val labels by lazy { findViewById<LinearLayout>(R.id.userIdentity) }
    private val actions by lazy { findViewById<LinearLayout>(R.id.userActionRow) }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val density = resources.displayMetrics.density
        val config = resources.configuration
        val split = user.isVisible && config.orientation == Configuration.ORIENTATION_LANDSCAPE &&
            width >= 536 * density
        val direction = if (split) HORIZONTAL else VERTICAL
        if (orientation != direction) {
            orientation = direction
            identity.orientation = if (split) VERTICAL else HORIZONTAL
            labels.gravity = if (split) Gravity.CENTER_HORIZONTAL else Gravity.START
            actions.orientation = if (split) VERTICAL else HORIZONTAL
            for (i in 0 until actions.childCount) {
                val params = actions.getChildAt(i).layoutParams as LayoutParams
                params.width = if (split) LayoutParams.MATCH_PARENT else 0
                params.weight = if (split) 0f else 1f
            }
            user.setBackgroundResource(if (split) R.drawable.bg_chat_card_identity else 0)
        }
        // The enclosing scroll view measures with unbounded height. Cap each pane separately.
        val height = if (split) LayoutParams.MATCH_PARENT else LayoutParams.WRAP_CONTENT
        val paneSpec = if (split) {
            val maxHeight = ((config.screenHeightDp - 56).coerceIn(180, 344) * density).roundToInt()
            MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST)
        } else heightMeasureSpec
        val rail = (width * 0.33f).roundToInt()
        user.layoutParams.width = if (split) rail else LayoutParams.MATCH_PARENT
        user.layoutParams.height = height
        content.layoutParams.width = if (split) width - rail else LayoutParams.MATCH_PARENT
        content.layoutParams.height = height
        super.onMeasure(widthMeasureSpec, paneSpec)
    }
}
