package com.github.andreyasadchy.xtra.ui.settings

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.os.Build
import android.os.Debug
import android.util.Log
import android.view.ContextThemeWrapper
import androidx.navigation.fragment.NavHostFragment
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceManager
import androidx.preference.SeekBarPreference
import androidx.preference.SwitchPreferenceCompat
import androidx.preference.forEach
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.model.ui.SettingsSearchItem
import com.github.andreyasadchy.xtra.ui.player.ChatVisibilityPreferences
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import com.google.android.material.button.MaterialButtonToggleGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class SettingsSearchIndexTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = ContextThemeWrapper(instrumentation.targetContext, R.style.DarkTheme)

    @Test
    fun incrementalSearchMatchesIndependentQueries() {
        val name = "settings-query-${System.nanoTime()}"
        val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        try {
            val items = context.settingsSearchItems(prefs, prefs)
            val index = SettingsSearchIndex(items)
            val reference = SettingsSearchIndex(items)
            val queries = listOf("preview", "chat emotes", "notification", "player gestures", "appearance",
                "subtitle", "playback speed", "stream quality", "chat translation", "xyzzy")
                .flatMap { word -> (1..word.length).map(word::take) }
            for (query in queries + listOf("x", "p", "pr", "pr!", "PR", "p", "p l", "   ", "a", "a a", "a ab", "")) {
                reference.search("")
                assertEquals(query, reference.search(query), index.search(query))
            }
            val first = items.first().copy(title = "Other chat", summary = "size")
            val second = first.copy(title = "Chat")
            val ties = SettingsSearchIndex(listOf(first, second))
            assertEquals(listOf(second, first), ties.search("chat"))
            assertEquals(listOf(first, second), ties.search("chat size"))
        } finally {
            context.deleteSharedPreferences(name)
        }
    }

    @Test
    fun findsOptionsInEveryAppLanguage() {
        val name = "settings-options-${System.nanoTime()}"
        val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        try {
            for (tag in context.resources.getStringArray(R.array.language).drop(1)) {
                val local = context.createConfigurationContext(Configuration(context.resources.configuration).apply {
                    setLocale(Locale.forLanguageTag(tag))
                })
                val index = SettingsSearchIndex(local.settingsSearchItems(prefs, prefs, translation = false, television = false))
                val highlights = index.search("message highlights").map { it.key }
                assertTrue("$tag nested category", "chat_highlight_replies" in highlights)
                assertTrue("$tag sibling outside category", "chat_points_collect" !in highlights)
                assertTrue("$tag flat heading", index.search("content").any { it.key == "ui_saved_tabs_dialog" })
                val navigation = "ui_navigation_tab_list_dialog"
                for (query in listOf(local.getString(R.string.discover), "Discover", "tabs discover", "bottom bar")) {
                    val result = index.search(query).first()
                    assertEquals("$tag $query", navigation, result.key)
                    assertEquals(R.id.browsingTabsFragment, result.navDirections.actionId)
                    assertTrue(result.summary.toString().contains(local.getString(R.string.discover)))
                }
                for (dialog in listOf(C.UI_FOLLOWING_TABS, C.UI_SAVED_TABS, C.UI_GAME_TABS, C.UI_SEARCH_TABS, C.UI_CHANNEL_TABS)) {
                    for (label in local.tabLabels(dialog).values) {
                        assertTrue("$tag $dialog $label", index.search(label).any { it.key == "${dialog}_dialog" })
                    }
                }
                assertTrue(index.search(local.getString(R.string.fullscreen)).any { it.key == "customize_hud" })
                assertTrue(index.search("quality 720p").any { it.key == "player_defaultquality" })
                assertTrue(index.search("Français").any { it.key == "ui_language" })
                val option = local.resources.getStringArray(R.array.playerQualityEntries).last()
                assertTrue(index.search(option).any { it.key == "player_defaultquality" })
                assertTrue(index.search("PiP").any { it.key == "player_picture_in_picture" })
                assertTrue(index.search("chat_translate_target").isEmpty())
                assertTrue(index.search("   ").isEmpty())
                if (tag == "fr") assertEquals(navigation, index.search("decouvrir").first().key)
            }
            assertTrue(prefs.all.isEmpty())
        } finally {
            context.deleteSharedPreferences(name)
        }
    }

    @Test
    fun headphoneSearchShowsTheSelectorWithoutActivatingOverrides() {
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            val key = C.PLAYER_HEADPHONE_OVERRIDES_ENABLED
            val prefs = context.prefs()
            val initialized = prefs.getBoolean(C.PLAYER_HEADPHONE_PROFILE_INITIALIZED, false)
            val enabled = prefs.getBoolean(key, false)
            val result = context.settingsSearchItems().single { it.key == key }
            scenario.onActivity { activity ->
                val host = activity.supportFragmentManager.findFragmentById(R.id.navHostFragment) as NavHostFragment
                activity.searchItem = result.key
                host.navController.navigate(result.navDirections)
                host.childFragmentManager.executePendingTransactions()
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity { activity ->
                val selector = requireNotNull(activity.findViewById<MaterialButtonToggleGroup>(R.id.playbackOutputProfileToggle))
                assertTrue("Output selector must be visible", selector.getGlobalVisibleRect(android.graphics.Rect()))
                assertEquals(R.id.playbackOutputProfileSpeakers, selector.checkedButtonId)
                assertEquals(initialized, prefs.getBoolean(C.PLAYER_HEADPHONE_PROFILE_INITIALIZED, false))
                assertEquals(enabled, prefs.getBoolean(key, false))
            }
        }
    }

    @Test
    fun searchFollowsCapabilitiesEvenWhenTheSettingIsOff() {
        val pipKeys = setOf(C.PLAYER_PICTURE_IN_PICTURE, C.PLAYER_PIP_CHAT, C.PLAYER_KEEP_PLAYING_AFTER_PIP_CLOSED)
        for (pip in listOf(true, false)) for (colors in listOf(true, false)) {
            val keys = context.settingsSearchItems(pip = pip, deviceColors = colors).map { it.key }.toSet()
            assertEquals(if (pip) pipKeys else emptySet(), pipKeys.intersect(keys))
            assertEquals(colors, C.SETTINGS_DEVICE_COLORS in keys)
        }
    }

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
                        putBoolean(C.PLAYER_HEADPHONE_OVERRIDES_ENABLED, true)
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
                assertEquals(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
                    actual.any { it.key == C.NATIVE_ANIMATED_EMOTES })
                instrumentation.runOnMainSync {
                    val baseline = Debug.threadCpuTimeNanos()
                    val expected = inflate(name, prefs, tv)
                    val inflateNanos = Debug.threadCpuTimeNanos() - baseline
                    Log.i("SettingsIndexTest", "tv=$tv rows=${actual.size} inflateNs=$inflateNanos indexNs=$indexNanos")
                    assertEquals(expected.map { it.key }, actual.map { it.key })
                    expected.zip(actual).forEach { (old, new) ->
                        assertEquals(old.key, old.copy(title = old.title?.toString(), summary = old.summary?.toString()),
                            new.copy(title = new.title?.toString(), summary = new.summary?.toString(), keywords = emptyList()))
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
                        (p.key in listOf(C.NATIVE_ANIMATED_EMOTES, C.SETTINGS_DEVICE_COLORS) && Build.VERSION.SDK_INT < Build.VERSION_CODES.S) ||
                        (p.key in listOf(C.PLAYER_PICTURE_IN_PICTURE, C.PLAYER_PIP_CHAT, C.PLAYER_KEEP_PLAYING_AFTER_PIP_CLOSED) &&
                            !context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)) ||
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
                    add(SettingsSearchItem(nav, location, p.key, p.title, if (p.key == "ui_navigation_tab_list_dialog") context.navigationTabSummary() else p.summary, value))
                }
            }
            visit(manager.inflateFromResource(context, xml, null))
        }
    }
}
