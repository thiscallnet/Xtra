package com.github.andreyasadchy.xtra.util

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.github.andreyasadchy.xtra.ui.following.FollowingTabs
import com.github.andreyasadchy.xtra.ui.appearance.DEFAULT_BACKGROUND_VISIBILITY
import com.github.andreyasadchy.xtra.ui.appearance.PlayerBackgroundMode
import com.github.andreyasadchy.xtra.ui.view.GridColumnPreferences
import com.github.andreyasadchy.xtra.util.updater.UpdateCheckFrequency

/**
 * Owns migrations for the settings redesign. The old settings version is
 * still advanced by MainActivity's historical migrations. Each redesigned
 * target is populated only when absent, and representation changes have their
 * own marker so a stale global version cannot reinterpret current values.
 */
object SettingsMigration {

    private const val DEFAULT_SPEEDS = "0.25,0.5,0.75,1.0,1.25,1.5,1.75,2.0,3.0,4.0,8.0"
    private const val DEFAULT_CHAT_WIDTH_PERCENT = 30
    private const val TIMESTAMP_FORMAT_SCHEMA_VERSION = 1
    private const val LEGACY_PLAYER_BACKEND = "player"
    private const val LEGACY_CUSTOM_PLAYBACK_SERVICE = "debug_use_custom_playback_service_v2"

    /** Settings reset deliberately names the keys it owns; authentication and app data are separate. */
    internal val RESETTABLE_PREFERENCE_KEYS by lazy(::resettablePreferenceKeys)

    private fun resettablePreferenceKeys() = setOf(
        C.DOWNLOAD_PLAYLIST_TO_FILE,
        C.DOWNLOAD_WIFI_ONLY,
        C.DOWNLOAD_LIMIT,
        C.DOWNLOAD_STREAM_START_WAIT,
        C.DOWNLOAD_STREAM_END_WAIT,
        C.DOWNLOAD_STORAGE,
        C.DOWNLOAD_SHARED_PATH,
        C.DOWNLOAD_LOCATION,
        C.DOWNLOAD_CHAT,
        C.DOWNLOAD_CHAT_EMOTES,
        C.DOWNLOAD_NOTIFICATION_REQUESTED,
        C.ASPECT_RATIO_LANDSCAPE,
        C.SETTINGS_VERSION,
        C.SETTINGS_THEME_MODE,
        C.SETTINGS_DEVICE_COLORS,
        C.SETTINGS_UI_STYLE,
        C.SETTINGS_DENSITY,
        C.SETTINGS_FONT_FAMILY,
        C.SETTINGS_PROFILE_PICTURE_STYLE,
        C.SETTINGS_TIMESTAMP_FORMAT_VERSION,
        C.SETTINGS_CHAT_ENABLED,
        C.SETTINGS_BACKGROUND_PLAYBACK,
        C.SETTINGS_HTTP_PROXY_ENABLED,
        C.PLAYER_HUD_LAYOUT_V2,
        C.PLAYER_LOW_LATENCY,
        C.PLAYER_AUDIO_DELAY_MS,
        C.PLAYER_DELAYS_LINKED,
        C.PLAYER_VIDEO_DELAY_MS,
        C.PLAYER_VIDEO_DELAY_BLUETOOTH_ONLY,
        C.PLAYER_LIVE_MODE,
        C.PLAYER_BUFFER_MIN,
        C.PLAYER_BUFFER_MAX,
        C.PLAYER_BUFFER_PLAYBACK,
        C.PLAYER_BUFFER_REBUFFER,
        C.PLAYER_LIVE_MIN_SPEED,
        C.PLAYER_LIVE_MAX_SPEED,
        C.PLAYER_LIVE_TARGET_OFFSET,
        C.SETTINGS_PLAYER_SPEED_OPTIONS,
        C.SETTINGS_DEVELOPER_UNLOCKED,
        C.SETTINGS_DEVELOPER_ENABLED,
        C.CLIP_MAX_DURATION_SECONDS,
        C.CLIP_PREVIEW_SEEK_SECONDS,
        C.CLIP_LIBRARY_AUTOPLAY,
        C.CLIP_LIBRARY_SORT,
        C.CHAT_WIDTH_PERCENT,
        C.LANDSCAPE_CHAT_WIDTH,
        C.KEY_CHAT_OPENED,
        C.KEY_CHAT_OPENED_PORTRAIT,
        C.KEY_CHAT_OPENED_LANDSCAPE,
        C.KEY_CHAT_BAR_VISIBLE,
        C.SLEEP_TIMER_MINUTES,
        C.SLEEP_TIMER_TIME,
        C.SLEEP_TIMER_LOCK,
        C.SORT_DEFAULT_GAME_VIDEOS,
        C.SORT_DEFAULT_GAME_CLIPS,
        C.SORT_DEFAULT_CHANNEL_VIDEOS,
        C.SORT_DEFAULT_CHANNEL_CLIPS,
        C.SORT_DEFAULT_FOLLOWED_VIDEOS,
        C.SORT_DEFAULT_FOLLOWED_CHANNELS,
        C.THEME,
        C.PORTRAIT_COLUMN_COUNT,
        C.LANDSCAPE_COLUMN_COUNT,
        *GridColumnPreferences.preferenceKeys.toTypedArray(),
        C.COMPACT_STREAMS,
        C.UI_ROUND_USER_IMAGE,
        C.UI_TRUNCATE_VIEW_COUNT,
        C.UI_BROADCASTERS_COUNT,
        C.UI_START_ON_FOLLOWED,
        C.UI_FOLLOW_DEFAULT_PAGE,
        C.UI_SAVED_DEFAULT_PAGE,
        C.UI_LANGUAGE,
        C.UI_CUTOUT_MODE,
        C.UI_DRAW_BEHIND_CUTOUTS,
        C.UI_REVERSE_PORTRAIT,
        C.POCKET_TOUCH_GUARD,
        C.UI_FOLLOW_BUTTON,
        C.UI_ACTIVATE_NOTIFICATIONS_WHEN_FOLLOWING,
        C.UI_UPTIME,
        C.UI_TAGS,
        C.UI_SCROLL_TOP,
        C.UI_BOOKMARK_TIME_LEFT,
        C.UI_DEFAULT_PAGE,
        C.UI_NAVIGATION_TABS,
        C.UI_NAVIGATION_TAB_LIST,
        C.UI_FOLLOWING_TABS,
        C.UI_STREAM_SORT,
        C.UI_SAVED_TABS,
        C.UI_CHANNEL_TABS,
        C.UI_GAME_TABS,
        C.UI_SEARCH_TABS,
        C.UI_SEARCH_SHOW_CATEGORIES,
        C.UI_NAME_DISPLAY,
        C.UI_STORE_RECENT_SEARCHES,
        C.UI_THEME_ROUNDED_CORNERS,
        C.UI_THEME_REDUCED_PADDING,
        C.UI_THEME_COMPACT_TEXT,
        C.UI_THEME_FOLLOW_SYSTEM,
        C.UI_THEME_DARK_ON,
        C.UI_THEME_DARK_OFF,
        C.PLAYER_DOUBLE_TAP,
        C.PLAYER_PAUSE,
        C.PLAYER_MINIMIZE,
        C.PLAYER_DOWNLOAD,
        C.PLAYER_FOLLOW,
        C.PLAYER_SLEEP,
        C.PLAYER_ASPECT,
        C.PLAYER_SPEED_BUTTON,
        C.PLAYER_SETTINGS,
        C.PLAYER_RESTART,
        C.PLAYER_SEEK_LIVE,
        C.PLAYER_CLIP_BUTTON,
        C.PLAYER_MODE,
        C.PLAYER_SUBTITLES,
        C.PLAYER_CHAT_BAR_TOGGLE,
        C.PLAYER_CHAT_TOGGLE,
        C.PLAYER_FULLSCREEN,
        C.PLAYER_VIEWER_ICON,
        C.PLAYER_CHANNEL,
        C.PLAYER_TITLE,
        C.PLAYER_CATEGORY,
        C.PLAYER_VOLUME_BUTTON,
        C.PLAYER_AUDIO_COMPRESSOR_BUTTON,
        C.PLAYER_GAMES_BUTTON,
        C.PLAYER_VIEWER_LIST,
        C.PLAYER_MENU,
        C.PLAYER_MENU_QUALITY,
        C.PLAYER_MENU_SPEED,
        C.PLAYER_MENU_VIEWER_LIST,
        C.PLAYER_MENU_GAMES,
        C.PLAYER_MENU_BOOKMARK,
        C.PLAYER_MENU_DOWNLOAD,
        C.PLAYER_MENU_SHARE,
        C.PLAYER_MENU_FIND_VOD,
        C.PLAYER_MENU_SLEEP,
        C.PLAYER_MENU_ASPECT,
        C.PLAYER_MENU_VOLUME,
        C.PLAYER_MENU_SUBTITLES,
        C.PLAYER_MENU_CHAT_BAR,
        C.PLAYER_MENU_CHAT_TOGGLE,
        C.PLAYER_MENU_CHAT_DISCONNECT,
        C.PLAYER_MENU_RESTART,
        C.PLAYER_MENU_RELOAD_EMOTES,
        C.PLAYER_MENU_VIDEO_INFO,
        C.PLAYER_USE_VIDEO_POSITIONS,
        C.PLAYER_DEFAULT_QUALITY,
        C.PLAYER_DEFAULT_CELLULAR_QUALITY,
        C.PLAYER_DEFAULT_METERED_WIFI_QUALITY,
        C.PLAYER_QUALITY,
        C.PLAYER_VOLUME,
        C.PLAYER_SPEED,
        C.PLAYER_SPEED_LIST,
        C.PLAYER_AUDIO_COMPRESSOR,
        C.PLAYER_SUBTITLES_ENABLED,
        C.PLAYER_LIVE_CAPTIONS,
        C.PLAYER_LIVE_CAPTION_ENGINE,
        C.PLAYER_LIVE_CAPTION_PARTIAL_INTERVAL_MS,
        C.PLAYER_LIVE_CAPTION_BACKGROUND,
        C.PLAYER_LIVE_CAPTION_BACKGROUND_COLOR,
        C.PLAYER_LIVE_CAPTION_FONT,
        C.PLAYER_LIVE_CAPTION_FONT_SIZE,
        C.PLAYER_LIVE_CAPTION_OPACITY,
        C.PLAYER_LIVE_CAPTION_ANIMATION_MS,
        C.PLAYER_LIVE_CAPTION_HOLD_SECONDS,
        C.PLAYER_LIVE_CAPTION_PRESENTATION_DELAY_MS,
        C.PLAYER_LIVE_CAPTION_TEXT_OFFSET_SECONDS,
        C.PLAYER_LIVE_CAPTION_TEXT_COLOR,
        C.PLAYER_LIVE_CAPTION_POSITION_CENTER_X,
        C.PLAYER_LIVE_CAPTION_POSITION_CENTER_Y,
        C.PLAYER_REWIND,
        C.PLAYER_FORWARD,
        C.PLAYER_FAST_REWIND,
        C.PLAYER_BACKGROUND_PLAYBACK,
        C.PLAYER_PICTURE_IN_PICTURE,
        C.PLAYER_KEEP_PLAYING_AFTER_PIP_CLOSED,
        C.PLAYER_BACKGROUND_AUDIO,
        C.PLAYER_BACKGROUND_AUDIO_LOCKED,
        C.PLAYER_BACKGROUND_AUDIO_PIP_CLOSED,
        C.PLAYER_BACKGROUND_AUDIO_PIP_LOCKED,
        C.PLAYER_AUTO_RECOVER_STREAMS,
        C.PLAYER_KEEP_PLAYING_AFTER_TASK_REMOVED,
        C.PLAYER_AUDIO_FOCUS,
        C.PLAYER_HEADPHONE_OVERRIDES_ENABLED,
        C.PLAYER_HEADPHONE_PROFILE_INITIALIZED,
        C.PLAYER_HEADPHONE_BACKGROUND_PLAYBACK,
        C.PLAYER_HEADPHONE_KEEP_PLAYING_AFTER_TASK_REMOVED,
        C.PLAYER_HEADPHONE_AUDIO_FOCUS,
        C.PLAYER_ROUNDED_CORNER_PADDING,
        C.PLAYER_MOVE_FREELY,
        C.PLAYER_KEEP_CHAT_OPEN,
        C.PLAYER_VAFT_ENABLED,
        C.PLAYER_VAFT_PLAYBACK_PRIORITY,
        C.PLAYER_HIDE_VAFT_OUTPUT,
        C.PLAYER_VAFT_AD_PREVIEW,
        C.PLAYER_VAFT_AD_PREVIEW_X,
        C.PLAYER_VAFT_AD_PREVIEW_Y,
        C.PLAYER_BUFFERING_POPUP,
        C.PLAYER_LIVE_REWIND,
        C.PLAYER_PROXY,
        C.PLAYER_STREAM_PROXY,
        C.PLAYER_PROXY_URL,
        C.PLAYER_STREAM_HEADERS,
        C.PLAYER_SHOW_UPTIME,
        C.MULTIVIEW_RAIDS,
        C.PROXY_PLAYBACK_ACCESS_TOKEN,
        C.PROXY_MULTIVARIANT_PLAYLIST,
        C.PROXY_MEDIA_PLAYLIST,
        C.PROXY_HOST,
        C.PROXY_PORT,
        C.PROXY_USER,
        C.PROXY_PASSWORD,
        C.ANIMATED_EMOTES,
        C.CHAT_INPUT_EMOTES,
        C.CHAT_USERNAME_RECOMMENDATIONS,
        C.CHAT_SIZE_MODIFIER,
        C.CHAT_BACKGROUND_ENABLED,
        C.CHAT_BACKGROUND_URI,
        C.CHAT_BACKGROUND_VISIBILITY,
        C.CHAT_MESSAGE_TEXT_COLOR,
        C.CHAT_METADATA_TEXT_COLOR,
        C.APP_BACKGROUND_ENABLED,
        C.APP_BACKGROUND_URI,
        C.APP_BACKGROUND_VISIBILITY,
        C.LIVE_NOTIFICATION_RICH_CONTENT,
        C.LIVE_NOTIFICATION_SHOW_PREVIEW,
        C.LIVE_NOTIFICATION_SHOW_AVATAR,
        C.LIVE_NOTIFICATION_SHOW_TITLE,
        C.LIVE_NOTIFICATION_SHOW_CATEGORY,
        C.LIVE_NOTIFICATION_SHOW_VIEWERS,
        C.LIVE_NOTIFICATION_PREVIEW_METERED,
        C.LIVE_NOTIFICATION_WATCH_ACTION,
        C.LIVE_NOTIFICATION_CHAT_ACTION,
        C.SYSTEM_MEDIA_CONTROLS_ENABLED,
        C.SYSTEM_MEDIA_ARTWORK_SOURCE,
        C.SYSTEM_MEDIA_ARTWORK_DEFAULT_MIGRATED,
        C.SYSTEM_MEDIA_SHOW_TITLE,
        C.SYSTEM_MEDIA_SHOW_CATEGORY,
        C.SYSTEM_MEDIA_SHOW_SEEK_BUTTONS,
        C.SYSTEM_MEDIA_SHOW_GO_LIVE,
        C.PREDICTION_TRACKING_ENABLED,
        C.PREDICTION_AUTO_TRACK_AFTER_VOTE,
        C.PREDICTION_REQUEST_PROMOTED,
        C.PREDICTION_NOTIFY_RESOLVED,
        C.PREDICTION_STATUS_CHIP_TEXT,
        C.DROPS_TRACKING_ENABLED,
        C.DROPS_AUTO_TRACK_ACTIVE,
        C.DROPS_REQUEST_PROMOTED,
        C.DROPS_NOTIFY_COMPLETED,
        C.DROPS_STATUS_CHIP_TEXT,
        C.CHAT_BUBBLE_ENABLED,
        C.CHAT_BUBBLE_AUTO_EXPAND,
        C.CHAT_BUBBLE_SHOW_UNREAD,
        C.CHAT_BUBBLE_SHOW_PREVIEW,
        C.CHAT_BUBBLE_KEEP_OPEN,
        C.PREDICTION_LIVE_UPDATE_SNAPSHOT,
        C.PREDICTION_LIVE_UPDATE_RESULT_ID,
        C.DROPS_LIVE_UPDATE_SNAPSHOT,
        C.DROPS_LIVE_UPDATE_RESULT_ID,
        C.PLAYER_BACKGROUND_MODE,
        C.PLAYER_BACKGROUND_URI,
        C.PLAYER_BACKGROUND_VISIBILITY,
        C.PLAYER_MESSAGE_TEXT_COLOR,
        C.PLAYER_METADATA_TEXT_COLOR,
        C.APPEARANCE_MIGRATION_VERSION,
        C.CHAT_TEXT_SIZE,
        C.CHAT_ALTERNATING_ROWS,
        C.CHAT_ALTERNATE_COLOR,
        C.CHAT_ALTERNATE_URI,
        C.CHAT_EDGE_PADDING,
        C.CHAT_EMOTE_SIZE,
        C.CHAT_BADGE_SIZE,
        C.CHAT_RANDOM_COLOR,
        C.CHAT_THEME_ADAPTED_USERNAME_COLOR,
        C.CHAT_BOLD_NAMES,
        C.CHAT_ZERO_WIDTH,
        C.CHAT_FIRST_MSG_VISIBILITY,
        C.CHAT_TIMESTAMPS,
        C.CHAT_TIMESTAMP_FORMAT,
        C.CHAT_RECENT,
        C.CHAT_SCROLLBACK_LIMIT,
        C.CHAT_THREAD_DOCK,
        C.CHAT_THREAD_FOCUS,
        C.CHAT_BELOW_COUNT,
        C.CHAT_TRANSLATE,
        C.CHAT_TRANSLATE_TARGET,
        C.CHAT_SHOW_USER_NOTICE,
        C.CHAT_SHOW_CLEAR_MSG,
        C.CHAT_SHOW_CLEAR_CHAT,
        C.CHAT_MODERATION_DISPLAY,
        C.CHAT_ENABLE_STV,
        C.CHAT_ENABLE_BTTV,
        C.CHAT_ENABLE_FFZ,
        C.CHAT_DISABLE,
        C.CHAT_POINTS_COLLECT,
        C.CHAT_POINTS_NOTIFY,
        C.CHAT_RAIDS_SHOW,
        C.CHAT_RAIDS_AUTO_SWITCH,
        C.CHAT_POLLS_SHOW,
        C.CHAT_PREDICTIONS_SHOW,
        C.CHAT_PREDICTIONS_RESULT_DURATION,
        C.CHAT_SYSTEM_MESSAGE_EMOTES,
        C.CHAT_SHOW_PAINTS,
        C.CHAT_SHOW_BADGES,
        C.CHAT_SHOW_STV_BADGES,
        C.CHAT_SHOW_PERSONAL_EMOTES,
        C.TOKEN_X_DEVICE_ID,
        C.TOKEN_RANDOM_DEVICE_ID,
        C.TOKEN_PLAYER_TYPE,
        C.TOKEN_PLAYER_TYPE_VIDEO,
        C.TOKEN_INCLUDE_TOKEN_STREAM,
        C.TOKEN_INCLUDE_TOKEN_VIDEO,
        C.TOKEN_SUPPORTED_CODECS,
        C.TOKEN_SKIP_VIDEO_ACCESS_TOKEN,
        C.TOKEN_SKIP_CLIP_ACCESS_TOKEN,
        C.GQL_CLIENT_ID,
        C.GQL_REDIRECT,
        C.UPDATE_URL,
        C.UPDATE_CHECK_ENABLED,
        C.UPDATE_CHECK_FREQUENCY,
        C.UPDATE_NOTIFICATION_PERMISSION_PROMPT_SHOWN,
        C.UPDATE_USE_BROWSER,
        C.UPDATE_AVAILABLE_VERSION,
        C.UPDATE_AVAILABLE_TITLE,
        C.UPDATE_AVAILABLE_BODY,
        C.UPDATE_AVAILABLE_URL,
        C.UPDATE_AVAILABLE_PUBLISHED_AT,
        C.UPDATE_AVAILABLE_DOWNLOAD_URL,
        C.UPDATE_AVAILABLE_ASSET_NAME,
        C.UPDATE_AVAILABLE_SIZE,
        C.UPDATE_RELEASE_HISTORY,
        C.UPDATE_RELEASE_HISTORY_COMPLETE,
        C.UPDATE_IGNORED_VERSION,
        C.UPDATE_DOWNLOADED_VERSION,
        C.UPDATE_DOWNLOAD_ID,
        C.UPDATE_DOWNLOAD_FILE,
        C.UPDATE_NOT_NOW_VERSION,
        C.UPDATE_NOT_NOW_UNTIL,
        C.LIVE_NOTIFICATIONS_ENABLED,
        C.LIVE_NOTIFICATIONS_MODE,
        C.LIVE_NOTIFICATION_LAST_RUN,
        C.LIVE_NOTIFICATION_LAST_SUCCESS,
        C.LIVE_NOTIFICATION_LAST_ERROR,
        C.LIVE_NOTIFICATION_LAST_ERROR_AT,
        C.LIVE_NOTIFICATION_LAST_COVERAGE,
        C.LIVE_NOTIFICATION_LAST_REASON,
        C.LIVE_NOTIFICATION_LAST_API,
        C.LIVE_NOTIFICATION_LAST_EVENT_COUNT,
        C.LIVE_NOTIFICATION_LAST_REVOCATION,
        C.LIVE_NOTIFICATION_LAST_REVOCATION_AT,
        C.LIVE_NOTIFICATION_LAST_SYNC_SUCCESS,
        C.LIVE_NOTIFICATION_LAST_SYNC_ATTEMPT,
        C.LIVE_NOTIFICATION_LAST_SETUP_ATTEMPT,
        C.LIVE_NOTIFICATION_LAST_SETUP_SUCCESS,
        C.LIVE_NOTIFICATION_LAST_SETUP_ERROR_AT,
        C.LIVE_NOTIFICATION_LAST_SETUP_API,
        C.LIVE_NOTIFICATION_CACHED_CHANNEL_COUNT,
        C.LIVE_NOTIFICATION_ENABLE_FAILURE_STAGE,
        C.LIVE_NOTIFICATION_ENABLE_FAILURE_REASON,
        C.LIVE_NOTIFICATION_ENABLE_FAILURE_OPERATION,
        C.LIVE_NOTIFICATION_ENABLE_FAILURE_STATUS,
        C.LIVE_NOTIFICATION_ENABLE_FAILURE_EXCEPTION,
        C.LIVE_NOTIFICATION_ENABLE_FAILURE_MESSAGE,
        C.LIVE_NOTIFICATION_BASELINE_INITIALIZED,
        C.WATCH_STREAK_PROTECTION_ENABLED,
        C.WATCH_STREAK_MINIMUM,
        C.WATCH_STREAK_INITIALIZED,
        C.WATCH_STREAK_OBSERVED_IDS,
        C.WATCH_STREAK_STATE_ACCOUNT_ID,
        C.NETWORK_LIBRARY,
        LEGACY_PLAYER_BACKEND,
        C.DEBUG_CHAT_FULL_MSG,
        C.DEBUG_API_COMMANDS,
        C.DEBUG_API_CHAT_MESSAGES,
        C.DEBUG_WEBSOCKET_INFO,
        LEGACY_CUSTOM_PLAYBACK_SERVICE,
        C.DEBUG_EVENT_SUB_CHAT,
        C.DEBUG_PLAYER_MENU_PLAYLIST_TAGS,
        "delete_recent_searches",
        "clear_stream_start_history",
        C.UI_RECENTLY_OFFLINE_WINDOW_HOURS,
        "delete_video_positions",
        "import_app_downloads",
        "player_disable_background_video",
        "player_use_background_audio_track",
        "player_background_audio_pip_closed",
        "player_background_audio_pip_locked",
        "player_keep_screen_on_when_paused",
        "player_audio_focus",
        "player_handle_audio_becoming_noisy",
        C.PLAYER_LOW_LATENCY,
        "chat_limit",
        "chat_recent_limit",
        "chat_recent_messages_url",
        "chat_image_library",
        "chat_use_webp",
        "chat_image_quality",
        "chat_use_websocket",
        "chat_use_ssl",
        "chat_pubsub_enabled",
        "chat_stv_live_updates",
        "request_local_network_permission",
        "download_concurrent_limit",
        "download_stream_live_check",
        "download_stream_offline_check",
        "sleep_timer_use_time_picker",
        "admin_settings",
        "validate_tokens",
    )

    fun resetUserPreferences(context: Context) {
        listOf(C.APP_BACKGROUND_URI, C.PLAYER_BACKGROUND_URI, C.CHAT_ALTERNATE_URI, C.CHAT_BACKGROUND_URI).forEach { key ->
            context.rawPrefs().getString(key, null)?.let { value ->
                runCatching {
                    context.contentResolver.releasePersistableUriPermission(
                        android.net.Uri.parse(value),
                        android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                }
            }
        }
        context.rawPrefs().edit {
            RESETTABLE_PREFERENCE_KEYS.forEach(::remove)
            putBoolean(C.LIVE_NOTIFICATIONS_ENABLED, false)
            putBoolean(C.SETTINGS_DEVELOPER_UNLOCKED, false)
            putBoolean(C.SETTINGS_DEVELOPER_ENABLED, false)
            remove(C.SETTINGS_VERSION)
        }
        migrate(context, freshInstall = true)
    }

    fun migrate(context: Context, freshInstall: Boolean? = null): Boolean {
        migratePreferences(context.rawPrefs(), freshInstall)
        migrateProxyCredentials(context)
        return synchronizeLandscapeChatWidth(context)
    }

    private fun migrateProxyCredentials(context: Context) {
        val legacy = context.rawPrefs()
        val keys = listOf(C.PROXY_HOST, C.PROXY_PORT, C.PROXY_USER, C.PROXY_PASSWORD)
        if (keys.none(legacy::contains)) return
        context.proxyPrefs().edit {
            keys.forEach { key ->
                // A restored legacy preferences file is authoritative for the
                // proxy values it contains; write through the Keystore wrapper.
                legacy.getString(key, null)?.let { putString(key, it) }
            }
        }
        legacy.edit {
            keys.forEach(::remove)
        }
    }

    /** Keeps the player-facing pixel value in sync with the percentage setting. */
    fun synchronizeLandscapeChatWidth(context: Context, percentage: Int? = null): Boolean {
        val preferences = context.rawPrefs()
        val chatWidthPercent = percentage
            ?: preferences.getInt(C.CHAT_WIDTH_PERCENT, DEFAULT_CHAT_WIDTH_PERCENT)
        val displayMetrics = context.resources.displayMetrics
        val landscapePixels =
            (maxOf(displayMetrics.widthPixels, displayMetrics.heightPixels) * (chatWidthPercent / 100f)).toInt()
        if (preferences.getInt(C.LANDSCAPE_CHAT_WIDTH, 0) == landscapePixels) return false

        preferences.edit {
            putInt(C.LANDSCAPE_CHAT_WIDTH, landscapePixels)
        }
        return true
    }

    internal fun migratePreferences(preferences: SharedPreferences, freshInstall: Boolean? = null) {
        // Schema 27 briefly wrote this ListPreference as an Int for some
        // upgraded installs. Repair the representation even when the schema
        // marker already says current; AndroidX ListPreference requires a
        // String and reads the raw SharedPreferences value directly.
        normalizeCaptionIntervalPreference(preferences)
        // The alternate-stream default applies to every install without a saved choice.
        // The separate output-hiding preference must not disable source switching.
        if (!preferences.contains(C.PLAYER_VAFT_ENABLED)) {
            preferences.edit { putBoolean(C.PLAYER_VAFT_ENABLED, true) }
        }
        // "Compact for followed channels only" was removed; Compact now applies to every stream list.
        if (preferences.getString(C.COMPACT_STREAMS, null) == "followed") {
            preferences.edit { putString(C.COMPACT_STREAMS, "all") }
        }
        if (!preferences.contains(C.CHAT_RECENT)) {
            // chat_history_preferences.xml enables recent history by default. Seed the
            // key here because this app does not initialize PreferenceManager defaults.
            preferences.edit {
                putBoolean(C.CHAT_RECENT, C.CHAT_RECENT_DEFAULT)
            }
        }
        migrateAppearancePreferences(preferences)
        if (!preferences.contains(C.PLAYER_LIVE_MODE)) {
            preferences.edit {
                putString(
                    C.PLAYER_LIVE_MODE,
                    if (preferences.getBoolean(C.PLAYER_LOW_LATENCY, C.DEFAULT_PLAYER_LOW_LATENCY)) {
                        C.PLAYER_LIVE_MODE_MINIMUM_DELAY
                    } else {
                        C.PLAYER_LIVE_MODE_NORMAL
                    },
                )
            }
        }
        // Continuity was the previous default. AndroidX can persist that ListPreference
        // default when the settings screen is first opened, so update it once for existing
        // installs as well as changing the XML/code fallback. Users can still choose it again.
        if (!preferences.getBoolean(C.PLAYER_VAFT_PLAYBACK_PRIORITY_DEFAULT_MIGRATED, false)) {
            val previousPriority = preferences.getString(C.PLAYER_VAFT_PLAYBACK_PRIORITY, null)
            preferences.edit {
                if (previousPriority == C.VAFT_PRIORITY_CONTINUITY) {
                    putString(C.PLAYER_VAFT_PLAYBACK_PRIORITY, C.VAFT_PRIORITY_LIVE)
                }
                putBoolean(C.PLAYER_VAFT_PLAYBACK_PRIORITY_DEFAULT_MIGRATED, true)
            }
        }
        // Apply the new artwork default once, including already-current installs.
        // Save the marker with the value so later user choices survive migration.
        if (!preferences.getBoolean(C.SYSTEM_MEDIA_ARTWORK_DEFAULT_MIGRATED, false)) {
            preferences.edit {
                putString(C.SYSTEM_MEDIA_ARTWORK_SOURCE, C.SYSTEM_MEDIA_ARTWORK_STREAM_PREVIEW)
                putBoolean(C.SYSTEM_MEDIA_ARTWORK_DEFAULT_MIGRATED, true)
            }
        }
        if (preferences.getInt(C.SETTINGS_VERSION, 0) >= C.SETTINGS_SCHEMA_VERSION) return
        val isFreshInstall = freshInstall ?: inferFreshInstall(preferences)

        preferences.edit {
            migrateTheme(preferences)
            if (!preferences.contains(C.SETTINGS_DENSITY)) {
                putString(
                    C.SETTINGS_DENSITY,
                    migratedDensity(
                        current = null,
                        reducedPadding = preferences.getBoolean(C.UI_THEME_REDUCED_PADDING, false),
                        compactText = preferences.getBoolean(C.UI_THEME_COMPACT_TEXT, false),
                    ),
                )
            }
            if (!preferences.contains(C.SETTINGS_PROFILE_PICTURE_STYLE)) {
                putString(
                    C.SETTINGS_PROFILE_PICTURE_STYLE,
                    migratedProfilePictureStyle(
                        current = null,
                        roundUserImage = preferences.getBoolean(C.UI_ROUND_USER_IMAGE, true),
                    ),
                )
            }

            if (!preferences.contains(C.SETTINGS_CHAT_ENABLED)) {
                putBoolean(C.SETTINGS_CHAT_ENABLED, !preferences.getBoolean(C.CHAT_DISABLE, false))
            }
            if (!preferences.contains(C.SETTINGS_BACKGROUND_PLAYBACK)) {
                putBoolean(
                    C.SETTINGS_BACKGROUND_PLAYBACK,
                    migratedBackgroundPlayback(
                        normal = preferences.optionalBoolean(C.PLAYER_BACKGROUND_AUDIO),
                        locked = preferences.optionalBoolean(C.PLAYER_BACKGROUND_AUDIO_LOCKED),
                        pipClosed = preferences.optionalBoolean(C.PLAYER_BACKGROUND_AUDIO_PIP_CLOSED),
                        pipLocked = preferences.optionalBoolean(C.PLAYER_BACKGROUND_AUDIO_PIP_LOCKED),
                    ),
                )
            }
            remove(C.PLAYER_BACKGROUND_AUDIO)
            remove(C.PLAYER_BACKGROUND_AUDIO_LOCKED)
            remove(C.PLAYER_BACKGROUND_AUDIO_PIP_CLOSED)
            remove(C.PLAYER_BACKGROUND_AUDIO_PIP_LOCKED)
            remove(C.PLAYER_BACKGROUND_PLAYBACK)
            if (!preferences.contains(C.SETTINGS_HTTP_PROXY_ENABLED)) {
                putBoolean(
                    C.SETTINGS_HTTP_PROXY_ENABLED,
                    !preferences.getString(C.PROXY_HOST, null).isNullOrBlank() &&
                        preferences.getString(C.PROXY_PORT, null)?.toIntOrNull() != null
                )
            }

            if (!preferences.contains(C.UPDATE_CHECK_ENABLED)) {
                putBoolean(C.UPDATE_CHECK_ENABLED, migratedUpdateCheckEnabled(null, isFreshInstall))
            }
            putString(
                C.UPDATE_CHECK_FREQUENCY,
                UpdateCheckFrequency.fromPreference(
                    preferences.getString(C.UPDATE_CHECK_FREQUENCY, null),
                ).preferenceValue,
            )
            // Custom update endpoints and browser installs are no longer supported.
            remove(C.UPDATE_URL)
            remove(C.UPDATE_USE_BROWSER)

            if (preferences.getString(C.PLAYER_DEFAULT_QUALITY, null) == "chat_only") {
                putString(C.PLAYER_DEFAULT_QUALITY, "auto")
            }
            if (preferences.getString(C.PLAYER_DEFAULT_CELLULAR_QUALITY, null) == "chat_only") {
                putString(C.PLAYER_DEFAULT_CELLULAR_QUALITY, "auto")
            }

            // The experimental A/B selector was removed in favor of Moonshine-only
            // captions. Set the new default only when no interval was stored.
            if (preferences.contains("player_live_caption_engine")) {
                // This is a ListPreference, so Android stores its value as a String.
                // Writing an Int here makes PreferenceFragmentCompat throw a
                // ClassCastException when it later reads the preference.
                if (!preferences.contains(C.PLAYER_LIVE_CAPTION_PARTIAL_INTERVAL_MS)) {
                    putString(C.PLAYER_LIVE_CAPTION_PARTIAL_INTERVAL_MS, "1000")
                }
            }
            remove("player_live_caption_engine")

            val oldDownloadLimit = preferences.getInt(C.DOWNLOAD_LIMIT, 2)
            putInt(C.DOWNLOAD_LIMIT, oldDownloadLimit.coerceIn(1, 4))

            migrateTimestampFormat(preferences)

            if (!preferences.contains(C.SETTINGS_PLAYER_SPEED_OPTIONS)) {
                val speeds = preferences.getString(C.PLAYER_SPEED_LIST, null)
                    ?.split('\n')
                    ?.mapNotNull { it.trim().toDoubleOrNull() }
                    ?.filter { it > 0.0 && it <= 16.0 }
                    ?.distinct()
                    ?.joinToString(",")
                    ?.takeIf { it.isNotBlank() }
                    ?: DEFAULT_SPEEDS
                putString(C.SETTINGS_PLAYER_SPEED_OPTIONS, speeds)
            }

            val storedFollowingTabs = preferences.getString(C.UI_FOLLOWING_TABS, null)
            val legacyFollowingTabs = storedFollowingTabs ?: LEGACY_DEFAULT_FOLLOWING_TABS
            val migratedFollowingTabs = FollowingTabs.migrateStoredPreference(storedFollowingTabs)
            val migratedNavigationTabs = migrateFollowingNavigationReachability(
                existing = preferences.getString(C.UI_NAVIGATION_TAB_LIST, null),
                enableOverview = FollowingTabs.legacyMovedTabEnabled(legacyFollowingTabs, FollowingTabs.LEGACY_OVERVIEW) == true,
                enableBrowse = FollowingTabs.legacyMovedTabEnabled(legacyFollowingTabs, FollowingTabs.LEGACY_CHANNELS) == true,
            )
            val effectiveNavigationTabs = migratedNavigationTabs ?: C.DEFAULT_NAVIGATION_TAB_LIST
            val followingTabs = if (navigationTabEnabled(effectiveNavigationTabs, "2")) {
                FollowingTabs.ensureLiveTabEnabled(migratedFollowingTabs)
            } else {
                migratedFollowingTabs
            }
            followingTabs?.let {
                putString(C.UI_FOLLOWING_TABS, it)
            }
            if (migratedNavigationTabs != null && migratedNavigationTabs != preferences.getString(C.UI_NAVIGATION_TAB_LIST, null)) {
                putString(C.UI_NAVIGATION_TAB_LIST, migratedNavigationTabs)
            }

            if (preferences.getString(C.UI_NAVIGATION_TAB_LIST, null) == LEGACY_NAVIGATION_TABS) {
                putString(C.UI_NAVIGATION_TAB_LIST, C.DEFAULT_NAVIGATION_TAB_LIST)
            }
            if (preferences.getString(C.UI_NAVIGATION_TAB_LIST, null) == PRE_CLIPS_NAVIGATION_TABS) {
                putString(C.UI_NAVIGATION_TAB_LIST, C.DEFAULT_NAVIGATION_TAB_LIST)
            }

            // The old startup toggle was a second default-page mechanism. Fold its
            // intent into the navigation editor only when no edited tab layout exists.
            val oldStartupValue = preferences.getString(C.UI_START_ON_FOLLOWED, null)
            if (!preferences.contains(C.UI_NAVIGATION_TAB_LIST) && oldStartupValue != null) {
                legacyStartupNavigationTab(oldStartupValue)?.let { defaultTab ->
                    putString(C.UI_NAVIGATION_TAB_LIST, navigationTabsWithDefault(defaultTab))
                }
            }
            remove(C.UI_START_ON_FOLLOWED)
            remove(C.PROXY_MEDIA_PLAYLIST)
            remove(C.THEME)
            remove(C.UI_THEME_FOLLOW_SYSTEM)
            remove(C.UI_THEME_DARK_ON)
            remove(C.UI_THEME_DARK_OFF)
            remove(C.UI_THEME_REDUCED_PADDING)
            remove(C.UI_THEME_COMPACT_TEXT)

            putInt(C.SETTINGS_VERSION, C.SETTINGS_SCHEMA_VERSION)
        }
    }

    private fun migrateAppearancePreferences(preferences: SharedPreferences) {
        if (preferences.getInt(C.APPEARANCE_MIGRATION_VERSION, 0) >= 1) return

        val oldBackgroundKeysPresent = preferences.contains(C.CHAT_BACKGROUND_URI) ||
            preferences.contains(C.CHAT_BACKGROUND_ENABLED) ||
            preferences.contains(C.CHAT_BACKGROUND_VISIBILITY)
        preferences.edit {
            if (!preferences.contains(C.PLAYER_BACKGROUND_URI)) {
                preferences.getString(C.CHAT_BACKGROUND_URI, null)?.let {
                    putString(C.PLAYER_BACKGROUND_URI, it)
                }
            }
            if (!preferences.contains(C.PLAYER_BACKGROUND_VISIBILITY) &&
                preferences.contains(C.CHAT_BACKGROUND_VISIBILITY)
            ) {
                putInt(
                    C.PLAYER_BACKGROUND_VISIBILITY,
                    preferences.getInt(C.CHAT_BACKGROUND_VISIBILITY, DEFAULT_BACKGROUND_VISIBILITY),
                )
            }
            if (!preferences.contains(C.PLAYER_BACKGROUND_MODE) && oldBackgroundKeysPresent) {
                putString(
                    C.PLAYER_BACKGROUND_MODE,
                    if (preferences.getBoolean(C.CHAT_BACKGROUND_ENABLED, false)) {
                        PlayerBackgroundMode.CUSTOM.preferenceValue
                    } else {
                        PlayerBackgroundMode.OFF.preferenceValue
                    },
                )
            }
            if (!preferences.contains(C.PLAYER_MESSAGE_TEXT_COLOR)) {
                preferences.getString(C.CHAT_MESSAGE_TEXT_COLOR, null)?.let {
                    putString(C.PLAYER_MESSAGE_TEXT_COLOR, it)
                }
            }
            if (!preferences.contains(C.PLAYER_METADATA_TEXT_COLOR)) {
                preferences.getString(C.CHAT_METADATA_TEXT_COLOR, null)?.let {
                    putString(C.PLAYER_METADATA_TEXT_COLOR, it)
                }
            }
            remove(C.CHAT_BACKGROUND_ENABLED)
            remove(C.CHAT_BACKGROUND_URI)
            remove(C.CHAT_BACKGROUND_VISIBILITY)
            remove(C.CHAT_MESSAGE_TEXT_COLOR)
            remove(C.CHAT_METADATA_TEXT_COLOR)
            putInt(C.APPEARANCE_MIGRATION_VERSION, 1)
        }
    }

    private fun normalizeCaptionIntervalPreference(preferences: SharedPreferences) {
        // getAll copies the entire preferences map. Only legacy numeric values
        // need the untyped lookup on the startup path.
        try {
            preferences.getString(C.PLAYER_LIVE_CAPTION_PARTIAL_INTERVAL_MS, null)
            return
        } catch (_: ClassCastException) {
            // Recover Int, Long and Float values written by older versions.
        }
        val storedValue = preferences.all[C.PLAYER_LIVE_CAPTION_PARTIAL_INTERVAL_MS]
        if (storedValue is Number) {
            preferences.edit {
                putString(
                    C.PLAYER_LIVE_CAPTION_PARTIAL_INTERVAL_MS,
                    storedValue.toInt().toString(),
                )
            }
        }
    }

    internal fun migratedBackgroundPlayback(
        normal: Boolean?,
        locked: Boolean?,
        pipClosed: Boolean?,
        pipLocked: Boolean?,
    ): Boolean {
        // A lossy migration must not turn any explicit legacy opt-out back on.
        // An empty list retains the old defaults, which enabled background audio.
        return listOf(normal, locked, pipClosed, pipLocked).all { it != false }
    }

    internal fun migratedUpdateCheckEnabled(existing: Boolean?, freshInstall: Boolean): Boolean =
        existing ?: freshInstall

    internal fun migratedDensity(
        current: String?,
        reducedPadding: Boolean,
        compactText: Boolean,
    ): String = current ?: if (reducedPadding || compactText) "compact" else "comfortable"

    internal fun migratedProfilePictureStyle(current: String?, roundUserImage: Boolean): String =
        current ?: if (roundUserImage) "round" else "rounded_square"

    internal fun migratedTimestampFormat(value: String?, alreadyRedesigned: Boolean): String {
        val numericValue = value?.toIntOrNull()
        if (alreadyRedesigned) {
            return normalizedTimestampFormat(value)
        }
        return when (numericValue) {
            0, 1 -> "0"
            2, 3 -> "1"
            4, 5 -> "2"
            6, 7 -> "3"
            else -> "0"
        }
    }

    private fun SharedPreferences.Editor.migrateTimestampFormat(preferences: SharedPreferences) {
        val storedVersion = preferences.getInt(C.SETTINGS_TIMESTAMP_FORMAT_VERSION, 0)
        if (storedVersion >= TIMESTAMP_FORMAT_SCHEMA_VERSION) {
            if (!preferences.contains(C.CHAT_TIMESTAMP_FORMAT)) {
                putString(C.CHAT_TIMESTAMP_FORMAT, "0")
            } else {
                val currentValue = preferences.getString(C.CHAT_TIMESTAMP_FORMAT, null)
                val normalizedValue = normalizedTimestampFormat(currentValue)
                if (currentValue != normalizedValue) {
                    putString(C.CHAT_TIMESTAMP_FORMAT, normalizedValue)
                }
            }
            return
        }

        // CHAT_TIMESTAMP_FORMAT kept its key while its value set changed. The
        // dedicated marker is written in the same editor transaction as the
        // converted value, so a current-format value is never guessed from the
        // global settings schema on a later migration pass.
        putString(
            C.CHAT_TIMESTAMP_FORMAT,
            migratedTimestampFormat(
                value = preferences.getString(C.CHAT_TIMESTAMP_FORMAT, null),
                alreadyRedesigned = false,
            ),
        )
        putInt(C.SETTINGS_TIMESTAMP_FORMAT_VERSION, TIMESTAMP_FORMAT_SCHEMA_VERSION)
    }

    private fun normalizedTimestampFormat(value: String?): String =
        value?.toIntOrNull()?.takeIf { it in 0..3 }?.toString() ?: "0"

    private fun SharedPreferences.optionalBoolean(key: String): Boolean? =
        if (contains(key)) getBoolean(key, true) else null

    private fun inferFreshInstall(preferences: SharedPreferences): Boolean = preferences.all.isEmpty()

    internal fun legacyStartupNavigationTab(value: String?): String? = when (value) {
        "0", "1" -> "2" // Always and When logged in both expressed an intent to land on Following.
        "2" -> null // Never: preserve the existing/default navigation destination.
        else -> null
    }

    private fun navigationTabsWithDefault(defaultTab: String): String =
        "0:${if (defaultTab == "0") "1" else "0"}:1," +
            "4:${if (defaultTab == "4") "1" else "0"}:1," +
            "1:${if (defaultTab == "1") "1" else "0"}:1," +
            "2:${if (defaultTab == "2") "1" else "0"}:1," +
            "3:${if (defaultTab == "3") "1" else "0"}:1"

    private const val LEGACY_NAVIGATION_TABS = "0:0:1,1:1:1,2:0:1,3:0:1"
    private const val PRE_CLIPS_NAVIGATION_TABS = "1:1:1,2:0:1,0:0:1,3:0:0"
    private const val LEGACY_DEFAULT_FOLLOWING_TABS = "4:1:1,1:0:1,2:0:1,0:0:1,3:0:1"

    private fun migrateFollowingNavigationReachability(
        existing: String?,
        enableOverview: Boolean,
        enableBrowse: Boolean,
    ): String? {
        if (existing == null) return null
        val defaultEntries = C.DEFAULT_NAVIGATION_TAB_LIST.split(',')
        val knownKeys = defaultEntries.mapTo(hashSetOf()) { it.substringBefore(':') }
        val entries = existing.split(',')
            .filter { entry ->
                val parts = entry.split(':')
                parts.size == 3 && parts[0] in knownKeys
            }
            .distinctBy { it.substringBefore(':') }
            .toMutableList()

        defaultEntries.forEachIndexed { index, defaultEntry ->
            if (entries.none { it.substringBefore(':') == defaultEntry.substringBefore(':') }) {
                entries.add(index.coerceAtMost(entries.size), defaultEntry)
            }
        }

        fun enable(key: String, shouldEnable: Boolean) {
            if (!shouldEnable) return
            val index = entries.indexOfFirst { it.substringBefore(':') == key }
            if (index < 0) return
            val parts = entries[index].split(':').toMutableList()
            parts[2] = "1"
            entries[index] = parts.joinToString(":")
        }

        enable("1", enableOverview)
        enable("0", enableBrowse)
        return entries.joinToString(",")
    }

    private fun navigationTabEnabled(serialized: String, key: String): Boolean = serialized
        .split(',')
        .firstOrNull { it.substringBefore(':') == key }
        ?.split(':')
        ?.getOrNull(2) != "0"

    private fun SharedPreferences.Editor.migrateTheme(preferences: SharedPreferences) {
        if (!preferences.contains(C.SETTINGS_THEME_MODE)) {
            val modeAndColors = when {
                preferences.getBoolean(C.UI_THEME_FOLLOW_SYSTEM, false) -> "system,false"
                preferences.getString(C.THEME, null) == null &&
                    !preferences.contains(C.UI_THEME_DARK_ON) &&
                    !preferences.contains(C.UI_THEME_DARK_OFF) -> "system,false"
                preferences.getString(C.THEME, null) in setOf("4", "5", "6") -> {
                    val mode = when (preferences.getString(C.THEME, null)) {
                        "4" -> "dark"
                        "5" -> "light"
                        else -> "amoled"
                    }
                    "$mode,true"
                }
                preferences.getString(C.THEME, null) == "1" -> "amoled,false"
                preferences.getString(C.THEME, null) == "2" -> "light,false"
                preferences.getString(C.THEME, null) == "3" -> "dark,false"
                preferences.getString(C.THEME, null) == "7" -> "dark,false"
                preferences.getString(C.THEME, null) == "8" -> "amoled,false"
                else -> "dark,false"
            }.split(',')
            putString(C.SETTINGS_THEME_MODE, modeAndColors[0])
            putBoolean(C.SETTINGS_DEVICE_COLORS, modeAndColors[1].toBoolean())
        } else if (!preferences.contains(C.SETTINGS_DEVICE_COLORS)) {
            // A partially migrated/current preference set may already have the
            // new mode but not its companion toggle. Preserve the mode and add
            // the production-safe default without reinterpreting legacy theme data.
            putBoolean(C.SETTINGS_DEVICE_COLORS, false)
        }
    }

}
