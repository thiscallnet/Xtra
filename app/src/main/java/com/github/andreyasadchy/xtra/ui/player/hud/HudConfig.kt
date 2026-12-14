package com.github.andreyasadchy.xtra.ui.player.hud

enum class HudElementId {
    STREAM_INFO,
    TIMELINE,
    TIME_STATUS,

    SEEK_BACK,
    PLAY_PAUSE,
    SEEK_FORWARD,

    FOLLOW,
    QUALITY,
    ASPECT_RATIO,

    VOLUME,
    CLIP,
    CAPTIONS,
    CHAT,
    FULLSCREEN,
    MORE,

    INTERACTION_LOCK,
    MINIMIZE,
    DOWNLOAD,
    SPEED,
    CHAPTERS,
    RESTART,
    GO_LIVE,
    AUDIO_MODE,
    AUDIO_COMPRESSOR,
    CHAT_INPUT,
    SLEEP_TIMER,
    CAST,
}

enum class HudPivot {
    CENTER,
    TOP_START,
    BOTTOM_CENTER,
}

enum class HudProfileMode {
    DEFAULT,
    CUSTOM,
}

enum class HudOrientation {
    PORTRAIT,
    LANDSCAPE,
}

enum class HudTimelineTimePosition {
    LEFT,
    RIGHT,
}

fun parseHudTimelineTimePosition(value: String?): HudTimelineTimePosition =
    if (value.equals("right", ignoreCase = true)) {
        HudTimelineTimePosition.RIGHT
    } else {
        // The compact player puts the live status beside the left-hand time
        // label. Keep an explicit "right" preference working, but make the
        // new-player default match that layout even before preferences have
        // materialized their XML default.
        HudTimelineTimePosition.LEFT
    }

data class HudPlacement(
    val enabled: Boolean,
    val x: Float,
    val y: Float,
    val scale: Float,
    /** Follows the responsive action row until the user moves the control. */
    val autoArrange: Boolean = false,
    /** Keeps edge-aligned status text attached to layout-end as its width changes. */
    val anchorToEnd: Boolean = false,
    /** Physical alignment above the scrub target, independent of the current text width. */
    val timeDock: HudEditorHorizontalAlignment? = null,
    val timeLiftDp: Int = 0,
    /** Position-only edits can keep Stream Info sized to the responsive top row. */
    val useDefaultMetadataWidth: Boolean = false,
)

/**
 * The policy used for controls that are not explicitly present in a sparse
 * CUSTOM profile. This is separate from the config schema version so shipped
 * defaults can evolve without changing an existing user's HUD.
 */
object HudDefaultPolicy {
    const val LEGACY_V2 = 2
    const val COMPACT_PHONE_V3 = 3
    const val RESPONSIVE_COMPLETE_V4 = 4
    const val FIXED_PLAYER_CHROME_V5 = 5
    /** Shares one bottom row between the time label and the bottom controls. */
    const val ALIGNED_TIME_ROW_V6 = 6
    const val CURRENT = ALIGNED_TIME_ROW_V6

    fun sanitize(value: Int, fallback: Int): Int = when (value) {
        LEGACY_V2, COMPACT_PHONE_V3, RESPONSIVE_COMPLETE_V4, FIXED_PLAYER_CHROME_V5,
        ALIGNED_TIME_ROW_V6 -> value
        else -> fallback
    }
}

/**
 * A separate marker records whether the one-time repair for pre-V5 layouts
 * has run. The default policy can keep evolving without re-writing a user's
 * CUSTOM profile after this migration has completed.
 */
object HudConfigMigration {
    const val INITIAL = 0
    const val FIXED_PLAYER_CHROME_V5 = 1
    const val SPLIT_FIXED_TIMELINE = 2
    const val CURRENT = SPLIT_FIXED_TIMELINE

    fun apply(config: PlayerHudConfig): PlayerHudConfig {
        if (config.migrationVersion >= CURRENT) return config
        return config.copy(
            portrait = migrateProfile(config.portrait),
            landscape = migrateProfile(config.landscape),
            vodPortrait = config.vodPortrait?.let(::migrateProfile),
            vodLandscape = config.vodLandscape?.let(::migrateProfile),
            migrationVersion = CURRENT,
        )
    }

    private fun migrateProfile(profile: HudProfile): HudProfile = when (profile.mode) {
        HudProfileMode.DEFAULT -> profile.copy(
            placements = emptyMap(),
            placementOrder = emptyList(),
            defaultPolicyVersion = HudDefaultPolicy.CURRENT,
        )
        HudProfileMode.CUSTOM -> profile.copy(
            // The progress line is fixed player chrome, not a user placement.
            // Drop its old coordinates while preserving every real control.
            placements = profile.placements.filterKeys { !HudElementRegistry.isSystemChrome(it) },
            // This repair adopts the policy that shipped with it. Later policy
            // changes must not re-flow a user's sparse CUSTOM profile.
            defaultPolicyVersion = HudDefaultPolicy.FIXED_PLAYER_CHROME_V5,
        )
    }
}

data class HudProfile(
    val mode: HudProfileMode,
    val globalScale: Float,
    val placements: Map<HudElementId, HudPlacement>,
    val defaultPolicyVersion: Int = HudDefaultPolicy.CURRENT,
    /** Most recently positioned controls get first choice of space. */
    val placementOrder: List<HudElementId> = emptyList(),
    val snapToGuides: Boolean = true,
)

internal fun HudProfile.placeFirst(id: HudElementId, placement: HudPlacement): HudProfile = copy(
    mode = HudProfileMode.CUSTOM,
    placements = placements + (id to placement),
    placementOrder = listOf(id) + (placementOrder - id),
)

data class PlayerHudConfig(
    val version: Int = 2,
    val portrait: HudProfile,
    val landscape: HudProfile,
    val migrationVersion: Int = HudConfigMigration.CURRENT,
    // Older v2 setups have one profile per orientation. A missing VOD
    // profile inherits it until either mode is edited for that orientation.
    val vodPortrait: HudProfile? = null,
    val vodLandscape: HudProfile? = null,
) {
    fun withProfile(orientation: HudOrientation, playback: HudPlayback, value: HudProfile): PlayerHudConfig {
        if (value == profile(orientation, playback)) return this
        val live = playback == HudPlayback.LIVE
        return when (orientation) {
            HudOrientation.PORTRAIT -> if (live) copy(portrait = value, vodPortrait = vodPortrait ?: portrait)
                else copy(vodPortrait = value)
            HudOrientation.LANDSCAPE -> if (live) copy(landscape = value, vodLandscape = vodLandscape ?: landscape)
                else copy(vodLandscape = value)
        }
    }
}

enum class HudPlayback {
    LIVE, VOD;

    val controls: Set<HudElementId> by lazy {
        HudElementRegistry.activeIds - when (this) {
            LIVE -> setOf(HudElementId.SPEED, HudElementId.CHAPTERS)
            VOD -> setOf(HudElementId.GO_LIVE, HudElementId.RESTART, HudElementId.CHAT_INPUT, HudElementId.TIME_STATUS)
        }
    }
}

fun PlayerHudConfig.profile(orientation: HudOrientation, playback: HudPlayback = HudPlayback.LIVE): HudProfile =
    when (orientation) {
        HudOrientation.PORTRAIT -> if (playback == HudPlayback.LIVE) portrait else vodPortrait ?: portrait
        HudOrientation.LANDSCAPE -> if (playback == HudPlayback.LIVE) landscape else vodLandscape ?: landscape
    }

internal fun hudPreviewWidth(width: Int, height: Int, orientation: HudOrientation): Int {
    val short = minOf(width, height)
    val long = maxOf(width, height)
    return if (orientation == HudOrientation.LANDSCAPE) minOf(long, short * 16 / 9) else short
}

enum class HudTemplate {
    CLASSIC, COMPACT, MINIMAL;

    fun create(playback: HudPlayback): HudProfile {
        val classic = HudProfile(HudProfileMode.DEFAULT, 1f, emptyMap())
        if (this == CLASSIC) return classic
        val profile = if (this == COMPACT) classic.copy(globalScale = .85f) else {
            val essentials = setOf(HudElementId.PLAY_PAUSE, HudElementId.TIME_STATUS, HudElementId.MORE,
                HudElementId.FULLSCREEN, HudElementId.INTERACTION_LOCK)
            val hidden = (HudDefaultLayout.defaultEnabledElements() - essentials).associateWith {
                HudPlacement(false, .5f, .5f, 1f)
            }
            classic.copy(mode = HudProfileMode.CUSTOM, placements = hidden)
        }
        return if (playback == HudPlayback.LIVE) profile.placeFirst(
            HudElementId.TIME_STATUS,
            HudPlacement(true, .5f, 1f, 1f, timeDock = HudEditorHorizontalAlignment.CENTER),
        ) else profile
    }
}

object PlayerHudDefaults {
    fun config(): PlayerHudConfig = PlayerHudConfig(
        portrait = HudProfile(HudProfileMode.DEFAULT, 1f, emptyMap()),
        landscape = HudProfile(HudProfileMode.DEFAULT, 1f, emptyMap()),
    )
}
