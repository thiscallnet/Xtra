package com.github.andreyasadchy.xtra.util

import android.content.SharedPreferences
import com.github.andreyasadchy.xtra.ui.following.FollowingTabs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsMigrationTest {
    @Test
    fun currentCaptionIntervalDoesNotReadTheWholePreferenceFile() {
        val key = C.PLAYER_LIVE_CAPTION_PARTIAL_INTERVAL_MS
        val preferences = MemoryPreferences(mutableMapOf(C.SETTINGS_VERSION to C.SETTINGS_SCHEMA_VERSION, key to "750"))
        SettingsMigration.migratePreferences(preferences)
        assertEquals("750", preferences.getString(key, null))
        assertEquals(0, preferences.fullReads)
    }

    @Test
    fun numericCaptionIntervalIsRepairedOnlyOnceEvenAtCurrentSchema() {
        val key = C.PLAYER_LIVE_CAPTION_PARTIAL_INTERVAL_MS
        for (legacy in listOf<Number>(750, 750L, 750f)) {
            val preferences = MemoryPreferences(mutableMapOf(C.SETTINGS_VERSION to C.SETTINGS_SCHEMA_VERSION, key to legacy))
            repeat(2) { SettingsMigration.migratePreferences(preferences) }
            assertEquals("750", preferences.getString(key, null))
            assertEquals(1, preferences.fullReads)
        }
    }

    @Test
    fun `background playback migration never re-enables an explicit legacy opt-out`() {
        val possibleValues = listOf<Boolean?>(null, false, true)
        possibleValues.forEach { normal ->
            possibleValues.forEach { locked ->
                possibleValues.forEach { pipClosed ->
                    possibleValues.forEach { pipLocked ->
                        val expected = normal != false &&
                            locked != false &&
                            pipClosed != false &&
                            pipLocked != false
                        assertEquals(
                            "normal=$normal locked=$locked pipClosed=$pipClosed pipLocked=$pipLocked",
                            expected,
                            SettingsMigration.migratedBackgroundPlayback(
                                normal = normal,
                                locked = locked,
                                pipClosed = pipClosed,
                                pipLocked = pipLocked,
                            ),
                        )
                    }
                }
            }
        }
    }

    @Test
    fun `missing update preference preserves upgrade default and uses fresh install default`() {
        assertFalse(SettingsMigration.migratedUpdateCheckEnabled(existing = null, freshInstall = false))
        assertTrue(SettingsMigration.migratedUpdateCheckEnabled(existing = null, freshInstall = true))
        assertFalse(SettingsMigration.migratedUpdateCheckEnabled(existing = false, freshInstall = true))
        assertTrue(SettingsMigration.migratedUpdateCheckEnabled(existing = true, freshInstall = false))
    }

    @Test
    fun `explicitly disabled chat history is preserved by migration`() {
        val preferences = MemoryPreferences(
            mutableMapOf(
                C.SETTINGS_VERSION to C.SETTINGS_SCHEMA_VERSION,
                C.CHAT_RECENT to false,
            ),
        )

        SettingsMigration.migratePreferences(preferences, freshInstall = false)

        assertTrue(!preferences.isRecentChatHistoryEnabled())
    }

    @Test
    fun `a preference set without a schema marker is still treated as an upgrade`() {
        val preferences = MemoryPreferences(mutableMapOf(C.UI_LANGUAGE to "en"))

        SettingsMigration.migratePreferences(preferences)

        assertFalse(preferences.getBoolean(C.UPDATE_CHECK_ENABLED, true))
    }

    @Test
    fun `schema 25 migration keeps moved following content reachable`() {
        val preferences = MemoryPreferences(
            mutableMapOf(
                C.SETTINGS_VERSION to 25,
                C.UI_FOLLOWING_TABS to "4:1:1,1:0:1,2:0:1,0:0:1,3:1:1",
                C.UI_NAVIGATION_TAB_LIST to "0:0:0,1:1:0,2:1:1,3:0:1",
            ),
        )

        SettingsMigration.migratePreferences(preferences, freshInstall = false)

        val navigation = preferences.getString(C.UI_NAVIGATION_TAB_LIST, null).orEmpty()
        fun navigationEnabled(key: String): Boolean = navigation
            .split(',')
            .first { it.substringBefore(':') == key }
            .split(':')[2] != "0"

        assertTrue(navigationEnabled("0"))
        assertTrue(navigationEnabled("1"))
        assertTrue(navigationEnabled("2"))

        val followingTabs = preferences.getString(C.UI_FOLLOWING_TABS, null)
        assertTrue(FollowingTabs.visibleKeys(followingTabs, showVideos = false).contains("1"))
    }

    @Test
    fun `redesigned target values remain stable when migration is applied again`() {
        val density = SettingsMigration.migratedDensity(null, reducedPadding = true, compactText = false)
        val profile = SettingsMigration.migratedProfilePictureStyle(null, roundUserImage = false)
        val timestamp = SettingsMigration.migratedTimestampFormat("4", alreadyRedesigned = false)

        assertEquals("compact", SettingsMigration.migratedDensity(density, false, false))
        assertEquals("rounded_square", SettingsMigration.migratedProfilePictureStyle(profile, true))
        assertEquals(timestamp, SettingsMigration.migratedTimestampFormat(timestamp, alreadyRedesigned = true))
    }

    @Test
    fun `migration is idempotent for legacy preferences`() {
        val preferences = MemoryPreferences(
            mutableMapOf(
                C.SETTINGS_VERSION to 19,
                C.UI_THEME_REDUCED_PADDING to true,
                C.UI_ROUND_USER_IMAGE to false,
                C.CHAT_TIMESTAMP_FORMAT to "4",
                C.PLAYER_BACKGROUND_AUDIO to false,
                C.PLAYER_BACKGROUND_AUDIO_LOCKED to true,
            ),
        )

        SettingsMigration.migratePreferences(preferences, freshInstall = false)
        val firstState = preferences.getAll()
        SettingsMigration.migratePreferences(preferences, freshInstall = false)

        assertEquals(firstState, preferences.getAll())
        assertEquals(false, preferences.getBoolean(C.SETTINGS_BACKGROUND_PLAYBACK, true))
        assertEquals(false, preferences.getBoolean(C.UPDATE_CHECK_ENABLED, true))
        assertEquals("2", preferences.getString(C.CHAT_TIMESTAMP_FORMAT, null))
    }

    @Test
    fun `reset allowlist excludes account credentials and app data`() {
        assertTrue(SettingsMigration.RESETTABLE_PREFERENCE_KEYS.contains(C.SETTINGS_THEME_MODE))
        assertTrue(SettingsMigration.RESETTABLE_PREFERENCE_KEYS.contains(C.CHAT_ALTERNATE_COLOR))
        assertTrue(SettingsMigration.RESETTABLE_PREFERENCE_KEYS.contains(C.PLAYER_BUFFERING_POPUP))
        assertTrue(SettingsMigration.RESETTABLE_PREFERENCE_KEYS.contains(C.PLAYER_FAST_REWIND))
        assertTrue(SettingsMigration.RESETTABLE_PREFERENCE_KEYS.contains(C.SETTINGS_DEVELOPER_ENABLED))
        assertTrue(
            SettingsMigration.RESETTABLE_PREFERENCE_KEYS.contains(
                C.UPDATE_NOTIFICATION_PERMISSION_PROMPT_SHOWN,
            ),
        )
        assertFalse(SettingsMigration.RESETTABLE_PREFERENCE_KEYS.contains(C.TOKEN))
        assertFalse(SettingsMigration.RESETTABLE_PREFERENCE_KEYS.contains(C.USER_ID))
        assertFalse(SettingsMigration.RESETTABLE_PREFERENCE_KEYS.contains(C.USERNAME))
    }
}

private class MemoryPreferences(
    initialValues: MutableMap<String, Any> = mutableMapOf(),
) : SharedPreferences {
    private val values = initialValues.toMutableMap()

    var fullReads = 0

    override fun getAll(): MutableMap<String, *> {
        fullReads++
        return values.toMutableMap()
    }

    override fun getString(key: String?, defValue: String?): String? =
        (values[key] as String?) ?: defValue

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
        (values[key] as? Set<String>)?.toMutableSet() ?: defValues

    override fun getInt(key: String?, defValue: Int): Int = values[key] as? Int ?: defValue

    override fun getLong(key: String?, defValue: Long): Long = values[key] as? Long ?: defValue

    override fun getFloat(key: String?, defValue: Float): Float = values[key] as? Float ?: defValue

    override fun getBoolean(key: String?, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue

    override fun contains(key: String?): Boolean = values.containsKey(key)

    override fun edit(): SharedPreferences.Editor = Editor()

    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

    private inner class Editor : SharedPreferences.Editor {
        private val changes = mutableMapOf<String, Any?>()
        private var clear = false

        override fun putString(key: String?, value: String?): SharedPreferences.Editor = put(key, value)

        override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor =
            put(key, values?.toMutableSet())

        override fun putInt(key: String?, value: Int): SharedPreferences.Editor = put(key, value)

        override fun putLong(key: String?, value: Long): SharedPreferences.Editor = put(key, value)

        override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = put(key, value)

        override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = put(key, value)

        override fun remove(key: String?): SharedPreferences.Editor {
            if (key != null) changes[key] = null
            return this
        }

        override fun clear(): SharedPreferences.Editor {
            clear = true
            return this
        }

        override fun commit(): Boolean {
            applyChanges()
            return true
        }

        override fun apply() = applyChanges()

        private fun <T> put(key: String?, value: T): SharedPreferences.Editor {
            if (key != null) changes[key] = value
            return this
        }

        private fun applyChanges() {
            if (clear) values.clear()
            changes.forEach { (key, value) ->
                if (value == null) values.remove(key) else values[key] = value
            }
        }
    }
}
