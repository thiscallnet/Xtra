package com.github.andreyasadchy.xtra.ui.settings

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.preference.PreferenceManager
import androidx.preference.PreferenceViewHolder
import androidx.preference.SwitchPreferenceCompat
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.util.AdaptiveLiveLoadControl
import com.github.andreyasadchy.xtra.util.AdaptiveLivePlaybackController
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.LivePlaybackPolicies
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FastRewindTest {
    @SuppressLint("RestrictedApi")
    @Test fun seekSwitchDefaultsOnAndPersistsBothChoices() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = ContextThemeWrapper(instrumentation.targetContext, R.style.DarkTheme)
        val name = "fast-rewind-${System.nanoTime()}"
        val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        try {
            instrumentation.runOnMainSync {
                fun setting(): SwitchPreferenceCompat {
                    val manager = PreferenceManager(context).apply { sharedPreferencesName = name }
                    return requireNotNull(manager.inflateFromResource(context, R.xml.player_seek_preferences, null)
                        .findPreference<SwitchPreferenceCompat>(C.PLAYER_FAST_REWIND))
                }
                assertTrue(setting().isChecked)
                for (enabled in listOf(false, true)) {
                    setting().isChecked = enabled
                    assertEquals(enabled, prefs.getBoolean(C.PLAYER_FAST_REWIND, !enabled))
                    assertEquals(enabled, setting().isChecked)
                }
            }
        } finally {
            context.deleteSharedPreferences(name)
        }
    }

    @SuppressLint("RestrictedApi")
    @Test fun longTranslationsFitBesideTheSwitch() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext
        instrumentation.runOnMainSync {
            for (language in listOf("de", "pl", "sk", "ar")) {
                val config = Configuration(app.resources.configuration).apply {
                    setLocale(Locale.forLanguageTag(language))
                    fontScale = 1f
                }
                val context = ContextThemeWrapper(app.createConfigurationContext(config), R.style.DarkTheme)
                context.theme.applyStyle(R.style.PreferenceTheme, true)
                val manager = PreferenceManager(context).apply { sharedPreferencesName = "rewind-layout-${System.nanoTime()}" }
                val pref = requireNotNull(manager.inflateFromResource(context, R.xml.player_seek_preferences, null)
                    .findPreference<SwitchPreferenceCompat>(C.PLAYER_FAST_REWIND))
                context.deleteSharedPreferences(manager.sharedPreferencesName)
                val inflater = LayoutInflater.from(context)
                val row = inflater.inflate(pref.layoutResource, null)
                inflater.inflate(pref.widgetLayoutResource, row.findViewById<ViewGroup>(android.R.id.widget_frame))
                pref.onBindViewHolder(PreferenceViewHolder.createInstanceForTests(row))
                val width = (390 * context.resources.displayMetrics.density).toInt()
                row.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), 0)
                row.layout(0, 0, width, row.measuredHeight)
                for (id in listOf(android.R.id.title, android.R.id.summary)) {
                    val text = row.findViewById<TextView>(id)
                    val last = text.layout.lineCount - 1
                    assertEquals(language, 0, text.layout.getEllipsisCount(last))
                    assertEquals(language, text.text.length, text.layout.getLineEnd(last))
                }
            }
        }
    }

    @Test fun keepsKeyframesForMainPlaybackOnlyWhenEnabled() {
        val policy = LivePlaybackPolicies.NORMAL
        val control = AdaptiveLiveLoadControl(AdaptiveLivePlaybackController(policy), policy)
        val primary = PlayerId("primary")
        for (enabled in listOf(false, true, false)) {
            control.fastRewindEnabled = enabled
            assertEquals(if (enabled) 12_000_000L else 0L, control.getBackBufferDurationUs(primary))
            assertEquals(enabled, control.retainBackBufferFromKeyframe(primary))
            assertEquals(0L, control.getBackBufferDurationUs(PlayerId.PRELOAD))
            assertFalse(control.retainBackBufferFromKeyframe(PlayerId.PRELOAD))
        }
    }
}
