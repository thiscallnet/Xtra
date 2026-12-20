package com.github.andreyasadchy.xtra.ui.team

import android.view.View
import android.widget.TextView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TeamTagViewsTest {
    @Test
    fun recycledTagsKeepTheirViewsAndUseTheCurrentLabel() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val parent = ConstraintLayout(instrumentation.targetContext).apply { id = View.generateViewId() }
            val clicked = mutableListOf<String>()
            val views = TeamTagViews(parent) { clicked.add(it) }
            views.bind(listOf("one", "two"))
            val first = parent.getChildAt(1) as TextView
            val second = parent.getChildAt(2) as TextView
            views.bind(listOf("three"))
            assertEquals(View.GONE, second.visibility)
            first.performClick()
            views.bind(emptyList())
            assertEquals(View.GONE, parent.visibility)
            views.bind(listOf("four", "five"))
            assertSame(first, parent.getChildAt(1))
            assertSame(second, parent.getChildAt(2))
            assertEquals(View.VISIBLE, second.visibility)
            second.performClick()
            assertEquals(listOf("three", "five"), clicked)
            assertEquals(3, parent.childCount)
        }
    }
}
