package com.github.andreyasadchy.xtra.ui.player.hud

object HudDefaultLayout {
    const val NORMAL_EDGE_PADDING = 12f
    const val TV_EDGE_PADDING = 48f
    const val SPACING = 4f
    fun metadataWidth(orientation: HudOrientation): Float =
        if (orientation == HudOrientation.PORTRAIT) 280f else 420f

    const val COMPACT_HORIZONTAL_PADDING = 4f
    const val COMPACT_VERTICAL_PADDING = 4f
    const val COMPACT_BOTTOM_VISUAL_CLEARANCE = 8f
    const val DEFAULT_BOTTOM_CONTROL_SIZE = 48f
    const val TIMELINE_TOUCH_TARGET_HEIGHT = 48f
    // The live thumb extends 7dp above the line. Leave another 5dp of air.
    const val LIVE_LINE_CLEARANCE = 12f
    const val MAX_TIME_LIFT = 48
    fun bottomClearance(live: Boolean) = if (live) LIVE_LINE_CLEARANCE else TIMELINE_TOUCH_TARGET_HEIGHT
    fun edgeInset(safe: HudRect, density: Float) =
        (if (safe.height < 260f * density) COMPACT_HORIZONTAL_PADDING else NORMAL_EDGE_PADDING) * density
    const val TRANSPORT_GAP = 20f
    // The compact transport needs no artificial gap. Keeping visible geometry
    // tight leaves room for the fixed middle-left lock on narrow phones.
    const val COMPACT_TRANSPORT_GAP = 0f
    private const val RESPONSIVE_COMPACT_WIDTH = 360f
    private const val CHAT_GESTURE_EDGE = 0.38f

    private val AUTO_ARRANGE_BOTTOM_ACTIONS = listOf(
        HudElementId.VOLUME,
        HudElementId.CLIP,
        HudElementId.AUDIO_MODE,
        HudElementId.AUDIO_COMPRESSOR,
        HudElementId.CAST,
        HudElementId.DOWNLOAD,
        HudElementId.SPEED,
        HudElementId.CHAPTERS,
        HudElementId.RESTART,
        HudElementId.GO_LIVE,
        HudElementId.CHAT_INPUT,
        HudElementId.SLEEP_TIMER,
        HudElementId.INTERACTION_LOCK,
        HudElementId.MINIMIZE,
        HudElementId.MORE,
        HudElementId.CAPTIONS,
        HudElementId.CHAT,
        HudElementId.FULLSCREEN,
    )

    fun isAutoArrangeBottomAction(id: HudElementId): Boolean = id in AUTO_ARRANGE_BOTTOM_ACTIONS

    private val COMPACT_PHONE_V3_DEFAULT_ELEMENTS = setOf(
        HudElementId.STREAM_INFO,
        HudElementId.TIME_STATUS,
        HudElementId.SEEK_BACK,
        HudElementId.PLAY_PAUSE,
        HudElementId.SEEK_FORWARD,
        HudElementId.QUALITY,
        HudElementId.CHAT,
        HudElementId.FULLSCREEN,
        HudElementId.MORE,
    )
    private val LEGACY_DEFAULT_ELEMENTS = setOf(
        HudElementId.STREAM_INFO,
        HudElementId.TIME_STATUS,
        HudElementId.SEEK_BACK,
        HudElementId.PLAY_PAUSE,
        HudElementId.SEEK_FORWARD,
        HudElementId.FOLLOW,
        HudElementId.QUALITY,
        HudElementId.ASPECT_RATIO,
        HudElementId.VOLUME,
        HudElementId.CLIP,
        HudElementId.CAPTIONS,
        HudElementId.CHAT,
        HudElementId.FULLSCREEN,
        HudElementId.MORE,
    )
    private val FIXED_PLAYER_CHROME_COMPACT_ELEMENTS = setOf(
        HudElementId.STREAM_INFO,
        HudElementId.TIME_STATUS,
        HudElementId.SEEK_BACK,
        HudElementId.PLAY_PAUSE,
        HudElementId.SEEK_FORWARD,
        HudElementId.CAPTIONS,
        HudElementId.QUALITY,
        HudElementId.CHAT,
        HudElementId.FULLSCREEN,
        HudElementId.MORE,
        HudElementId.INTERACTION_LOCK,
    )
    private val RESPONSIVE_COMPLETE_DEFAULT_ELEMENTS = LEGACY_DEFAULT_ELEMENTS +
        HudElementId.INTERACTION_LOCK

    fun defaultEnabledElements(defaultPolicyVersion: Int = HudDefaultPolicy.CURRENT): Set<HudElementId> =
        when {
            defaultPolicyVersion == HudDefaultPolicy.COMPACT_PHONE_V3 -> COMPACT_PHONE_V3_DEFAULT_ELEMENTS
            defaultPolicyVersion >= HudDefaultPolicy.RESPONSIVE_COMPLETE_V4 -> RESPONSIVE_COMPLETE_DEFAULT_ELEMENTS
            else -> LEGACY_DEFAULT_ELEMENTS
        }

    private fun usesCompactPhonePolicy(defaultPolicyVersion: Int): Boolean =
        defaultPolicyVersion == HudDefaultPolicy.COMPACT_PHONE_V3

    private fun usesResponsiveCompletePolicy(defaultPolicyVersion: Int): Boolean =
        defaultPolicyVersion >= HudDefaultPolicy.RESPONSIVE_COMPLETE_V4

    private fun usesFixedPlayerChromePolicy(defaultPolicyVersion: Int): Boolean =
        defaultPolicyVersion >= HudDefaultPolicy.FIXED_PLAYER_CHROME_V5

    private fun usesAlignedTimeRowPolicy(defaultPolicyVersion: Int): Boolean =
        defaultPolicyVersion >= HudDefaultPolicy.ALIGNED_TIME_ROW_V6

    private fun isResponsiveCompact(
        defaultPolicyVersion: Int,
        safeWidth: Float,
        compact: Boolean,
    ): Boolean = usesResponsiveCompletePolicy(defaultPolicyVersion) &&
        (compact || safeWidth < RESPONSIVE_COMPACT_WIDTH)

    fun defaultBottomRowIds(
        safeRect: HudRect,
        profile: HudProfile,
        availability: Set<HudElementId>,
        density: Float = 1f,
        live: Boolean = false,
    ): Set<HudElementId> = defaultBottomRowElements(safeRect, profile, availability, density, live)
        .let { (start, end) -> (start + end).toSet() }

    private fun defaultBottomRowElements(
        safeRect: HudRect,
        profile: HudProfile,
        availability: Set<HudElementId>,
        density: Float,
        live: Boolean,
    ): Pair<List<HudElementId>, List<HudElementId>> {
        val compact = safeRect.height < 260f * density
        val safeWidth = safeRect.width / density.coerceAtLeast(0.001f)
        val compactPhonePolicy = usesCompactPhonePolicy(profile.defaultPolicyVersion)
        val responsiveCompact = isResponsiveCompact(profile.defaultPolicyVersion, safeWidth, compact)
        val compactLayout = compactPhonePolicy || responsiveCompact
        val fixedPlayerChromeCompact = usesFixedPlayerChromePolicy(profile.defaultPolicyVersion) && responsiveCompact
        val bottomStartIds = if (compactLayout) {
            listOf(HudElementId.CHAT)
        } else {
            listOf(HudElementId.VOLUME, HudElementId.CLIP)
        }
        val bottomEndIds = if (fixedPlayerChromeCompact) {
            if (live) listOf(HudElementId.FULLSCREEN, HudElementId.CAPTIONS) else listOf(HudElementId.FULLSCREEN)
        } else if (compactLayout) {
            emptyList()
        } else {
            listOf(
                HudElementId.MORE,
                HudElementId.CAPTIONS,
                HudElementId.CHAT,
                HudElementId.FULLSCREEN,
            )
        }
        fun followsDefaultRow(id: HudElementId): Boolean = profile.placements[id]?.let {
            it.enabled && it.autoArrange
        } ?: true

        val bottomStart = bottomStartIds.filter { id ->
            id in availability && followsDefaultRow(id)
        }.toMutableList()
        val bottomEnd = bottomEndIds.filter { id ->
            id in availability && followsDefaultRow(id) &&
                (!compact || compactPhonePolicy || fixedPlayerChromeCompact || id == HudElementId.MORE)
        }.toMutableList()
        val bottomRowIds = (bottomStart + bottomEnd).toMutableSet()
        val autoActions = AUTO_ARRANGE_BOTTOM_ACTIONS.filter { id ->
            val placement = profile.placements[id]
            id in availability && id !in bottomRowIds && placement?.enabled == true && placement.autoArrange
        }

        fun rowWidth(ids: List<HudElementId>): Float = ids.sumOf { id ->
            val spec = HudElementRegistry.get(id)
            val size = if (!compact && id in bottomStartIds + bottomEndIds && id !in profile.placements) {
                DEFAULT_BOTTOM_CONTROL_SIZE
            } else {
                spec.visualSize(compact).width
            }
            val scale = HudScale.effective(
                profile.globalScale,
                spec.clampScale(profile.placements[id]?.scale ?: 1f),
            )
            (size * density * scale).toDouble()
        }.toFloat() + (ids.size - 1).coerceAtLeast(0) * SPACING * density

        autoActions.forEach { id ->
            if (rowWidth(bottomStart) <= rowWidth(bottomEnd)) {
                bottomStart += id
            } else {
                bottomEnd += id
            }
        }
        return bottomStart to bottomEnd
    }

    fun enabledByDefault(
        id: HudElementId,
        orientation: HudOrientation,
        safeWidth: Float,
        compact: Boolean = false,
        defaultPolicyVersion: Int = HudDefaultPolicy.CURRENT,
    ): Boolean {
        // Both orientations use the same visual language. Width and height
        // only decide which controls can fit, never a separate portrait model.
        if (usesCompactPhonePolicy(defaultPolicyVersion)) {
            return id in COMPACT_PHONE_V3_DEFAULT_ELEMENTS
        }

        if (isResponsiveCompact(defaultPolicyVersion, safeWidth, compact)) {
            return if (usesFixedPlayerChromePolicy(defaultPolicyVersion)) {
                id in FIXED_PLAYER_CHROME_COMPACT_ELEMENTS
            } else {
                id in COMPACT_PHONE_V3_DEFAULT_ELEMENTS
            }
        }

        val defaultElements = if (usesResponsiveCompletePolicy(defaultPolicyVersion)) {
            RESPONSIVE_COMPLETE_DEFAULT_ELEMENTS
        } else {
            LEGACY_DEFAULT_ELEMENTS
        }
        return id in defaultElements && when {
            defaultPolicyVersion < HudDefaultPolicy.FIXED_PLAYER_CHROME_V5 && compact && id in setOf(
                HudElementId.CLIP,
                HudElementId.CAPTIONS,
                HudElementId.CHAT,
                HudElementId.FULLSCREEN,
            ) -> false
            id == HudElementId.FOLLOW -> safeWidth >= 340f
            id == HudElementId.ASPECT_RATIO -> safeWidth >= 600f
            id == HudElementId.INTERACTION_LOCK -> safeWidth >= 600f
            else -> true
        }
    }

    fun topEndElements(
        orientation: HudOrientation,
        safeWidth: Float,
        defaultPolicyVersion: Int = HudDefaultPolicy.CURRENT,
        compact: Boolean = false,
        live: Boolean = false,
    ): List<HudElementId> = buildList {
        if (usesCompactPhonePolicy(defaultPolicyVersion) ||
            isResponsiveCompact(defaultPolicyVersion, safeWidth, compact)
        ) {
            if (usesFixedPlayerChromePolicy(defaultPolicyVersion)) {
                // This list is placed from the right edge toward the left.
                // Replay reserves the full lower scrub lane. Keep CC on
                // the same centerline as Quality and More in that case.
                add(HudElementId.MORE)
                if (!live) add(HudElementId.CAPTIONS)
                add(HudElementId.QUALITY)
            } else {
                add(HudElementId.QUALITY)
                add(HudElementId.FULLSCREEN)
                add(HudElementId.MORE)
            }
        } else {
            if (safeWidth >= 340f) add(HudElementId.FOLLOW)
            add(HudElementId.QUALITY)
            if (safeWidth >= 600f) add(HudElementId.ASPECT_RATIO)
            if (usesResponsiveCompletePolicy(defaultPolicyVersion) && safeWidth >= 600f) {
                add(HudElementId.INTERACTION_LOCK)
            }
        }
    }

    fun semanticFallback(
        id: HudElementId,
        orientation: HudOrientation,
        defaultPolicyVersion: Int = HudDefaultPolicy.CURRENT,
    ): HudPlacement {
        val enabled = enabledByDefault(
            id,
            orientation,
            Float.POSITIVE_INFINITY,
            defaultPolicyVersion = defaultPolicyVersion,
        )
        val point = when (id) {
            HudElementId.STREAM_INFO -> 0f to 0f
            HudElementId.TIME_STATUS -> 0f to 1f
            HudElementId.SEEK_BACK -> .38f to .5f
            HudElementId.PLAY_PAUSE -> .5f to .5f
            HudElementId.SEEK_FORWARD -> .62f to .5f
            HudElementId.FOLLOW -> .72f to 0f
            HudElementId.QUALITY -> .84f to 0f
            HudElementId.ASPECT_RATIO -> .95f to 0f
            HudElementId.CAST -> .70f to .5f
            HudElementId.VOLUME -> .08f to .9f
            HudElementId.CLIP -> .24f to .9f
            HudElementId.MORE -> .92f to .9f
            HudElementId.CAPTIONS -> .76f to .9f
            HudElementId.CHAT -> .60f to .9f
            HudElementId.FULLSCREEN -> .44f to .9f
            else -> .5f to .5f
        }
        return HudPlacement(enabled, point.first, point.second, 1f)
    }

    fun resolve(
        safeRect: HudRect,
        orientation: HudOrientation,
        profile: HudProfile,
        measuredVisualSizes: Map<HudElementId, HudSize>,
        availability: Set<HudElementId>,
        minimumHitSizes: Map<HudElementId, HudSize> = emptyMap(),
        density: Float = 1f,
        rtl: Boolean = false,
        television: Boolean = false,
        televisionEdgePadding: Float = TV_EDGE_PADDING * density,
        liveTimePosition: HudTimelineTimePosition = HudTimelineTimePosition.LEFT,
        measuredPresentations: Map<HudElementId, HudMeasuredPresentation> = emptyMap(),
        live: Boolean = false,
    ): Map<HudElementId, HudPlacement> {
        val compact = safeRect.height < 260f * density
        val edge = if (television) {
            televisionEdgePadding
        } else if (compact) {
            COMPACT_HORIZONTAL_PADDING * density
        } else {
            NORMAL_EDGE_PADDING * density
        }
        val edgePadding = edge.coerceAtMost(safeRect.width / 2f)
        val inner = safeRect.inset(
            edgePadding,
            if (compact) COMPACT_VERTICAL_PADDING * density else edgePadding,
        )
        val gap = SPACING * density
        val safeWidth = safeRect.width / density.coerceAtLeast(0.001f)
        val responsiveCompact = isResponsiveCompact(profile.defaultPolicyVersion, safeWidth, compact)
        val fixedPlayerChromeCompact = usesFixedPlayerChromePolicy(profile.defaultPolicyVersion) && responsiveCompact
        val (bottomStart, bottomEnd) = defaultBottomRowElements(safeRect, profile, availability, density, live)
        val bottomRowIds = (bottomStart + bottomEnd).toSet()
        val placements = mutableMapOf<HudElementId, HudPlacement>()
        val globalScale = HudScale.clampGlobal(profile.globalScale)

        fun shouldAutoArrange(id: HudElementId): Boolean =
            isAutoArrangeBottomAction(id) && profile.placements[id]?.let { it.enabled && it.autoArrange } == true

        fun scaledSize(id: HudElementId): HudSize {
            measuredPresentations[id]?.let { return it.visualSize }
            val spec = HudElementRegistry.get(id)
            val size = if (id == HudElementId.STREAM_INFO || id == HudElementId.TIME_STATUS) {
                measuredVisualSizes[id] ?: spec.visualSize(compact).let { HudSize(it.width * density, it.height * density) }
            } else if (!compact && id in bottomRowIds && id !in profile.placements) {
                HudSize(DEFAULT_BOTTOM_CONTROL_SIZE * density, DEFAULT_BOTTOM_CONTROL_SIZE * density)
            } else {
                spec.visualSize(compact).let { HudSize(it.width * density, it.height * density) }
            }
            val scale = HudScale.effective(
                globalScale,
                if (spec.isMovable) spec.clampScale(profile.placements[id]?.scale ?: 1f) else 1f,
            )
            return HudSize(size.width * scale, size.height * scale)
        }

        fun fittedSize(id: HudElementId): HudSize {
            val size = scaledSize(id)
            val fit = listOf(
                if (size.width > 0f) safeRect.width / size.width else 1f,
                if (size.height > 0f) safeRect.height / size.height else 1f,
                1f,
            ).minOrNull()?.coerceAtMost(1f) ?: 1f
            return HudSize(size.width * fit, size.height * fit)
        }

        fun hitSize(id: HudElementId): HudSize {
            // A control's interaction box must describe the control the user
            // can see. The old independent minimum made compact controls own
            // invisible space and caused adjacent buttons to feel broken.
            return scaledSize(id)
        }

        fun add(id: HudElementId, x: Float, y: Float) {
            if (id !in availability || (!shouldAutoArrange(id) && !enabledByDefault(
                    id,
                    orientation,
                    safeRect.width / density.coerceAtLeast(0.001f),
                    compact,
                    defaultPolicyVersion = profile.defaultPolicyVersion,
                ))) return
            val normalizedX = (x - safeRect.left) / safeRect.width.coerceAtLeast(1f)
            val normalizedY = (y - safeRect.top) / safeRect.height.coerceAtLeast(1f)
            placements[id] = HudPlacement(
                true,
                normalizedX.coerceIn(0f, 1f),
                normalizedY.coerceIn(0f, 1f),
                profile.placements[id]?.takeIf { HudElementRegistry.get(id).isMovable }?.scale ?: 1f,
            )
        }

        val topEnd = topEndElements(
            orientation,
            safeWidth,
            profile.defaultPolicyVersion,
            compact,
            live,
        )
            .filter {
                it in availability && enabledByDefault(
                    it,
                    orientation,
                    safeWidth,
                    compact,
                    profile.defaultPolicyVersion,
                )
            }
        var topEndX = if (rtl) inner.left else inner.right
        val topCenter = inner.top + (topEnd.maxOfOrNull { scaledSize(it).height } ?: 0f) / 2f
        topEnd.forEach { id ->
            val visual = scaledSize(id)
            // Pack by the same rectangles that are drawn and touched. There is
            // no separate invisible minimum target to steal space from a
            // neighboring control.
            val center = if (rtl) topEndX + visual.width / 2f else topEndX - visual.width / 2f
            add(id, center, topCenter)
            topEndX += if (rtl) visual.width + gap else -(visual.width + gap)
        }

        val metadata = HudElementId.STREAM_INFO
        if (metadata in availability && enabledByDefault(
                metadata,
                orientation,
                safeRect.width / density.coerceAtLeast(0.001f),
                compact,
                defaultPolicyVersion = profile.defaultPolicyVersion,
            )) {
            add(metadata, if (rtl) inner.right else inner.left, inner.top)
        }

        val playHit = hitSize(HudElementId.PLAY_PAUSE)
        val rewindHit = hitSize(HudElementId.SEEK_BACK)
        val forwardHit = hitSize(HudElementId.SEEK_FORWARD)
        val transportGap = if (compact) COMPACT_TRANSPORT_GAP * density else TRANSPORT_GAP * density
        val playCenterX = safeRect.centerX
        val playCenterY = safeRect.centerY
        val rewindCenterX = minOf(
            playCenterX - playHit.width / 2f - transportGap - rewindHit.width / 2f,
            safeRect.left + safeRect.width * CHAT_GESTURE_EDGE - rewindHit.width / 2f,
        )
        val forwardCenterX = maxOf(
            playCenterX + playHit.width / 2f + transportGap + forwardHit.width / 2f,
            safeRect.right - safeRect.width * CHAT_GESTURE_EDGE + forwardHit.width / 2f,
        )
        val transportHitRects = buildList {
            if (HudElementId.SEEK_BACK in availability) add(
                HudRect(
                    rewindCenterX - rewindHit.width / 2f,
                    playCenterY - rewindHit.height / 2f,
                    rewindCenterX + rewindHit.width / 2f,
                    playCenterY + rewindHit.height / 2f,
                ),
            )
            if (HudElementId.PLAY_PAUSE in availability) add(
                HudRect(
                    playCenterX - playHit.width / 2f,
                    playCenterY - playHit.height / 2f,
                    playCenterX + playHit.width / 2f,
                    playCenterY + playHit.height / 2f,
                ),
            )
            if (HudElementId.SEEK_FORWARD in availability) add(
                HudRect(
                    forwardCenterX - forwardHit.width / 2f,
                    playCenterY - forwardHit.height / 2f,
                    forwardCenterX + forwardHit.width / 2f,
                    playCenterY + forwardHit.height / 2f,
                ),
            )
        }
        val interactionLockRect = if (
            fixedPlayerChromeCompact && HudElementId.INTERACTION_LOCK in availability
        ) {
            val lockHit = hitSize(HudElementId.INTERACTION_LOCK)
            val lockCenterX = if (rtl) {
                inner.right - lockHit.width / 2f
            } else {
                inner.left + lockHit.width / 2f
            }
            HudRect(
                lockCenterX - lockHit.width / 2f,
                safeRect.centerY - lockHit.height / 2f,
                lockCenterX + lockHit.width / 2f,
                safeRect.centerY + lockHit.height / 2f,
            )
        } else {
            null
        }
        val protectedControlRects = transportHitRects + listOfNotNull(interactionLockRect)
        if (HudElementId.PLAY_PAUSE in availability) add(HudElementId.PLAY_PAUSE, playCenterX, playCenterY)
        if (HudElementId.SEEK_BACK in availability) {
            add(HudElementId.SEEK_BACK, rewindCenterX, playCenterY)
        }
        if (HudElementId.SEEK_FORWARD in availability) {
            add(HudElementId.SEEK_FORWARD, forwardCenterX, playCenterY)
        }

        // Compact rows slide each control past transport or lock bounds to the
        // next free slot. A control with no free slot is omitted and does not
        // reserve row width for its neighbors.
        val placedBottomRects = mutableListOf<HudRect>()
        val rowBottom = safeRect.bottom - bottomClearance(live) * density
        val rowHeight = bottomRowIds.maxOfOrNull { scaledSize(it).height } ?: 0f
        val dock = profile.placements[HudElementId.TIME_STATUS]?.takeIf {
            it.enabled && it.timeDock != null && HudElementId.TIME_STATUS in availability &&
                it.timeLiftDp * density < rowHeight
        }
        fun placeBottomRow(ids: List<HudElementId>, start: Boolean) {
            var x = if (start) inner.left else inner.right
            // A side-docked timer leads the row. Shift the whole group to
            // preserve spacing instead of pushing one icon up into midair.
            if (dock?.timeDock == (if (start) HudEditorHorizontalAlignment.LEFT else HudEditorHorizontalAlignment.RIGHT)) {
                val reservation = scaledSize(HudElementId.TIME_STATUS).width + gap
                val width = ids.sumOf { (scaledSize(it).width + gap).toDouble() }.toFloat()
                if (reservation + width <= inner.width) x += if (start) reservation else -reservation
            }
            ids.forEach { id ->
                val hit = hitSize(id)
                val centerY = rowBottom - rowHeight / 2f
                fun rectAt(center: Float) = HudRect(
                    center - hit.width / 2f,
                    centerY - hit.height / 2f,
                    center + hit.width / 2f,
                    centerY + hit.height / 2f,
                )
                var center = if (start) x + hit.width / 2f else x - hit.width / 2f
                var candidate = rectAt(center)
                if (compact) {
                    val obstacles = protectedControlRects + placedBottomRects
                    var blocker = obstacles.firstOrNull { it.overlaps(candidate) }
                    var slides = 0
                    while (blocker != null && slides++ < obstacles.size) {
                        center = if (start) {
                            blocker.right + gap + hit.width / 2f
                        } else {
                            blocker.left - gap - hit.width / 2f
                        }
                        candidate = rectAt(center)
                        // The end-anchored row is placed first and stays on its half.
                        // A start-side control may use free space past the transport.
                        if (!start && candidate.left < safeRect.centerX) return@forEach
                        blocker = obstacles.firstOrNull { it.overlaps(candidate) }
                    }
                    if (blocker != null || !candidate.isInside(safeRect)) return@forEach
                }
                add(id, center, candidate.centerY)
                if (id !in placements) return@forEach
                placedBottomRects += candidate
                x = if (start) candidate.right + gap else candidate.left - gap
            }
        }
        // The row anchored to the far edge goes first, so start-side slides
        // only search for space that the far-side controls have not claimed.
        if (rtl) {
            placeBottomRow(bottomStart, start = false)
            placeBottomRow(bottomEnd, start = true)
        } else {
            placeBottomRow(bottomEnd, start = false)
            placeBottomRow(bottomStart, start = true)
        }

        if (HudElementId.TIME_STATUS in availability && enabledByDefault(
                HudElementId.TIME_STATUS,
                orientation,
                safeRect.width / density.coerceAtLeast(0.001f),
                compact,
                defaultPolicyVersion = profile.defaultPolicyVersion,
            )) {
            val timeSize = scaledSize(HudElementId.TIME_STATUS)
            val startReservation = bottomStart.sumOf { id ->
                (scaledSize(id).width + gap).toDouble()
            }.toFloat()
            val endReservation = bottomEnd.sumOf { id ->
                (scaledSize(id).width + gap).toDouble()
            }.toFloat()
            val startEdge = inner.left
            val endEdge = inner.right
            val x = if (liveTimePosition == HudTimelineTimePosition.RIGHT) {
                // TIME_STATUS uses a TOP_START pivot. Keep it beside the
                // layout-end controls when the legacy preference requests the
                // right side; in RTL that side is physically left.
                if (rtl) {
                    startEdge + endReservation + timeSize.width
                } else {
                    endEdge - endReservation - timeSize.width
                }
            } else if (rtl) {
                endEdge - startReservation
            } else {
                startEdge + startReservation
            }
            val bottomClearance = if (compact) {
                COMPACT_BOTTOM_VISUAL_CLEARANCE * density
            } else {
                NORMAL_EDGE_PADDING * density
            }
            val legacyY = safeRect.bottom - bottomClearance - timeSize.height
            val y = if (live) {
                rowBottom - timeSize.height
            } else if (usesAlignedTimeRowPolicy(profile.defaultPolicyVersion)) {
                // Sit on the same row as the bottom controls, above the
                // timeline scrub lane, so the row reads as one line:
                // [start controls] time . . . [end controls].
                val rowCenterY = rowBottom - rowHeight / 2f
                val alignedY = rowCenterY - timeSize.height / 2f
                // Short viewports push the transport buttons down into this row;
                // keep the label clear of them instead of overlapping.
                val aligned = HudRect(x, alignedY, x + timeSize.width, alignedY + timeSize.height)
                if ((protectedControlRects + placedBottomRects).any { it.overlaps(aligned) }) legacyY else alignedY
            } else {
                legacyY
            }
            add(HudElementId.TIME_STATUS, x, y)
        }

        if (fixedPlayerChromeCompact && HudElementId.INTERACTION_LOCK in availability) {
            val lockHit = hitSize(HudElementId.INTERACTION_LOCK)
            val lockCenterX = if (rtl) inner.right - lockHit.width / 2f else inner.left + lockHit.width / 2f
            add(HudElementId.INTERACTION_LOCK, lockCenterX, safeRect.centerY)
        }

        return placements
    }
}
