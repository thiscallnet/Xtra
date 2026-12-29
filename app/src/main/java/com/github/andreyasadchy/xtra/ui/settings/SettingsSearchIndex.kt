package com.github.andreyasadchy.xtra.ui.settings

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.content.res.XmlResourceParser
import android.os.Build
import androidx.navigation.NavDirections
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.SettingsNavGraphDirections
import com.github.andreyasadchy.xtra.model.ui.SettingsSearchItem
import com.github.andreyasadchy.xtra.ui.following.overview.FollowingOverviewSections
import com.github.andreyasadchy.xtra.ui.player.ChatVisibilityPreferences
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.PocketTouchGuard
import com.github.andreyasadchy.xtra.util.isTelevision
import com.github.andreyasadchy.xtra.util.prefs
import com.github.andreyasadchy.xtra.util.rawPrefs
import com.google.mlkit.nl.translate.TranslateLanguage
import org.xmlpull.v1.XmlPullParser
import java.util.Locale

internal fun Context.searchScreens(developerVisible: Boolean): List<Triple<Int, NavDirections, String>> {
    fun breadcrumb(vararg labels: String): String = labels.joinToString(" / ")
    return listOf(
        Triple(R.xml.live_notification_preferences, SettingsNavGraphDirections.actionGlobalLiveNotificationSettingsFragment(), getString(R.string.settings_general_notifications)),
        Triple(R.xml.prediction_live_update_preferences, SettingsNavDirections(R.id.predictionLiveUpdateSettingsFragment), breadcrumb(getString(R.string.settings_general_notifications), getString(R.string.settings_live_activities))),
        Triple(R.xml.drops_live_update_preferences, SettingsNavDirections(R.id.dropsLiveUpdateSettingsFragment), breadcrumb(getString(R.string.settings_general_notifications), getString(R.string.settings_live_activities))),
        Triple(R.xml.playback_preferences, SettingsNavGraphDirections.actionGlobalPlayerSettingsFragment(), getString(R.string.settings_section_playback)),
        Triple(R.xml.live_caption_preferences, SettingsNavDirections(R.id.liveCaptionsFragment), breadcrumb(getString(R.string.settings_section_playback), getString(R.string.live_caption_settings))),
        Triple(R.xml.system_media_notification_preferences, SettingsNavDirections(R.id.systemMediaNotificationSettingsFragment), breadcrumb(getString(R.string.settings_section_playback), getString(R.string.settings_background_playback))),
        Triple(R.xml.account_preferences, SettingsNavDirections(R.id.accountSettingsFragment), getString(R.string.settings_home_account_network)),
        Triple(R.xml.app_preferences, SettingsNavDirections(R.id.appSettingsFragment), getString(R.string.settings_section_app)),
        Triple(R.xml.update_search_preferences, SettingsNavGraphDirections.actionGlobalUpdateSettingsFragment(), breadcrumb(getString(R.string.settings_section_app), getString(R.string.settings_general_updates))),
        Triple(R.xml.language_preferences, SettingsNavDirections(R.id.languageSettingsFragment), breadcrumb(getString(R.string.settings_section_app), getString(R.string.settings_language))),
        Triple(R.xml.cache_preferences, SettingsNavDirections(R.id.cacheSettingsFragment), breadcrumb(getString(R.string.settings_section_app), getString(R.string.settings_cached_images))),
        Triple(R.xml.backup_preferences, SettingsNavDirections(R.id.backupSettingsFragment), breadcrumb(getString(R.string.settings_section_app), getString(R.string.settings_backup_restore))),
        Triple(R.xml.about_preferences, SettingsNavDirections(R.id.aboutSettingsFragment), breadcrumb(getString(R.string.settings_section_app), getString(R.string.settings_help_about))),
        Triple(R.xml.theme_preferences, SettingsNavGraphDirections.actionGlobalThemeSettingsFragment(), getString(R.string.settings_section_appearance)),
        Triple(R.xml.display_compatibility_preferences, SettingsNavDirections(R.id.appearanceDisplayCompatibilityFragment), breadcrumb(getString(R.string.settings_section_appearance), getString(R.string.settings_display_compatibility))),
        Triple(R.xml.ui_preferences, SettingsNavGraphDirections.actionGlobalUiSettingsFragment(), getString(R.string.settings_home_browsing)),
        Triple(R.xml.browsing_information_preferences, SettingsNavDirections(R.id.browsingInformationFragment), breadcrumb(getString(R.string.settings_home_browsing), getString(R.string.settings_browsing_streams_videos))),
        Triple(R.xml.browsing_search_preferences, SettingsNavDirections(R.id.browsingSearchFragment), breadcrumb(getString(R.string.settings_home_browsing), getString(R.string.settings_search_history))),
        Triple(R.xml.tabs_preferences, SettingsNavDirections(R.id.browsingTabsFragment), breadcrumb(getString(R.string.settings_home_browsing), getString(R.string.settings_customize_tabs))),
        Triple(R.xml.player_controls_preferences, SettingsNavGraphDirections.actionGlobalPlayerButtonSettingsFragment(), getString(R.string.settings_home_controls)),
        Triple(R.xml.clip_preferences, SettingsNavDirections(R.id.clipSettingsFragment), breadcrumb(getString(R.string.settings_home_controls), getString(R.string.settings_clip_capture))),
        Triple(R.xml.player_seek_preferences, SettingsNavDirections(R.id.playerSeekFragment), breadcrumb(getString(R.string.settings_home_controls), getString(R.string.settings_seek_controls))),
        Triple(R.xml.player_gestures_preferences, SettingsNavDirections(R.id.playerGesturesFragment), breadcrumb(getString(R.string.settings_home_controls), getString(R.string.settings_gestures))),
        Triple(R.xml.player_swipe_controls_preferences, SettingsNavDirections(R.id.playerSwipeControlsFragment), breadcrumb(getString(R.string.settings_home_controls), getString(R.string.settings_gestures), getString(R.string.settings_player_swipe_controls))),
        Triple(R.xml.player_information_preferences, SettingsNavDirections(R.id.playerInformationFragment), breadcrumb(getString(R.string.settings_home_controls), getString(R.string.settings_player_information))),
        Triple(R.xml.chat_preferences, SettingsNavGraphDirections.actionGlobalChatSettingsFragment(), getString(R.string.settings_section_chat)),
        Triple(R.xml.chat_appearance_preferences, SettingsNavDirections(R.id.chatAppearanceFragment), breadcrumb(getString(R.string.settings_section_chat), getString(R.string.settings_chat_appearance_layout))),
        Triple(R.xml.chat_emotes_preferences, SettingsNavDirections(R.id.chatEmotesFragment), breadcrumb(getString(R.string.settings_section_chat), getString(R.string.settings_chat_emotes_badges))),
        Triple(R.xml.chat_features_preferences, SettingsNavDirections(R.id.chatFeaturesFragment), breadcrumb(getString(R.string.settings_section_chat), getString(R.string.settings_chat_features))),
        Triple(R.xml.chat_translation_preferences, SettingsNavDirections(R.id.chatTranslationFragment), breadcrumb(getString(R.string.settings_section_chat), getString(R.string.settings_chat_translation_page))),
        Triple(R.xml.chat_visibility_preferences, SettingsNavDirections(R.id.chatVisibilityFragment), breadcrumb(getString(R.string.settings_section_chat), getString(R.string.settings_chat_messages_interactions))),
        Triple(R.xml.download_preferences, SettingsNavGraphDirections.actionGlobalDownloadSettingsFragment(), getString(R.string.settings_section_downloads)),
        Triple(R.xml.proxy_preferences, SettingsNavDirections(R.id.proxySettingsFragment), breadcrumb(getString(R.string.settings_section_advanced), getString(R.string.settings_network_proxy))),
        Triple(R.xml.debug_preferences, SettingsNavGraphDirections.actionGlobalDebugSettingsFragment(), getString(R.string.settings_section_advanced)),
    ).plus(if (developerVisible) listOf(
        Triple(R.xml.developer_preferences, SettingsNavDirections(R.id.developerSettingsFragment), "Developer options"),
    ) else emptyList())
}

private const val ANDROID = "http://schemas.android.com/apk/res/android"
private const val APP = "http://schemas.android.com/apk/res-auto"

internal fun Context.supportsPlayerPip() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
    packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

internal fun supportsDeviceColors() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

/** Read the compiled resources without constructing Preference trees or persisting their defaults. */
internal fun Context.settingsSearchItems(
    values: SharedPreferences = prefs(),
    summaries: SharedPreferences = rawPrefs(),
    translation: Boolean = Build.SUPPORTED_64_BIT_ABIS.firstOrNull() == "arm64-v8a",
    television: Boolean = isTelevision(),
    proximity: Boolean = PocketTouchGuard.isSupported(this),
    pip: Boolean = supportsPlayerPip(),
    deviceColors: Boolean = supportsDeviceColors(),
): List<SettingsSearchItem> = buildList {
    val developer = values.getBoolean(C.SETTINGS_DEVELOPER_UNLOCKED, false) &&
        values.getBoolean(C.SETTINGS_DEVELOPER_ENABLED, false)
    val enabled = getString(R.string.enabled_setting)
    val disabled = getString(R.string.disabled_setting)
    val english = createConfigurationContext(Configuration(resources.configuration).apply { setLocale(Locale.ENGLISH) })
    val englishLocations = english.searchScreens(developer).associate { it.first to it.third }
    for ((resource, destination, location) in searchScreens(developer)) {
        if (!translation && resource == R.xml.chat_translation_preferences) continue
        resources.getXml(resource).use { xml ->
            var category = emptyList<String>()
            var categoryRowDepth: Int? = null
            var hiddenDepth = Int.MAX_VALUE
            while (xml.next() != XmlPullParser.END_DOCUMENT) {
                if (xml.eventType != XmlPullParser.START_TAG || xml.depth == 1) continue
                if (xml.depth > hiddenDepth) continue
                // Empty categories label following siblings. A category with children
                // labels only those children, even if the first child is hidden.
                if (categoryRowDepth == null) categoryRowDepth = xml.depth
                if (xml.depth < categoryRowDepth) category = emptyList()
                val key = xml.textAttribute(this@settingsSearchItems, "key")?.toString()
                val visible = when (key) {
                    "chat_translation_page" -> translation
                    "phone_chat_category", C.UI_REVERSE_PORTRAIT -> !television
                    "tv_chat_category" -> television
                    C.POCKET_TOUCH_GUARD -> proximity
                    C.PLAYER_PICTURE_IN_PICTURE, C.PLAYER_PIP_CHAT, C.PLAYER_KEEP_PLAYING_AFTER_PIP_CLOSED -> pip
                    C.SETTINGS_DEVICE_COLORS -> deviceColors
                    C.NATIVE_ANIMATED_EMOTES -> android.os.Build.VERSION.SDK_INT >= 31
                    else -> true
                }
                if (!visible || !xml.getAttributeBooleanValue(APP, "isPreferenceVisible", true)) {
                    hiddenDepth = xml.depth
                    continue
                }
                hiddenDepth = Int.MAX_VALUE
                val type = xml.name.substringAfterLast('.')
                if (type == "PreferenceCategory") {
                    category = listOfNotNull(
                        xml.textAttribute(this@settingsSearchItems, "title")?.toString(),
                        xml.textAttribute(english, "title")?.toString(),
                    )
                    categoryRowDepth = null
                    continue
                }
                if (type == "PreferenceScreen") continue
                val value = when (type) {
                    "SwitchPreferenceCompat" -> {
                        val default = xml.getAttributeBooleanValue(ANDROID, "defaultValue", false)
                        val checked = when (key) {
                            C.KEY_CHAT_OPENED_PORTRAIT -> ChatVisibilityPreferences.isOpen(values, true)
                            C.KEY_CHAT_OPENED_LANDSCAPE -> ChatVisibilityPreferences.isOpen(values, false)
                            null -> default
                            else -> values.getBoolean(key, default)
                        }
                        if (checked) enabled else disabled
                    }
                    "SeekBarPreference", "PlaybackDelayPreference" -> {
                        val default = xml.getAttributeIntValue(ANDROID, "defaultValue", 0)
                        (key?.let { values.getInt(it, default) } ?: default).toString()
                    }
                    else -> null
                }
                val keywords = xml.searchKeywords(
                    this@settingsSearchItems, english, key, category, englishLocations.getValue(resource),
                )
                add(SettingsSearchItem(
                    destination, location, key, xml.textAttribute(this@settingsSearchItems, "title"),
                    if (key == "${C.UI_NAVIGATION_TAB_LIST}_dialog") navigationTabSummary()
                    else xml.summary(this@settingsSearchItems, summaries, type, key),
                    value, keywords,
                ))
            }
        }
    }
}

// Include labels from nested editors that do not declare their choices in preference XML.
private val relatedLabels = mapOf(
    C.CHAT_ALTERNATE_COLOR to listOf(R.string.chat_alternating_rows, R.string.settings_color_picker_hex),
    "customize_hud" to listOf(
        R.string.player_buttons, R.string.player_play, R.string.player_pause_action, R.string.player_rewind,
        R.string.player_fast_forward, R.string.player_lock_controls, R.string.player_quality, R.string.fullscreen,
        R.string.settings_player_information, R.string.settings_hud_playback_timeline, R.string.settings_hud_share_setup,
    ),
    "player_swipe_controls" to listOf(R.string.settings_player_swipe_brightness, R.string.volume, R.string.playback_speed),
    "live_caption_page" to listOf(R.string.subtitles, R.string.enable_live_captions),
    "player_live_target_offset" to listOf(R.string.settings_low_latency),
    "chat_points_collect" to listOf(R.string.channel_points),
    "chat_text_size" to listOf(R.string.text_size),
    "player_seek_controls" to listOf(R.string.player_rewind, R.string.player_fast_forward),
    "player_speed_options" to listOf(R.string.playback_speed),
    "account_action" to listOf(R.string.logout_title),
)

private fun XmlResourceParser.searchKeywords(
    local: Context,
    english: Context,
    key: String?,
    category: List<String>,
    englishLocation: String,
): List<String> = buildSet {
    addAll(category)
    add(englishLocation)
    textAttribute(english, "title")?.let { add(it.toString()) }
    textAttribute(english, "summary")?.let { add(it.toString()) }
    val entries = getAttributeResourceValue(ANDROID, "entries", 0)
    for (context in listOf(local, english)) {
        if (entries != 0) addAll(context.resources.getStringArray(entries))
        relatedLabels[key]?.forEach { add(context.getString(it)) }
        if (key?.endsWith("_dialog") == true) {
            val dialog = key.removeSuffix("_dialog")
            addAll(context.tabLabels(dialog).values)
            when (dialog) {
                C.UI_NAVIGATION_TAB_LIST -> add(context.getString(R.string.search_navigation_terms))
                C.UI_FOLLOWING_OVERVIEW_SECTIONS -> FollowingOverviewSections.resolve(null).forEach {
                    add(context.getString(FollowingOverviewSections.titleRes(it.substringBefore(':'))))
                }
            }
        }
    }
    val codes = when (key) {
        "ui_language" -> local.resources.getStringArray(R.array.language).drop(1)
        "chat_translate_target" -> TranslateLanguage.getAllLanguages()
        else -> emptyList()
    }
    for (code in codes) {
        val locale = Locale.forLanguageTag(code)
        add(locale.getDisplayLanguage(locale))
        add(locale.getDisplayLanguage(Locale.ENGLISH))
        add(locale.getDisplayLanguage(local.resources.configuration.locales[0]))
    }
    searchAliases[key]?.let { add(it) }
}.toList()

private fun XmlResourceParser.textAttribute(context: Context, name: String): CharSequence? {
    val resource = getAttributeResourceValue(ANDROID, name, 0)
    return if (resource != 0) context.getText(resource) else getAttributeValue(ANDROID, name)
}

// Match AndroidX list labels and simple summaries. Like PreferenceManager, read these
// from the default preferences only, never from the separate credential store.
private fun XmlResourceParser.summary(
    context: Context,
    preferences: SharedPreferences,
    type: String,
    key: String?,
): CharSequence? {
    val summary = textAttribute(context, "summary")
    val simple = getAttributeBooleanValue(APP, "useSimpleSummaryProvider", false)
    if (!simple && (type != "ListPreference" || summary == null)) return summary
    val default = textAttribute(context, "defaultValue")?.toString()
    val selected = if (key == null) default else preferences.getString(key, default)
    val label = if (type == "ListPreference") {
        val entries = getAttributeResourceValue(ANDROID, "entries", 0)
        val values = getAttributeResourceValue(ANDROID, "entryValues", 0)
        if (entries == 0 || values == 0) null else {
            val index = context.resources.getStringArray(values).indexOfLast { it == selected }
            context.resources.getTextArray(entries).getOrNull(index)
        }
    } else selected
    if (simple) return label?.takeIf { it.isNotEmpty() } ?: context.getText(androidx.preference.R.string.not_set)
    return summary.toString().format(label ?: "")
}
