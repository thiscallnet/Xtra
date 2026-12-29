package com.github.andreyasadchy.xtra.ui.settings

import android.content.res.Configuration
import android.view.ContextThemeWrapper
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.descendants
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.model.ui.SettingsDragListItem
import com.github.andreyasadchy.xtra.ui.chat.v2.ChatMessageTextViewTestActivity
import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsNavigationPreviewTest {
    @Test
    fun overflowAndSearchFollowWindowAndRailPolicy() {
        ActivityScenario.launch(ChatMessageTextViewTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val container = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    val padding = (32 * resources.displayMetrics.density).toInt()
                    setPadding(padding, padding, padding, padding)
                }
                activity.root.addView(container)
                fun preview(width: Int, smallest: Int, tv: Boolean, empty: Boolean = false) {
                    val config = Configuration(activity.resources.configuration).apply {
                        screenWidthDp = width
                        smallestScreenWidthDp = smallest
                        uiMode = (uiMode and Configuration.UI_MODE_TYPE_MASK.inv()) or
                            if (tv) Configuration.UI_MODE_TYPE_TELEVISION else Configuration.UI_MODE_TYPE_NORMAL
                    }
                    val context = ContextThemeWrapper(activity.createConfigurationContext(config), R.style.DarkTheme)
                    val names = listOf("Following", "Overview", "Discover", "Browse")
                    val items = listOf("2", "1", "4", "0").mapIndexed { index, key ->
                        SettingsDragListItem(key, names[index], index == 0, !empty, topBar = !empty)
                    }
                    val view = SettingsLayoutPreview(context, items, SettingsLayoutPreview.Mode.NAVIGATION)
                    val icons = view.descendants.mapNotNull { it.contentDescription?.toString() }.toList()
                    val labels = view.descendants.filterIsInstance<TextView>().map { it.text.toString() }.toList()
                    val search = context.getString(R.string.search)
                    when {
                        empty -> assertEquals(if (tv) listOf(search, search) else listOf(search), icons)
                        tv -> assertEquals(listOf(search) + names + search, icons)
                        smallest >= 600 -> assertEquals(listOf(search) + names, icons)
                        else -> {
                            val count = if (width == 320) 1 else 2
                            assertEquals(names.reversed().take(count), icons)
                            assertEquals(names.dropLast(count) + search, labels.filter { it in names || it == search })
                        }
                    }
                    if (!empty && (width == 320 || width == 600 || tv)) {
                        container.addView(view, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    }
                }
                preview(320, 320, false)
                preview(360, 320, false)
                preview(600, 600, false)
                preview(960, 540, true)
                preview(360, 320, false, empty = true)
                preview(600, 600, false, empty = true)
                preview(960, 540, true, empty = true)
                assertEquals(false, usesNavigationRail(false, 599))
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            if (InstrumentationRegistry.getArguments().getString("inspectNavigation") == "true") {
                Thread.sleep(15000)
            }
        }
    }
}
