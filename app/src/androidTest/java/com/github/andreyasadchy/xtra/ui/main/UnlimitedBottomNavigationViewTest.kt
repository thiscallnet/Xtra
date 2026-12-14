package com.github.andreyasadchy.xtra.ui.main

import android.content.res.Configuration
import android.view.View
import android.view.ContextThemeWrapper
import com.github.andreyasadchy.xtra.R
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UnlimitedBottomNavigationViewTest {

    @Test
    fun shortLandscapeUsesCompactHeightAndRestoresTheTheme() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val view = UnlimitedBottomNavigationView(
                ContextThemeWrapper(ApplicationProvider.getApplicationContext(), R.style.DarkTheme),
            )
            val density = view.resources.displayMetrics.density
            view.minimumHeight = (80 * density + 0.5f).toInt()
            view.setPadding(0, 0, 0, 30)
            repeat(7) { index -> view.menu.add(View.NO_ID, index + 1, index, "Tab $index") }
            view.labelVisibilityMode = com.google.android.material.navigation.NavigationBarView.LABEL_VISIBILITY_UNLABELED
            fun measuredHeight(): Int {
                view.measure(
                    View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.AT_MOST),
                )
                return view.measuredHeight
            }
            val original = measuredHeight()
            val configuration = Configuration(view.resources.configuration)
            configuration.orientation = Configuration.ORIENTATION_LANDSCAPE
            configuration.screenHeightDp = 320
            view.updateHeight(configuration)
            val compact = (52 * view.resources.displayMetrics.density + 0.5f).toInt()
            assertEquals(compact + 30, measuredHeight())
            configuration.orientation = Configuration.ORIENTATION_PORTRAIT
            view.updateHeight(configuration)
            assertEquals(original, measuredHeight())
        }
    }

    @Test
    fun acceptsAndLaysOutMoreThanMaterialMobileLimit() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val view = UnlimitedBottomNavigationView(
                ContextThemeWrapper(ApplicationProvider.getApplicationContext(), R.style.DarkTheme),
            )
            repeat(7) { index ->
                view.menu.add(View.NO_ID, index + 1, index, "Tab $index")
            }

            val width = 1080
            val height = 96
            view.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.AT_MOST),
            )
            view.layout(0, 0, width, view.measuredHeight)

            assertEquals(7, view.menu.size())
            assertEquals(7, view.menuViewGroup.childCount)
        }
    }
}
