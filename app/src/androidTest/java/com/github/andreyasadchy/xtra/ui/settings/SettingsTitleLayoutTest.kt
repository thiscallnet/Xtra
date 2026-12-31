package com.github.andreyasadchy.xtra.ui.settings

import android.content.res.Configuration
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.preference.Preference
import androidx.preference.PreferenceManager
import androidx.preference.PreferenceViewHolder
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.R
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsTitleLayoutTest {
    @Test fun completeColumnAndDownloadTitlesFitWithIconsAndLargeText() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext
        instrumentation.runOnMainSync {
            for (language in listOf("en", "de", "sk", "ar")) {
                for (scale in listOf(1f, 1.5f)) {
                    val config = Configuration(app.resources.configuration).apply {
                        setLocale(Locale.forLanguageTag(language))
                        fontScale = scale
                    }
                    val context = ContextThemeWrapper(app.createConfigurationContext(config), R.style.ExpressiveLightTheme)
                    context.theme.applyStyle(R.style.ModernPreferenceTheme, true)
                    val manager = PreferenceManager(context).apply {
                        sharedPreferencesName = "title-layout-${System.nanoTime()}"
                    }
                    try {
                        for ((xml, key) in listOf(
                            R.xml.ui_preferences to "columnsLandscape",
                            R.xml.download_preferences to "download_playlist_to_file",
                        )) {
                            val screen = manager.inflateFromResource(context, xml, null)
                            val pref = requireNotNull(screen.findPreference<Preference>(key))
                            pref.setIcon(SettingsIcons.forSetting(key))
                            val inflater = LayoutInflater.from(context)
                            val row = inflater.inflate(pref.layoutResource, null)
                            val widget = row.findViewById<ViewGroup>(android.R.id.widget_frame)
                            if (pref.widgetLayoutResource != 0) inflater.inflate(pref.widgetLayoutResource, widget)
                            else widget?.visibility = View.GONE
                            pref.onBindViewHolder(PreferenceViewHolder.createInstanceForTests(row))
                            for (dp in listOf(360, 411)) {
                                val width = ((dp - 32) * context.resources.displayMetrics.density).toInt()
                                row.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), 0)
                                row.layout(0, 0, width, row.measuredHeight)
                                val title = row.findViewById<TextView>(android.R.id.title)
                                val layout = title.layout
                                val case = "$language $scale $key $dp"
                                assertTrue(case, layout.lineCount > 0)
                                assertEquals(case, title.text.length, layout.getLineEnd(layout.lineCount - 1))
                                for (i in 0 until layout.lineCount) assertEquals(case, 0, layout.getEllipsisCount(i))
                                assertTrue(case, title.bottom <= row.height)
                            }
                        }
                    } finally {
                        context.deleteSharedPreferences(manager.sharedPreferencesName)
                    }
                }
            }
        }
    }
}
