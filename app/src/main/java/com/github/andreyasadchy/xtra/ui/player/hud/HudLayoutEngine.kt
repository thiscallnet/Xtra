package com.github.andreyasadchy.xtra.ui.player.hud

data class ResolvedHudElement(
    val id: HudElementId,
    val visualRect: HudRect,
    val hitRect: HudRect,
    val effectiveScale: Float,
    val anchorToEnd: Boolean = false,
)

data class HudMeasuredPresentation(
    val effectiveScale: Float,
    val visualSize: HudSize,
)

/** Both arrangements come from the same measured text rows. */
internal data class HudTimePresentations(
    val stacked: HudMeasuredPresentation,
    val inline: HudMeasuredPresentation?,
) {
    companion object {
        // Ignore the parent size when both rows are visible. It reflects the
        // previous orientation and must never drive the next scale decision.
        fun fromRows(scale: Float, parent: HudSize, time: HudSize?, buffer: HudSize?): HudTimePresentations {
            if (time == null || buffer == null) return HudTimePresentations(HudMeasuredPresentation(scale, parent), null)
            val stacked = HudSize(maxOf(time.width, buffer.width), time.height + buffer.height)
            val inline = HudSize(time.width + buffer.width, maxOf(time.height, buffer.height))
            return HudTimePresentations(HudMeasuredPresentation(scale, stacked), HudMeasuredPresentation(scale, inline))
        }
    }

    fun choose(status: HudRect, play: HudRect?, bounds: HudRect): HudMeasuredPresentation {
        if (play == null || inline == null || status.centerY <= play.centerY) return stacked
        return if (stacked.visualSize.height > bounds.bottom - play.bottom &&
            inline.visualSize.width <= bounds.width
        ) inline else stacked
    }
}

enum class HudEditorGuideAxis {
    VERTICAL,
    HORIZONTAL,
}

enum class HudEditorGuideKind {
    SAFE_EDGE,
    SAFE_CENTER,
    SAFE_DIVISION,
    SIBLING_CENTER,
    SIBLING_EDGE,
    SIBLING_GAP,
    CONTROL_BASELINE,
}

enum class HudEditorHorizontalAlignment {
    LEFT,
    CENTER,
    RIGHT,
}

enum class HudEditorVerticalAlignment {
    TOP,
    CENTER,
    BOTTOM,
}

data class HudEditorGuide(
    val axis: HudEditorGuideAxis,
    val coordinate: Float,
    val kind: HudEditorGuideKind,
    val source: HudElementId? = null,
    /** The anchor coordinate used for snapping; [coordinate] is the drawn line. */
    val snapCoordinate: Float = coordinate,
)

data class HudEditorSnapPreview(
    val raw: HudPlacement,
    val snapped: HudPlacement,
    val guides: List<HudEditorGuide>,
)

enum class HudEditorDropKind {
    RAW,
    SNAPPED,
    NUDGED,
    REJECTED,
}

data class HudEditorDropResult(
    val profile: HudProfile?,
    val selectedPlacement: HudPlacement?,
    val movedElements: Set<HudElementId>,
    val kind: HudEditorDropKind,
    val guides: List<HudEditorGuide>,
    val blockers: Set<HudElementId>,
    val explanation: String?,
)

class HudLayoutEngine(
    private val density: Float = 1f,
    private val rtl: Boolean = false,
    private val television: Boolean = false,
    private val televisionEdgePadding: Float = HudDefaultLayout.TV_EDGE_PADDING * density,
) {
    fun metadataWidthBudget(
        safeRect: HudRect,
        orientation: HudOrientation,
        profile: HudProfile,
        availability: Set<HudElementId>,
        live: Boolean = false,
    ): Float {
        val maxWidth = (if (orientation == HudOrientation.PORTRAIT) 280f else 420f) * density
        // A sparse CUSTOM profile still inherits the current responsive
        // placement for metadata. Only a profile that explicitly moved or
        // resized metadata may opt out of the top-end reservation; otherwise
        // migrated users could get the old wide title block overlapping the
        // packed Quality/Captions/More row.
        val metadataExplicitlyCustomized = profile.mode == HudProfileMode.CUSTOM &&
            profile.placements[HudElementId.STREAM_INFO]?.useDefaultMetadataWidth == false
        if (metadataExplicitlyCustomized) return maxWidth.coerceAtMost(safeRect.width)

        val compact = safeRect.height < 260f * density
        val edge = if (television) {
            televisionEdgePadding
        } else if (compact) {
            HudDefaultLayout.COMPACT_HORIZONTAL_PADDING * density
        } else {
            HudDefaultLayout.NORMAL_EDGE_PADDING * density
        }
        val gap = HudDefaultLayout.SPACING * density
        val topEnd = HudDefaultLayout.topEndElements(
            orientation,
            safeRect.width / density.coerceAtLeast(0.001f),
            profile.defaultPolicyVersion,
            compact,
            live,
        ).filter { id ->
            id in availability && HudDefaultLayout.enabledByDefault(
                id,
                orientation,
                safeRect.width / density.coerceAtLeast(0.001f),
                compact,
                profile.defaultPolicyVersion,
            )
        }
        val topEndWidth = topEnd.sumOf { id ->
            val spec = HudElementRegistry.get(id)
            val visual = spec.visualSize(compact)
            val scale = HudScale.effective(
                profile.globalScale,
                spec.clampScale(profile.placements[id]?.scale ?: 1f),
            )
            // The metadata column shares the visible top row. Reserve only
            // what is actually drawn; hidden touch padding must not recreate
            // the old sparse, truncated layout.
            visual.width * density * scale
                .toDouble()
        }.toFloat() + (topEnd.size.coerceAtLeast(1) - 1) * gap
        // Keep the metadata's visible rectangle one visual gap away from the
        // nearest visible top-end control.
        val widthBudget = (safeRect.width - 2f * edge - topEndWidth - gap)
            .coerceAtLeast(0f)
        // The measured composition is scaled again when the frame is placed.
        val scale = HudScale.effective(profile.globalScale, 1f).coerceAtLeast(1f)
        return maxWidth.coerceAtMost(widthBudget / scale).coerceAtMost(safeRect.width)
    }

    fun resolve(
        safeRect: HudRect,
        orientation: HudOrientation,
        profile: HudProfile,
        measuredVisualSizes: Map<HudElementId, HudSize>,
        minimumHitSizes: Map<HudElementId, HudSize> = emptyMap(),
        availability: Set<HudElementId> = HudElementRegistry.activeIds,
        liveTimePosition: HudTimelineTimePosition = HudTimelineTimePosition.LEFT,
        measuredPresentations: Map<HudElementId, HudMeasuredPresentation> = emptyMap(),
        previewDrop: Boolean = false,
        live: Boolean = false,
    ): List<ResolvedHudElement> {
        val safe = safeRect
        val compact = safe.height < 260f * density
        val globalScale = HudScale.clampGlobal(profile.globalScale)
        val defaultBottomRowIds = HudDefaultLayout.defaultBottomRowIds(
            safeRect = safe,
            profile = profile,
            availability = availability,
            density = density,
            live = live,
        )
        val compactTransportVisualHeight = if (compact) {
            listOf(
                HudElementId.SEEK_BACK,
                HudElementId.PLAY_PAUSE,
                HudElementId.SEEK_FORWARD,
            ).filter { it in availability }
                .maxOfOrNull { id ->
                    val spec = HudElementRegistry.get(id)
                    spec.visualSize(true).height * density * HudScale.effective(
                        globalScale,
                        spec.clampScale(profile.placements[id]?.scale ?: 1f),
                    )
                }
                ?: 0f
        } else {
            0f
        }
        val measuredSizes = measuredVisualSizes.withMetadataFit(
            safeRect = safe,
            orientation = orientation,
            profile = profile,
            availability = availability,
            live = live,
        )
        val defaultPlacements = HudDefaultLayout.resolve(
            safeRect = safe,
            orientation = orientation,
            profile = profile.copy(mode = HudProfileMode.DEFAULT),
            measuredVisualSizes = measuredSizes,
            availability = availability,
            minimumHitSizes = minimumHitSizes,
            density = density,
            rtl = rtl,
            television = television,
            televisionEdgePadding = televisionEdgePadding,
            liveTimePosition = liveTimePosition,
            measuredPresentations = measuredPresentations,
            live = live,
        )
        // A custom profile is a sparse override layer over the same responsive
        // default. An element is only independent after its placement is
        // explicitly written by the editor.
        val overrides = if (profile.mode == HudProfileMode.DEFAULT) {
            emptyMap()
        } else {
            profile.placements.filter { (id, placement) ->
                !HudElementRegistry.isSystemChrome(id) && HudElementRegistry.get(id).isMovable &&
                    !(placement.autoArrange && HudDefaultLayout.isAutoArrangeBottomAction(id))
            }
        }
        // Keep saved coordinates relative to the full viewport. Only constrain
        // the final bounds so older profiles and editor drags respect the scrub lane.
        val controlBounds = safe.copy(
            bottom = (safe.bottom - HudDefaultLayout.bottomClearance(live) * density)
                .coerceAtLeast(safe.top),
        )
        val ordered = HudElementRegistry.all.map(HudElementSpec::id)
        val elements = ordered.mapNotNull { id ->
            // Fixed player chrome is laid out by PlayerHudLayout rather than
            // by HUD profile semantics.
            if (HudElementRegistry.isSystemChrome(id)) return@mapNotNull null
            val spec = HudElementRegistry.get(id)
            val placement = overrides[id] ?: defaultPlacements[id] ?: return@mapNotNull null
            if (!placement.enabled || id !in availability) return@mapNotNull null
            val elementScale = if (spec.isMovable) spec.clampScale(placement.scale) else 1f
            val usesDefaultBottomSize = !compact && id in defaultBottomRowIds && id !in profile.placements
            val measuredSize = if (id == HudElementId.STREAM_INFO || id == HudElementId.TIME_STATUS) {
                measuredSizes[id] ?: spec.visualSize(compact).let { HudSize(it.width * density, it.height * density) }
            } else {
                val size = if (usesDefaultBottomSize) {
                    HudSize(HudDefaultLayout.DEFAULT_BOTTOM_CONTROL_SIZE, HudDefaultLayout.DEFAULT_BOTTOM_CONTROL_SIZE)
                } else {
                    spec.visualSize(compact)
                }
                HudSize(size.width * density, size.height * density)
            }
            val baseWidth = measuredSize.width
            val baseSize = HudSize(baseWidth, measuredSize.height)
            val rawScale = HudScale.effective(globalScale, elementScale)
            val scaledBaseSize = HudSize(
                baseSize.width * rawScale,
                baseSize.height * rawScale,
            )
            val viewportFitScale = listOf(
                if (scaledBaseSize.width > 0f) safe.width / scaledBaseSize.width else 1f,
                if (scaledBaseSize.height > 0f) safe.height / scaledBaseSize.height else 1f,
                1f,
            ).minOrNull()?.coerceAtMost(1f) ?: 1f
            val compactMetadataFitScale = if (compact && id == HudElementId.STREAM_INFO) {
                minOf(
                    1f,
                    ((safe.centerY - compactTransportVisualHeight / 2f -
                        HudDefaultLayout.SPACING * density -
                        (safe.top + HudDefaultLayout.COMPACT_VERTICAL_PADDING * density))
                        .coerceAtLeast(0f) /
                        (measuredSize.height * rawScale).coerceAtLeast(1f)),
                )
            } else {
                1f
            }
            val effectiveScale = rawScale * minOf(viewportFitScale, compactMetadataFitScale)
            val measuredPresentation = measuredPresentations[id]
            val resolvedScale = measuredPresentation?.effectiveScale ?: effectiveScale
            val visualSize = measuredPresentation?.visualSize ?: HudSize(
                baseSize.width * resolvedScale,
                baseSize.height * resolvedScale,
            )
            val anchorToEnd = id == HudElementId.TIME_STATUS && placement.anchorToEnd
            val rawVisualRect = visualRect(safe, placement, spec.pivot, visualSize, anchorToEnd)
            // The visible bounds are also the interaction bounds. A previous
            // 48/56/72dp minimum made a small icon own invisible space and
            // caused neighboring controls to activate or appear misaligned.
            val dock = placement.timeDock.takeIf { id == HudElementId.TIME_STATUS }
            val visual = when {
                dock != null && visualSize.height <= controlBounds.height -> {
                    val margin = HudDefaultLayout.edgeInset(safe, density)
                        .coerceAtMost(((safe.width - visualSize.width) / 2f).coerceAtLeast(0f))
                    val bottom = (controlBounds.bottom - placement.timeLiftDp * density)
                        .coerceAtLeast(controlBounds.top + visualSize.height)
                    val left = when (dock) {
                        HudEditorHorizontalAlignment.LEFT -> controlBounds.left + margin
                        HudEditorHorizontalAlignment.CENTER -> controlBounds.centerX - visualSize.width / 2f
                        HudEditorHorizontalAlignment.RIGHT -> controlBounds.right - margin - visualSize.width
                    }
                    HudRect(left, bottom - visualSize.height, left + visualSize.width, bottom)
                }
                id in profile.placementOrder && visualSize.height <= controlBounds.height ->
                    rawVisualRect.clampInside(controlBounds)
                else -> rawVisualRect.clampInside(safe)
            }
            ResolvedHudElement(id, visual, visual, resolvedScale, anchorToEnd)
        }
        // A drop candidate must expose its blockers to the editor's bounded
        // nudge/undo logic. Clamp to the scrub lane without teleporting it.
        if (previewDrop) return elements.map { element ->
            if (element.id !in overrides || element.visualRect.height > controlBounds.height) element
            else {
                val rect = element.visualRect.clampInside(controlBounds)
                element.copy(visualRect = rect, hitRect = rect)
            }
        }

        // Reserve stable controls first. A saved position can collide with any
        // neighbor after a resize, including another override. Defer the variable
        // width status until the buttons are placed, retaining registry draw order.
        val occupied = mutableListOf<HudRect>()
        val displaced = mutableListOf<ResolvedHudElement>()
        val priority = elements.sortedBy {
            val rank = profile.placementOrder.indexOf(it.id)
            when {
                rank >= 0 -> rank - profile.placementOrder.size
                // On very small replay viewports metadata can otherwise
                // displace Play before any transport control has a slot.
                it.id == HudElementId.PLAY_PAUSE -> 0
                it.id == HudElementId.TIME_STATUS -> 3
                it.id in overrides -> 2
                else -> 1
            }
        }
        for (element in priority) {
            val rect = element.visualRect
            if (rect.bottom > controlBounds.bottom || occupied.any { rect.overlaps(it) }) {
                displaced.add(element)
            } else {
                occupied.add(rect)
            }
        }
        if (displaced.isEmpty()) return elements
        val moved = displaced.sortedByDescending { it.visualRect.bottom }.associate { element ->
            val rect = nearestFreeRect(element.visualRect, controlBounds, occupied)
            // As with compact default rows, omit only for this viewport if
            // there is no free slot. Keep the saved placement for larger sizes.
            element.id to rect?.let {
                occupied.add(it)
                element.copy(visualRect = it, hitRect = it)
            }
        }
        val result = elements.mapNotNull { if (it.id in moved) moved[it.id] else it }
        if (result.size == elements.size || profile.placementOrder.isEmpty()) return result

        // A stationary neighbor can split a usable row into two gaps that
        // are both too small. Try packing in edit order before giving up.
        // Only accept the second pass if it retains every control.
        occupied.clear()
        val packed = priority.associate { element ->
            val rect = nearestFreeRect(element.visualRect, controlBounds, occupied) ?: return result
            occupied.add(rect)
            element.id to element.copy(visualRect = rect, hitRect = rect)
        }
        return elements.map { packed.getValue(it.id) }
    }

    /** Grow the visible Go Live backing and its target together. Never
     * displace another control or borrow space from the scrub lane. */
    internal fun fitGoLive(
        elements: List<ResolvedHudElement>,
        safe: HudRect,
        live: Boolean = false,
    ): List<ResolvedHudElement> {
        val status = elements.firstOrNull { it.id == HudElementId.TIME_STATUS } ?: return elements
        val rect = status.visualRect
        val desired = 48f * density
        if (rect.height >= desired) return elements
        var top = safe.top
        var bottom = safe.bottom - HudDefaultLayout.bottomClearance(live) * density
        for (element in elements) {
            val other = element.visualRect
            if (other.right <= rect.left || other.left >= rect.right) continue
            if (other.bottom <= rect.top) top = maxOf(top, other.bottom)
            if (other.top >= rect.bottom) bottom = minOf(bottom, other.top)
        }
        val height = minOf(desired, bottom - top)
        if (height <= rect.height) return elements
        val y = (rect.centerY - height / 2f).coerceIn(top, maxOf(top, bottom - height))
        val expanded = rect.copy(top = y, bottom = minOf(bottom, y + height))
        return elements.map { if (it == status) it.copy(visualRect = expanded, hitRect = expanded) else it }
    }

    private fun nearestFreeRect(original: HudRect, bounds: HudRect, occupied: List<HudRect>): HudRect? {
        if (original.height > bounds.height) return null
        val target = original.clampInside(bounds)
        if (occupied.none { target.overlaps(it) }) return target
        // A nearest free position touches a neighbor on each displaced axis.
        val xs = mutableListOf(target.left)
        val ys = mutableListOf(target.top)
        for (rect in occupied) {
            xs.add(rect.left - target.width)
            xs.add(rect.right)
            ys.add(rect.top - target.height)
            ys.add(rect.bottom)
        }
        var best: HudRect? = null
        var distance = Float.POSITIVE_INFINITY
        for (x in xs) for (y in ys) {
            val dx = x - target.left
            val dy = y - target.top
            val squared = dx * dx + dy * dy
            if (squared >= distance) continue
            val candidate = HudRect(x, y, x + target.width, y + target.height)
            if (candidate.isInside(bounds) && occupied.none { candidate.overlaps(it) }) {
                best = candidate
                distance = squared
            }
        }
        return best
    }

    private fun Map<HudElementId, HudSize>.withMetadataFit(
        safeRect: HudRect,
        orientation: HudOrientation,
        profile: HudProfile,
        availability: Set<HudElementId>,
        live: Boolean,
    ): Map<HudElementId, HudSize> {
        if (HudElementId.STREAM_INFO !in availability) return this
        val metadata = this[HudElementId.STREAM_INFO] ?: return this
        val width = metadata.width.coerceAtMost(
            metadataWidthBudget(safeRect, orientation, profile, availability, live),
        )
        // A two-line title plus the details row is taller than the compact
        // avatar. Never force the composition into a smaller frame: doing so
        // clips the details row (including the viewer count) inside the XML
        // hierarchy before the frame can position it.
        val height = metadata.height
        return if (width == metadata.width && height == metadata.height) {
            this
        } else {
            this + (HudElementId.STREAM_INFO to metadata.copy(width = width, height = height))
        }
    }

    private fun visualRect(
        safeRect: HudRect,
        placement: HudPlacement,
        pivot: HudPivot,
        size: HudSize,
        anchorToEnd: Boolean,
    ): HudRect {
        val x = safeRect.left + safeRect.width * placement.x.coerceIn(0f, 1f)
        val y = safeRect.top + safeRect.height * placement.y.coerceIn(0f, 1f)
        return when (pivot) {
            HudPivot.CENTER -> HudRect(
                x - size.width / 2f,
                y - size.height / 2f,
                x + size.width / 2f,
                y + size.height / 2f,
            )
            HudPivot.TOP_START -> if (rtl xor anchorToEnd) {
                HudRect(x - size.width, y, x, y + size.height)
            } else {
                HudRect(x, y, x + size.width, y + size.height)
            }
            HudPivot.BOTTOM_CENTER -> HudRect(
                x - size.width / 2f,
                y - size.height,
                x + size.width / 2f,
                y,
            )
        }
    }
}
