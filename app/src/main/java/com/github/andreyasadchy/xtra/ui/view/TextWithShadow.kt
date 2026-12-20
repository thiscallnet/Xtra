package com.github.andreyasadchy.xtra.ui.view

import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatTextView

class TextWithShadow : AppCompatTextView {

    constructor(context: Context) : super(context)
    constructor(context: Context, attrs: AttributeSet) : super(context, attrs)
    constructor(context: Context, attrs: AttributeSet, defStyleAttr: Int) : super(context, attrs, defStyleAttr)

    override fun onDraw(canvas: Canvas) {
        // Dark thumbnail badges already provide contrast. Keep the stronger
        // shadow only for labels drawn directly over unpredictable imagery.
        val passes = if (background == null && shadowRadius > 0f) 7 else 1
        repeat(passes) { super.onDraw(canvas) }
    }
}