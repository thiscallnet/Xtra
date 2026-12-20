package com.github.andreyasadchy.xtra.ui.common

import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.ui.view.DirectionalHorizontalScrollView
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StreamTagRebindTest {
    @Test
    fun repeatedBindsOnlyWriteChangedLabelsAndClearStaleTargets() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val context = instrumentation.targetContext
            val scroll = DirectionalHorizontalScrollView(context)
            val container = LinearLayout(context)
            scroll.addView(container)
            var writes = 0
            val labels = List(MAX_STREAM_TAGS) {
                TextView(context).also { container.addView(it) }
            }
            val tags = createStreamTagViews(scroll, container, labels, minimumTouchTargetSizeDp = 48)
            val clicked = mutableListOf<String>()
            tags.setOnTagClickListener { clicked.add(it) }
            val values = listOf("  ") + List(MAX_STREAM_TAGS + 1) { " tag$it " }
            labels.forEach { label -> label.doAfterTextChanged { writes++ } }
            // The previous loop assigned every label on every bind.
            repeat(20) { labels.forEachIndexed { index, label -> label.text = "tag$index" } }
            assertEquals(20 * MAX_STREAM_TAGS, writes)
            labels.forEach { it.text = null }
            writes = 0
            repeat(20) { tags.bind(values) }
            assertEquals(MAX_STREAM_TAGS, writes)
            assertEquals("tag7", labels.last().text.toString())
            tags.bind(listOf("new"))
            tags.touchTargets.first().performClick()
            tags.touchTargets.last().performClick()
            assertEquals(listOf("new"), clicked)
            assertEquals("new", tags.touchTargets.first().contentDescription)
            assertEquals(View.GONE, tags.touchTargets.last().visibility)
            tags.clear()
            tags.clear()
            assertEquals(View.GONE, scroll.visibility)
            assertEquals(2 * MAX_STREAM_TAGS + 1, writes)
        }
    }
}
