package com.github.andreyasadchy.xtra.ui.settings

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.os.Debug
import android.util.Log
import android.view.ContextThemeWrapper
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceManager
import androidx.preference.SeekBarPreference
import androidx.preference.SwitchPreferenceCompat
import androidx.preference.forEach
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.model.ui.SettingsSearchItem
import com.github.andreyasadchy.xtra.ui.player.ChatVisibilityPreferences
import com.github.andreyasadchy.xtra.util.C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchIndexTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = ContextThemeWrapper(instrumentation.targetContext, R.style.DarkTheme)

    @Test
    fun matchesInflatedScreensWithoutWritingDefaults() {
        val name = "settings-index-test-${System.nanoTime()}"
        val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        try {
            for (tv in listOf(false, true)) {
                prefs.edit().clear().apply {
                    if (tv) {
                        putBoolean(C.SETTINGS_DEVELOPER_UNLOCKED, true)
                        putBoolean(C.SETTINGS_DEVELOPER_ENABLED, true)
                        putBoolean(C.KEY_CHAT_OPENED, false)
                        putString("player_background_mode", "inherit_app")
                        putInt("player_background_visibility", 42)
                        putString("chat_badge_size", "21")
                    }
                }.commit()
                val before = prefs.all
                val start = Debug.threadCpuTimeNanos()
                val actual = context.settingsSearchItems(prefs, prefs, translation = tv, television = tv, proximity = !tv)
                val indexNanos = Debug.threadCpuTimeNanos() - start
                assertEquals(before, prefs.all)
                assertTrue(actual.size > 200)
                instrumentation.runOnMainSync {
                    val baseline = Debug.threadCpuTimeNanos()
                    val expected = inflate(name, prefs, tv)
                    val inflateNanos = Debug.threadCpuTimeNanos() - baseline
                    Log.i("SettingsIndexTest", "tv=$tv rows=${actual.size} inflateNs=$inflateNanos indexNs=$indexNanos")
                    assertEquals(expected.map { it.key }, actual.map { it.key })
                    expected.zip(actual).forEach { (old, new) ->
                        assertEquals(old.key, old.copy(title = old.title?.toString(), summary = old.summary?.toString()),
                            new.copy(title = new.title?.toString(), summary = new.summary?.toString()))
                    }
                }
            }
        } finally {
            context.deleteSharedPreferences(name)
        }
    }

    @SuppressLint("RestrictedApi")
    private fun inflate(name: String, prefs: SharedPreferences, tv: Boolean): List<SettingsSearchItem> = buildList {
        val manager = PreferenceManager(context).apply { sharedPreferencesName = name }
        for ((xml, nav, location) in context.searchScreens(developerVisible = tv)) {
            if (!tv && xml == R.xml.chat_translation_preferences) continue
            fun visit(group: PreferenceGroup) {
                group.forEach { p ->
                    if (!p.isVisible || (!tv && p.key in listOf("chat_translation_page", "tv_chat_category")) ||
                        (tv && p.key in listOf("phone_chat_category", C.UI_REVERSE_PORTRAIT, C.POCKET_TOUCH_GUARD))
                    ) return@forEach
                    if (p is PreferenceGroup) return@forEach visit(p)
                    val value = when (p) {
                        is SwitchPreferenceCompat -> {
                            val checked = when (p.key) {
                                C.KEY_CHAT_OPENED_PORTRAIT -> ChatVisibilityPreferences.isOpen(prefs, true)
                                C.KEY_CHAT_OPENED_LANDSCAPE -> ChatVisibilityPreferences.isOpen(prefs, false)
                                else -> p.isChecked
                            }
                            context.getString(if (checked) R.string.enabled_setting else R.string.disabled_setting)
                        }
                        is SeekBarPreference -> p.value.toString()
                        else -> null
                    }
                    add(SettingsSearchItem(nav, location, p.key, p.title, p.summary, value))
                }
            }
            visit(manager.inflateFromResource(context, xml, null))
        }
    }
}
