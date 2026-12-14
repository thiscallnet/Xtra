package com.github.andreyasadchy.xtra.ui.main

import android.content.Context
import android.content.res.Configuration
import android.util.AttributeSet
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.navigation.NavigationBarMenu
import kotlin.math.roundToInt

/** Bottom navigation whose item count follows the user's navigation configuration. */
class UnlimitedBottomNavigationView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = com.google.android.material.R.attr.bottomNavigationStyle,
) : BottomNavigationView(context, attrs, defStyleAttr) {

    internal var isCompactLandscape = false
        private set

    fun updateHeight(configuration: Configuration) {
        val shortLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
            configuration.screenHeightDp in 1 until 480
        if (isCompactLandscape != shortLandscape) {
            isCompactLandscape = shortLandscape
            requestLayout()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Material's menu items can measure taller than the bar minimum even
        // without labels. Constrain just that case, preserving system padding.
        if (isCompactLandscape && labelVisibilityMode == LABEL_VISIBILITY_UNLABELED &&
            MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.AT_MOST
        ) {
            val iconBarHeight = (52 * resources.displayMetrics.density).roundToInt()
            val height = iconBarHeight + paddingTop + paddingBottom
            if (minimumHeight > iconBarHeight && height <= MeasureSpec.getSize(heightMeasureSpec)) {
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
                return
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun getMaxItemCount(): Int = NavigationBarMenu.NO_MAX_ITEM_LIMIT
}
