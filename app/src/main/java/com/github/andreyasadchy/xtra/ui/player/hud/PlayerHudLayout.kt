package com.github.andreyasadchy.xtra.ui.player.hud

import android.content.Context
import android.content.res.Configuration
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Trace
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewConfiguration
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import com.github.andreyasadchy.xtra.BuildConfig
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.isChatEnabled
import com.github.andreyasadchy.xtra.util.isTelevision
import com.github.andreyasadchy.xtra.util.prefs
import kotlin.math.abs
import kotlin.math.roundToInt

class PlayerHudLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : ViewGroup(context, attrs) {
    private companion object {
        const val EDITOR_AUTONUDGE_GAP_DP = 2f
        const val EDITOR_SNAP_DISTANCE_DP = 12f
        const val EDITOR_MAX_AUTONUDGE_DP = 48f
        const val PREVIEW_LIVE_TIME = "32:23 · LIVE"
    }

    private val density = resources.displayMetrics.density
    private val store = HudConfigStore(context)
    private var orientation = currentOrientation()
    private var playback = HudPlayback.VOD
    private val liveHud get() = playback == HudPlayback.LIVE
    private val editorBottomClearance get() = HudDefaultLayout.bottomClearance(liveHud) * density
    private var profile = store.load().profile(orientation, playback)
    private var safeInsets = Rect()
    private var safeInsetsOverride: Rect? = null
    private var availability: Set<HudElementId> = emptySet()
    private var resolved = emptyMap<HudElementId, ResolvedHudElement>()
    private var measuredSafeRect: HudRect? = null
    private data class FrameInputs(
        val safe: HudRect,
        val orientation: HudOrientation,
        val profile: HudProfile,
        val playback: HudPlayback,
        val availability: Set<HudElementId>,
        val direction: Int,
        val timelinePosition: HudTimelineTimePosition,
        val goLive: Boolean,
    )

    private var lastFrameInputs: FrameInputs? = null
    private var canonicalTimeRows: HudTimePresentations? = null
    private val refreshViewportLayout = Runnable { requestLayout() }
    private var canonicalMeasuredSizes = emptyMap<HudElementId, HudSize>()
    private val timeMeasurements = mutableMapOf<Float, HudTimePresentations>()
    private val frames = linkedMapOf<HudElementId, HudElementFrame>()
    private var edgeMarker: EdgeMarkerView? = null
    private var edgeMarkerBar: HudTimeBar? = null
    private val edgeMarkerBounds = Rect()
    private val scrubBounds = Rect()
    private var sharingScrub = false
    private var editing = false
    private var editorSelected: HudElementId? = null
    private var editorStartX = 0f
    private var editorStartY = 0f
    private var editorStartPlacement: HudPlacement? = null
    private var editorStartProfile: HudProfile? = null
    private var editorDragging = false
    private var dragStartIds = emptySet<HudElementId>()
    private var compactMetricsApplied: Boolean? = null
    private var editorOnSelected: ((HudElementId) -> Unit)? = null
    private var editorOnDragStarted: ((HudElementId) -> Unit)? = null
    private var editorOnMoved: ((HudElementId, HudPlacement) -> Unit)? = null
    private var editorOnDropped: ((HudElementId, Boolean, HudPlacement?) -> Unit)? = null
    /** The player gesture layer may dispatch directly to this root. */
    var interactionLocked = false
        set(value) {
            field = value
            updateInteractionAccessibility()
            if (!value) interactionUnlockGesture = false
        }
    var interactionUnlockView: View? = null
    private val interactionUnlockHitRect = Rect()
    private var interactionUnlockGesture = false

    init {
        clipChildren = false
        clipToPadding = false
        isClickable = false
        // The scrim is non-accessible, but active HUD frames contain real
        // controls. This container is structural; expose the actionable child
        // views instead of creating a second, empty accessibility node.
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val system = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val next = Rect(system.left, system.top, system.right, system.bottom)
            if (next != safeInsets) {
                safeInsets = next
                requestLayout()
            }
            insets
        }
    }

    override fun onFinishInflate() {
        super.onFinishInflate()
        findViewById<LinearLayout>(R.id.topLeftLayout)?.apply {
            background = HudMetadataBackgroundDrawable(density)
            val horizontalPadding = (8f * density).roundToInt()
            val verticalPadding = (5f * density).roundToInt()
            setPadding(horizontalPadding, verticalPadding, horizontalPadding, verticalPadding)
        }
        // Same quiet backing as the info card, so the time and buffer text
        // stay readable over a bright webcam or scene.
        findViewById<View>(R.id.timeStatusLayout)?.apply {
            background = HudMetadataBackgroundDrawable(density)
            // The text rows already provide horizontal padding. Do not inherit
            // the larger stream card's insets in the compact status group.
            setPadding(0, 0, 0, 0)
        }
        findViewById<androidx.mediarouter.app.MediaRouteButton>(R.id.hudCastButton)?.setAlwaysVisible(true)
        frames.clear()
        for (index in 0 until childCount) {
            (getChildAt(index) as? HudElementFrame)?.let { frame ->
                val id = (frame.tag as? String)?.let { runCatching { HudElementId.valueOf(it) }.getOrNull() }
                if (id != null) frames[id] = frame
            }
        }
        findViewById<HudTimelineContent>(R.id.timelineContent)?.let { timeline ->
            edgeMarkerBar = timeline.findViewById(R.id.progressBar)
            edgeMarker = EdgeMarkerView(context).apply {
                visibility = GONE
                isClickable = false
                isFocusable = false
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            addView(edgeMarker, indexOfChild(timeline) + 1)
            edgeMarkerBar?.setEdgeMarkerListener { updateEdgeMarker() }
        }
        // Give the visible LIVE action first refusal over the timeline's
        // larger scrub target. Blank status space still passes through.
        frames[HudElementId.TIME_STATUS]?.bringToFront()
        findViewById<TextView>(R.id.liveTimeGroup)?.apply {
            gravity = android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.START
            includeFontPadding = false
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        // Keep feedback inside each control's existing visible/touch bounds.
        // Transport buttons need their own backing when dragged onto bright video.
        fun styleControls(view: View) {
            if (view is android.widget.ImageButton || view.id == R.id.rewind || view.id == R.id.fastForward) {
                androidx.core.view.ViewCompat.setBackgroundTintList(view, null)
                val seekIcon = if (view.id == R.id.rewind || view.id == R.id.fastForward) {
                    view.background?.constantState?.newDrawable(view.resources)?.mutate()
                } else {
                    null
                }
                val transport = view.id == R.id.playPause || view.id == R.id.rewind || view.id == R.id.fastForward
                val shape = GradientDrawable().apply {
                    this.shape = GradientDrawable.OVAL
                    setColor(if (transport) 0x66000000 else 0x00000000)
                }
                val mask = GradientDrawable().apply {
                    this.shape = GradientDrawable.OVAL
                    setColor(android.graphics.Color.WHITE)
                }
                val content = seekIcon?.let { LayerDrawable(arrayOf(shape, it)) } ?: shape
                view.background = RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), content, mask)
            } else if (view is ViewGroup) {
                for (index in 0 until view.childCount) styleControls(view.getChildAt(index))
            }
        }
        frames.values.forEach(::styleControls)
        availability = runtimeAvailability()
        updateInteractionAccessibility()
    }

    fun hudOrientation(): HudOrientation = orientation

    fun setHudOrientation(value: HudOrientation) {
        orientation = value
        profile = store.load().profile(value, playback)
        requestLayout()
    }

    /** Applies an editor state atomically so orientation changes cannot lay out an old profile first. */
    fun setHudOrientationAndProfile(value: HudOrientation, nextProfile: HudProfile) {
        orientation = value
        profile = nextProfile
        requestLayout()
    }

    fun reloadProfile() {
        profile = store.load().profile(orientation, playback)
        requestLayout()
    }

    fun setHudProfile(value: HudProfile) {
        profile = value
        requestLayout()
    }

    fun setSafeInsetsOverride(value: Rect?) {
        val next = value?.let(::Rect)
        if (safeInsetsOverride == next) return
        safeInsetsOverride = next
        requestLayout()
    }

    fun hudProfile(): HudProfile = profile

    fun setPreviewPlayback(value: HudPlayback) {
        playback = value
        availability = playback.controls
        showPreviewContent()
        requestLayout()
    }

    fun refreshAvailability() {
        if (!refreshAvailabilityIfChanged()) requestLayout()
    }

    fun refreshAvailabilityIfChanged(): Boolean {
        val next = if (editing) playback.controls else runtimeAvailability()
        if (next == availability) return false
        availability = next
        requestLayout()
        return true
    }


    fun setLiveHud(live: Boolean) {
        if (liveHud == live) return
        playback = if (live) HudPlayback.LIVE else HudPlayback.VOD
        reloadProfile()
    }

    fun setLiveRewindEnabled(enabled: Boolean) {
        val timelineChanged = findViewById<HudTimelineContent>(R.id.timelineContent)
            ?.setLiveRewindEnabled(enabled) == true
        if (editing) {
            if (timelineChanged) requestLayout()
            return
        }
        val next = runtimeAvailability()
        if (!timelineChanged && next == availability) return
        availability = next
        requestLayout()
    }

    fun resolvedElements(): List<ResolvedHudElement> = resolved.values.toList()

    fun safeHudRect(): HudRect = safeRect(width.toFloat(), height.toFloat())

    fun setEditing(
        enabled: Boolean,
        onSelected: ((HudElementId) -> Unit)? = null,
        onDragStarted: ((HudElementId) -> Unit)? = null,
        onMoved: ((HudElementId, HudPlacement) -> Unit)? = null,
        onDropped: ((HudElementId, Boolean, HudPlacement?) -> Unit)? = null,
    ) {
        editing = enabled
        editorOnSelected = onSelected
        editorOnDragStarted = onDragStarted
        editorOnMoved = onMoved
        editorOnDropped = onDropped
        availability = if (enabled) playback.controls else runtimeAvailability()
        requestLayout()
    }

    fun updateEditorPlacement(id: HudElementId, placement: HudPlacement) {
        if (!editing || !HudElementRegistry.get(id).isMovable) return
        val base = if (profile.mode == HudProfileMode.DEFAULT) {
            materializedDefaultProfile()
        } else {
            profile
        }
        profile = base.placeFirst(id, placement.copy(autoArrange = false))
        requestLayout()
    }

    fun editorPlacement(id: HudElementId): HudPlacement? = profile.placements[id]

    fun defaultEditorPlacement(id: HudElementId): HudPlacement = defaultPlacement(id)

    fun materializedDefaultProfile(): HudProfile = HudProfile(
        mode = HudProfileMode.CUSTOM,
        globalScale = profile.globalScale,
        // CUSTOM is a sparse override layer. Keeping this empty until the
        // first actual edit preserves the shared default for the other
        // orientation and for every untouched element.
        placements = emptyMap(),
        defaultPolicyVersion = profile.defaultPolicyVersion,
        snapToGuides = profile.snapToGuides,
    )

    fun elementFrame(id: HudElementId): HudElementFrame? = frames[id]

    fun isElementActive(id: HudElementId): Boolean = resolved.containsKey(id) && frames[id]?.isActive() == true

    /**
     * Returns controls omitted from the current direct layout to the More
     * sheet, while respecting an explicit hide in a CUSTOM profile.
     */
    fun canShowInOverflow(id: HudElementId): Boolean {
        if (interactionLocked && id != HudElementId.INTERACTION_LOCK) return false
        if (id !in availability || profile.placements[id]?.enabled == false || isElementActive(id)) {
            return false
        }
        // The fixed timeline status owns the live affordance whenever it is
        // present. Do not put a redundant "seek live" row in More at the edge
        // or while rewound.
        if (id == HudElementId.GO_LIVE &&
            findViewById<View>(R.id.liveTimeGroup)?.isShown == true
        ) {
            return false
        }
        return true
    }

    fun performAction(id: HudElementId): Boolean {
        if (interactionLocked && id != HudElementId.INTERACTION_LOCK) return false
        return frames[id]?.performAction() == true
    }

    fun actionContentDescription(id: HudElementId): CharSequence? {
        if (interactionLocked && id != HudElementId.INTERACTION_LOCK) return null
        return frames[id]?.actionContentDescription()
    }

    fun isActionEnabled(id: HudElementId): Boolean {
        if (interactionLocked && id != HudElementId.INTERACTION_LOCK) return false
        return frames[id]?.isActionEnabled() == true
    }

    private fun updateInteractionAccessibility() {
        frames.forEach { (id, frame) ->
            frame.setInteractionBlocked(interactionLocked && id != HudElementId.INTERACTION_LOCK)
        }
    }

    fun isElementActive(view: View): Boolean {
        var current: View? = view
        while (current != null && current !== this) {
            if (current is HudElementFrame) {
                val id = (current.tag as? String)?.let { runCatching { HudElementId.valueOf(it) }.getOrNull() }
                return id != null && isElementActive(id)
            }
            current = current.parent as? View
        }
        return false
    }

    fun snapEditorPlacement(id: HudElementId): HudPlacement = editorSnapPreview(id).snapped

    /**
     * Computes prospective guides without changing the live placement. The
     * editor uses this while the finger is down and only commits [snapped] on
     * release.
     */
    fun editorSnapPreview(id: HudElementId, requested: HudPlacement? = null): HudEditorSnapPreview {
        val safe = safeRect(width.toFloat(), height.toFloat())
        val raw = clampEditorPlacement(id, requested ?: profile.placements[id] ?: defaultPlacement(id))
        if (!profile.snapToGuides || !HudElementRegistry.get(id).isMovable) {
            return HudEditorSnapPreview(raw, raw, emptyList())
        }
        val elements = editorElements(editorProfileWith(id, raw))
        val selected = elements.firstOrNull { it.id == id } ?: return HudEditorSnapPreview(raw, raw, emptyList())
        val (currentX, currentY) = editorPlacementAnchor(id, selected)
        val siblingElements = resolved.values.filter { it.id != id }
        val margin = HudDefaultLayout.edgeInset(safe, density)
        val inner = safe.inset(margin)
        val gap = HudDefaultLayout.SPACING * density
        val xGuides = buildList {
            add(
                HudEditorGuide(
                    HudEditorGuideAxis.VERTICAL,
                    inner.left,
                    HudEditorGuideKind.SAFE_EDGE,
                    snapCoordinate = editorAnchorForVerticalEdge(id, selected, inner.left, leftEdge = true),
                ),
            )
            add(
                HudEditorGuide(
                    HudEditorGuideAxis.VERTICAL,
                    safe.centerX,
                    HudEditorGuideKind.SAFE_CENTER,
                    snapCoordinate = editorAnchorForVisualCenter(id, selected, safe.centerX, selected.visualRect.centerY).first,
                ),
            )
            add(
                HudEditorGuide(
                    HudEditorGuideAxis.VERTICAL,
                    inner.right,
                    HudEditorGuideKind.SAFE_EDGE,
                    snapCoordinate = editorAnchorForVerticalEdge(id, selected, inner.right, leftEdge = false),
                ),
            )
            listOf(1f / 3f, 2f / 3f).forEach { fraction ->
                val coordinate = safe.left + safe.width * fraction
                add(
                    HudEditorGuide(
                        HudEditorGuideAxis.VERTICAL,
                        coordinate,
                        HudEditorGuideKind.SAFE_DIVISION,
                        snapCoordinate = editorAnchorForVisualCenter(id, selected, coordinate, selected.visualRect.centerY).first,
                    ),
                )
            }
            siblingElements.forEach { sibling ->
                val row = sibling.visualRect
                if (abs(row.centerY - selected.visualRect.centerY) <= (row.height + selected.visualRect.height) / 2f) {
                    val after = selected.visualRect.centerX > row.centerX
                    val edge = if (after) row.right + gap else row.left - gap
                    add(HudEditorGuide(
                        HudEditorGuideAxis.VERTICAL, edge, HudEditorGuideKind.SIBLING_GAP, sibling.id,
                        editorAnchorForVerticalEdge(id, selected, edge, leftEdge = after),
                    ))
                }
                add(
                    HudEditorGuide(
                        HudEditorGuideAxis.VERTICAL,
                        sibling.visualRect.centerX,
                        HudEditorGuideKind.SIBLING_CENTER,
                        sibling.id,
                        editorAnchorForVisualCenter(id, selected, sibling.visualRect.centerX, selected.visualRect.centerY).first,
                    ),
                )
                add(
                    HudEditorGuide(
                        HudEditorGuideAxis.VERTICAL,
                        sibling.visualRect.left,
                        HudEditorGuideKind.SIBLING_EDGE,
                        sibling.id,
                        editorAnchorForVerticalEdge(id, selected, sibling.visualRect.left, leftEdge = true),
                    ),
                )
                add(
                    HudEditorGuide(
                        HudEditorGuideAxis.VERTICAL,
                        sibling.visualRect.right,
                        HudEditorGuideKind.SIBLING_EDGE,
                        sibling.id,
                        editorAnchorForVerticalEdge(id, selected, sibling.visualRect.right, leftEdge = false),
                    ),
                )
            }
        }
        val yGuides = buildList {
            add(
                HudEditorGuide(
                    HudEditorGuideAxis.HORIZONTAL,
                    inner.top,
                    HudEditorGuideKind.SAFE_EDGE,
                    snapCoordinate = editorAnchorForHorizontalEdge(id, selected, inner.top, topEdge = true),
                ),
            )
            add(
                HudEditorGuide(
                    HudEditorGuideAxis.HORIZONTAL,
                    safe.centerY,
                    HudEditorGuideKind.SAFE_CENTER,
                    snapCoordinate = editorAnchorForVisualCenter(id, selected, selected.visualRect.centerX, safe.centerY).second,
                ),
            )
            val bottomGuide = safe.bottom - editorBottomClearance
            add(
                HudEditorGuide(
                    HudEditorGuideAxis.HORIZONTAL,
                    bottomGuide,
                    HudEditorGuideKind.CONTROL_BASELINE,
                    snapCoordinate = editorAnchorForHorizontalEdge(id, selected, bottomGuide, topEdge = false),
                ),
            )
            listOf(1f / 3f, 2f / 3f).forEach { fraction ->
                val coordinate = safe.top + safe.height * fraction
                add(
                    HudEditorGuide(
                        HudEditorGuideAxis.HORIZONTAL,
                        coordinate,
                        HudEditorGuideKind.SAFE_DIVISION,
                        snapCoordinate = editorAnchorForVisualCenter(id, selected, selected.visualRect.centerX, coordinate).second,
                    ),
                )
            }
            siblingElements.forEach { sibling ->
                val column = sibling.visualRect
                if (abs(column.centerX - selected.visualRect.centerX) <= (column.width + selected.visualRect.width) / 2f) {
                    val below = selected.visualRect.centerY > column.centerY
                    val edge = if (below) column.bottom + gap else column.top - gap
                    add(HudEditorGuide(
                        HudEditorGuideAxis.HORIZONTAL, edge, HudEditorGuideKind.SIBLING_GAP, sibling.id,
                        editorAnchorForHorizontalEdge(id, selected, edge, topEdge = below),
                    ))
                }
                add(
                    HudEditorGuide(
                        HudEditorGuideAxis.HORIZONTAL,
                        sibling.visualRect.centerY,
                        HudEditorGuideKind.SIBLING_CENTER,
                        sibling.id,
                        editorAnchorForVisualCenter(id, selected, selected.visualRect.centerX, sibling.visualRect.centerY).second,
                    ),
                )
                add(
                    HudEditorGuide(
                        HudEditorGuideAxis.HORIZONTAL,
                        sibling.visualRect.top,
                        HudEditorGuideKind.SIBLING_EDGE,
                        sibling.id,
                        editorAnchorForHorizontalEdge(id, selected, sibling.visualRect.top, topEdge = true),
                    ),
                )
                add(
                    HudEditorGuide(
                        HudEditorGuideAxis.HORIZONTAL,
                        sibling.visualRect.bottom,
                        HudEditorGuideKind.SIBLING_EDGE,
                        sibling.id,
                        editorAnchorForHorizontalEdge(id, selected, sibling.visualRect.bottom, topEdge = false),
                    ),
                )
            }
        }
        val guideDistance = EDITOR_SNAP_DISTANCE_DP * density
        val vertical = nearestGuide(currentX, xGuides, guideDistance)
        val horizontal = nearestGuide(currentY, yGuides, guideDistance)
        val snapped = raw.copy(
            x = ((vertical?.snapCoordinate ?: currentX) - safe.left) / safe.width.coerceAtLeast(1f),
            y = ((horizontal?.snapCoordinate ?: currentY) - safe.top) / safe.height.coerceAtLeast(1f),
        ).let { clampEditorPlacement(id, it) }
        return HudEditorSnapPreview(
            raw = raw,
            snapped = snapped,
            guides = listOfNotNull(vertical, horizontal),
        )
    }

    /** The profile coordinate is an element-specific pivot, not always its center. */
    private fun editorPlacementAnchor(id: HudElementId, element: ResolvedHudElement): Pair<Float, Float> {
        val spec = HudElementRegistry.get(id)
        return when (spec.pivot) {
            HudPivot.TOP_START -> {
                val x = if ((layoutDirection == View.LAYOUT_DIRECTION_RTL) xor element.anchorToEnd) {
                    element.visualRect.right
                } else {
                    element.visualRect.left
                }
                x to element.visualRect.top
            }
            HudPivot.BOTTOM_CENTER -> element.visualRect.centerX to element.visualRect.bottom
            HudPivot.CENTER -> element.visualRect.centerX to element.visualRect.centerY
        }
    }

    private fun editorAnchorForVisualCenter(
        id: HudElementId,
        element: ResolvedHudElement,
        centerX: Float,
        centerY: Float,
    ): Pair<Float, Float> {
        val spec = HudElementRegistry.get(id)
        val x = when (spec.pivot) {
            HudPivot.TOP_START -> if ((layoutDirection == View.LAYOUT_DIRECTION_RTL) xor element.anchorToEnd) {
                centerX + element.visualRect.width / 2f
            } else {
                centerX - element.visualRect.width / 2f
            }
            else -> centerX
        }
        val y = when (spec.pivot) {
            HudPivot.TOP_START -> centerY - element.visualRect.height / 2f
            HudPivot.BOTTOM_CENTER -> centerY + element.visualRect.height / 2f
            HudPivot.CENTER -> centerY
        }
        return x to y
    }

    private fun editorAnchorForVerticalEdge(
        id: HudElementId,
        element: ResolvedHudElement,
        coordinate: Float,
        leftEdge: Boolean,
    ): Float {
        val spec = HudElementRegistry.get(id)
        return when (spec.pivot) {
            HudPivot.TOP_START -> if ((layoutDirection == View.LAYOUT_DIRECTION_RTL) xor element.anchorToEnd) {
                if (leftEdge) coordinate + element.visualRect.width else coordinate
            } else {
                if (leftEdge) coordinate else coordinate - element.visualRect.width
            }
            else -> if (leftEdge) {
                coordinate + element.visualRect.width / 2f
            } else {
                coordinate - element.visualRect.width / 2f
            }
        }
    }

    private fun editorAnchorForHorizontalEdge(
        id: HudElementId,
        element: ResolvedHudElement,
        coordinate: Float,
        topEdge: Boolean,
    ): Float = when (HudElementRegistry.get(id).pivot) {
        HudPivot.TOP_START -> if (topEdge) coordinate else coordinate - element.visualRect.height
        HudPivot.BOTTOM_CENTER -> if (topEdge) coordinate + element.visualRect.height else coordinate
        HudPivot.CENTER -> if (topEdge) {
            coordinate + element.visualRect.height / 2f
        } else {
            coordinate - element.visualRect.height / 2f
        }
    }

    /** Returns a placement that centers the selected visual control on another element. */
    fun editorPlacementAlignedTo(id: HudElementId, targetId: HudElementId): HudPlacement? {
        if (id == targetId || !HudElementRegistry.get(id).isMovable) return null
        val current = profile.placements[id] ?: defaultPlacement(id)
        val elements = editorElements(editorProfileWith(id, current)).associateBy { it.id }
        val selected = elements[id] ?: return null
        val target = elements[targetId] ?: return null
        val (x, y) = editorAnchorForVisualCenter(
            id,
            selected,
            target.visualRect.centerX,
            target.visualRect.centerY,
        )
        val safe = safeRect(width.toFloat(), height.toFloat())
        return current.copy(
            enabled = true,
            timeDock = null,
            timeLiftDp = 0,
            autoArrange = false,
            x = ((x - safe.left) / safe.width.coerceAtLeast(1f)).coerceIn(0f, 1f),
            y = ((y - safe.top) / safe.height.coerceAtLeast(1f)).coerceIn(0f, 1f),
        ).let { clampEditorPlacement(id, it) }
    }

    /** Returns a placement aligned to the safe video canvas, using visual edges. */
    fun editorPlacementAlignedToCanvas(
        id: HudElementId,
        horizontal: HudEditorHorizontalAlignment? = null,
        vertical: HudEditorVerticalAlignment? = null,
    ): HudPlacement? {
        if (!HudElementRegistry.get(id).isMovable) return null
        val current = profile.placements[id] ?: defaultPlacement(id)
        val selected = editorElements(editorProfileWith(id, current)).firstOrNull { it.id == id } ?: return null
        val safe = safeRect(width.toFloat(), height.toFloat())
        val inner = safe.inset(HudDefaultLayout.edgeInset(safe, density))
            .copy(bottom = safe.bottom - editorBottomClearance)
        val desiredCenterX = when (horizontal) {
            HudEditorHorizontalAlignment.LEFT -> inner.left + selected.visualRect.width / 2f
            HudEditorHorizontalAlignment.CENTER -> safe.centerX
            HudEditorHorizontalAlignment.RIGHT -> inner.right - selected.visualRect.width / 2f
            null -> selected.visualRect.centerX
        }
        val desiredCenterY = when (vertical) {
            HudEditorVerticalAlignment.TOP -> inner.top + selected.visualRect.height / 2f
            HudEditorVerticalAlignment.CENTER -> safe.centerY
            HudEditorVerticalAlignment.BOTTOM -> inner.bottom - selected.visualRect.height / 2f
            null -> selected.visualRect.centerY
        }
        val x = when (horizontal) {
            HudEditorHorizontalAlignment.LEFT -> editorAnchorForVerticalEdge(id, selected, inner.left, leftEdge = true)
            HudEditorHorizontalAlignment.RIGHT -> editorAnchorForVerticalEdge(id, selected, inner.right, leftEdge = false)
            else -> editorAnchorForVisualCenter(id, selected, desiredCenterX, desiredCenterY).first
        }
        val y = when (vertical) {
            HudEditorVerticalAlignment.TOP -> editorAnchorForHorizontalEdge(id, selected, inner.top, topEdge = true)
            HudEditorVerticalAlignment.BOTTOM -> editorAnchorForHorizontalEdge(id, selected, inner.bottom, topEdge = false)
            else -> editorAnchorForVisualCenter(id, selected, desiredCenterX, desiredCenterY).second
        }
        return current.copy(
            enabled = true,
            timeDock = null,
            timeLiftDp = 0,
            autoArrange = false,
            x = ((x - safe.left) / safe.width.coerceAtLeast(1f)).coerceIn(0f, 1f),
            y = ((y - safe.top) / safe.height.coerceAtLeast(1f)).coerceIn(0f, 1f),
        ).let { clampEditorPlacement(id, it) }
    }

    /**
     * Repairs a user's requested placement by moving only the selected control
     * the smallest useful distance. This is intentionally bounded: a drag can
     * be corrected around a nearby default control, but it can never silently
     * rearrange a carefully customized layout.
     */
    fun repairEditorPlacement(
        id: HudElementId,
        requested: HudPlacement,
        dragStart: HudPlacement? = null,
    ): HudPlacement? {
        if (!HudElementRegistry.get(id).isMovable) return null
        val raw = clampEditorPlacement(id, requested)
        if (!raw.enabled) return raw
        val rawProfile = editorProfileWith(id, raw)
        if (editorProfileIsLegal(rawProfile, affectedIds = setOf(id))) return raw

        val safe = safeRect(width.toFloat(), height.toFloat())
        val maximumCorrection = EDITOR_MAX_AUTONUDGE_DP * density
        val gap = EDITOR_AUTONUDGE_GAP_DP * density
        val bottomLimit = safe.bottom - editorBottomClearance
        val rawRect = editorElements(rawProfile).firstOrNull { it.id == id }?.visualRect ?: return null
        val startRect = dragStart?.let { start ->
            editorElements(editorProfileWith(id, start)).firstOrNull { it.id == id }?.visualRect
        }
        // Edge alignment can change the stored horizontal pivot without moving
        // the control. Measure intent and corrections in visible coordinates.
        val intendedDx = startRect?.let { rawRect.centerX - it.centerX } ?: 0f
        val intendedDy = startRect?.let { rawRect.centerY - it.centerY } ?: 0f

        data class Candidate(
            val placement: HudPlacement,
            val profile: HudProfile,
            val element: ResolvedHudElement,
            val blockers: Set<HudElementId>,
            val bottomViolation: Boolean,
            val correctionDistance: Float,
            val intentPenalty: Int,
        )

        data class Score(
            val collisions: Int,
            val intentPenalty: Int,
            val correctionDistance: Float,
        ) : Comparable<Score> {
            override fun compareTo(other: Score): Int =
                collisions.compareTo(other.collisions).takeIf { it != 0 }
                    ?: intentPenalty.compareTo(other.intentPenalty).takeIf { it != 0 }
                    ?: correctionDistance.compareTo(other.correctionDistance)
        }

        fun intentPenalty(dx: Float, dy: Float): Int {
            var penalty = 0
            if (intendedDx != 0f && dx * intendedDx < 0f) penalty++
            if (intendedDy != 0f && dy * intendedDy < 0f) penalty++
            return penalty
        }

        fun candidate(placement: HudPlacement): Candidate? {
            val clamped = clampEditorPlacement(id, placement.copy(enabled = true))
            val profile = editorProfileWith(id, clamped)
            val element = editorElements(profile).firstOrNull { it.id == id } ?: return null
            val correctionX = element.visualRect.centerX - rawRect.centerX
            val correctionY = element.visualRect.centerY - rawRect.centerY
            val distance = kotlin.math.sqrt(correctionX * correctionX + correctionY * correctionY)
            if (distance > maximumCorrection + 0.5f) return null
            return Candidate(
                placement = clamped,
                profile = profile,
                element = element,
                blockers = editorCollisionIds(id, clamped, profile),
                bottomViolation = element.visualRect.bottom > bottomLimit + 0.5f,
                correctionDistance = distance,
                intentPenalty = intentPenalty(correctionX, correctionY),
            )
        }

        fun score(value: Candidate): Score = Score(
            collisions = value.blockers.size + if (value.bottomViolation) 1 else 0,
            intentPenalty = value.intentPenalty,
            correctionDistance = value.correctionDistance,
        )

        fun isLegal(value: Candidate): Boolean =
            !value.bottomViolation && value.blockers.isEmpty() &&
                editorProfileIsLegal(value.profile, affectedIds = setOf(id))

        fun translated(value: Candidate, dx: Float, dy: Float): Candidate? {
            if (dx == 0f && dy == 0f) return null
            return candidate(
                value.placement.copy(
                    x = value.placement.x + dx / safe.width.coerceAtLeast(1f),
                    y = value.placement.y + dy / safe.height.coerceAtLeast(1f),
                ),
            )
        }

        fun neighbors(value: Candidate): List<Candidate> {
            val result = mutableListOf<Candidate>()
            value.blockers.forEach { blockerId ->
                val blocker = editorElements(value.profile).firstOrNull { it.id == blockerId } ?: return@forEach
                val selected = value.element.visualRect
                val blockerRect = blocker.visualRect
                result += listOfNotNull(
                    translated(value, blockerRect.left - gap - selected.right, 0f),
                    translated(value, blockerRect.right + gap - selected.left, 0f),
                    translated(value, 0f, blockerRect.top - gap - selected.bottom),
                    translated(value, 0f, blockerRect.bottom + gap - selected.top),
                )
            }
            if (value.bottomViolation) {
                result += listOfNotNull(translated(value, 0f, bottomLimit - value.element.visualRect.bottom))
            }
            return result
                .distinctBy { Triple(it.placement.x, it.placement.y, it.placement.anchorToEnd) }
                .sortedWith(Comparator { left, right -> score(left).compareTo(score(right)) })
        }

        val initial = candidate(raw) ?: return null
        val frontier = ArrayDeque<Candidate>().apply { add(initial) }
        val visited = mutableSetOf<Triple<Int, Int, Boolean>>()
        fun key(value: HudPlacement): Triple<Int, Int, Boolean> = Triple(
            (value.x * 10000f).roundToInt(),
            (value.y * 10000f).roundToInt(),
            value.anchorToEnd,
        )
        visited += key(initial.placement)
        var best = initial
        repeat(6) {
            val levelSize = frontier.size
            repeat(levelSize) {
                val current = frontier.removeFirst()
                if (score(current) < score(best)) best = current
                if (isLegal(current)) return current.placement
                neighbors(current).forEach { next ->
                    if (visited.add(key(next.placement))) frontier.addLast(next)
                }
            }
            if (frontier.isEmpty()) return@repeat
        }
        return best.takeIf(::isLegal)?.placement
    }

    /** Rejoin the responsive rows, keeping hidden controls and extra actions.
     * Reject a fit that would silently send any visible control to More. */
    fun autoFitProfile(): HudProfile? {
        val required = resolved.keys + profile.placements.filter { (id, value) ->
            value.enabled && id in playback.controls
        }.keys
        val base = profile.copy(mode = HudProfileMode.CUSTOM, placements = emptyMap(), placementOrder = emptyList())
        val defaults = editorElements(base).mapTo(mutableSetOf()) { it.id }
        val placements = profile.placements.toMutableMap()
        profile.placements.forEach { (id, value) ->
            if (!value.enabled || id !in playback.controls) return@forEach
            when {
                id in defaults -> placements.remove(id)
                HudDefaultLayout.isAutoArrangeBottomAction(id) -> placements[id] = value.copy(autoArrange = true)
                else -> placements[id] = HudDefaultLayout.semanticFallback(id, orientation).copy(enabled = true)
            }
        }
        var scale = profile.globalScale
        while (true) {
            val candidate = base.copy(globalScale = scale, placements = placements)
            val elements = editorElements(candidate, packed = true)
            if (elements.map { it.id }.containsAll(required) &&
                elements.none { editorViolatesBottomChrome(it) || editorViolatesChatGesture(it) } &&
                elements.none { a -> elements.any { b -> a.id != b.id && a.visualRect.overlaps(b.visualRect) } }
            ) return candidate
            if (scale <= HudScale.GLOBAL_MIN) return null
            scale = (scale - .05f).coerceAtLeast(HudScale.GLOBAL_MIN)
        }
    }

    // A precise move may neither snap back to a guide nor push a neighbour aside.
    internal fun nudgeEditorControl(id: HudElementId, dx: Int, dy: Int): HudProfile? {
        if (!editing || editorDragging || !HudElementRegistry.get(id).isMovable) return null
        val safe = safeHudRect()
        if (safe.width <= 0f || safe.height <= 0f) return null
        // A second press can arrive after setHudProfile but before onMeasure.
        val before = if (isLayoutRequested && profile.mode == HudProfileMode.CUSTOM) {
            editorElements(profile, packed = true).associateBy { it.id }
        } else resolved
        val current = before[id] ?: return null
        val base = profile.placements[id] ?: HudPlacement(
            true, 0f, 0f, 1f,
            useDefaultMetadataWidth = id == HudElementId.STREAM_INFO,
        )
        val start = visiblePlacement(id, current, base)
        val requested = start.copy(
            x = start.x + dx * density / safe.width,
            y = start.y + dy * density / safe.height,
            autoArrange = false,
        )
        val candidate = profile.placeFirst(id, clampEditorPlacement(id, requested))
        val moved = editorElements(candidate, packed = true).associateBy { it.id }
        val target = moved[id] ?: return null
        if (editorViolatesBottomChrome(target) || editorViolatesChatGesture(target)) return null
        for ((key, element) in before) {
            val rect = moved[key]?.visualRect ?: return null
            val expected = if (key == id) element.visualRect.offsetBy(dx * density, dy * density) else element.visualRect
            if (abs(rect.left - expected.left) > 0.1f || abs(rect.right - expected.right) > 0.1f ||
                abs(rect.top - expected.top) > 0.1f || abs(rect.bottom - expected.bottom) > 0.1f
            ) return null
        }
        return candidate
    }

    /** Keep the selected pivot fixed. Other controls retain their saved
     * preferences and return to them when the obstruction goes away. */
    fun placeEditorControl(id: HudElementId, placement: HudPlacement): HudProfile? {
        val candidate = profile.placeFirst(id, placement)
        val elements = editorElements(candidate, packed = true)
        val selected = elements.firstOrNull { it.id == id } ?: return null
        val required = if (editorDragging) dragStartIds else resolved.keys
        if (!elements.map { it.id }.containsAll(required)) return null
        if (elements.any(::editorViolatesChatGesture)) return null
        val target = editorElements(candidate).firstOrNull { it.id == id } ?: return null
        if (target.visualRect != selected.visualRect || editorViolatesBottomChrome(selected)) return null
        return candidate
    }

    fun dockAtBaseline(id: HudElementId, value: HudPlacement): HudPlacement {
        if (id != HudElementId.TIME_STATUS || value.timeDock != null) return value
        val safe = safeHudRect()
        val rect = editorElements(editorProfileWith(id, value)).firstOrNull { it.id == id }?.visualRect ?: return value
        val baseline = safe.bottom - editorBottomClearance
        if (abs(rect.bottom - baseline) > 1f) return value
        val inset = HudDefaultLayout.edgeInset(safe, density)
        val dock = when {
            abs(rect.left - safe.left - inset) <= 1f -> HudEditorHorizontalAlignment.LEFT
            abs(rect.centerX - safe.centerX) <= 1f -> HudEditorHorizontalAlignment.CENTER
            abs(rect.right - safe.right + inset) <= 1f -> HudEditorHorizontalAlignment.RIGHT
            else -> null
        }
        return value.copy(timeDock = dock, timeLiftDp = 0)
    }

    fun resolveEditorDrop(
        id: HudElementId,
        dragStart: HudPlacement,
        requested: HudPlacement,
    ): HudEditorDropResult {
        if (!HudElementRegistry.get(id).isMovable) {
            return HudEditorDropResult(
                profile = null,
                selectedPlacement = null,
                movedElements = emptySet(),
                kind = HudEditorDropKind.REJECTED,
                guides = emptyList(),
                blockers = emptySet(),
                explanation = "Playback timeline is fixed to the bottom of the video",
            )
        }
        val raw = clampEditorPlacement(id, requested)
        val snap = editorSnapPreview(id, raw)
        for (target in listOf(snap.snapped, raw).distinct()) {
            val value = if (profile.snapToGuides) dockAtBaseline(id, target) else target
            val candidate = placeEditorControl(id, value) ?: continue
            val snapped = target == snap.snapped && snap.guides.isNotEmpty()
            return HudEditorDropResult(
                profile = candidate,
                selectedPlacement = value,
                movedElements = setOf(id) + editorCollisionIds(id, value),
                kind = if (snapped) HudEditorDropKind.SNAPPED else HudEditorDropKind.RAW,
                guides = if (snapped) snap.guides else emptyList(),
                blockers = emptySet(),
                explanation = null,
            )
        }

        // Only move the selected control if exact placement would lose a
        // neighbor or block the chat gesture.
        val rawProfile = editorProfileWith(id, raw)
        val rawBlockers = editorCollisionIds(id, raw, rawProfile)
        val repaired = repairEditorPlacement(id, raw, dragStart)
        val repairedProfile = repaired?.let { placeEditorControl(id, it) }
        if (repairedProfile != null) {
            return HudEditorDropResult(
                profile = repairedProfile,
                selectedPlacement = repaired,
                movedElements = changedElements(profile, repairedProfile),
                kind = HudEditorDropKind.NUDGED,
                guides = snap.guides,
                blockers = rawBlockers,
                explanation = null,
            )
        }

        return HudEditorDropResult(
            profile = null,
            selectedPlacement = null,
            movedElements = emptySet(),
            kind = HudEditorDropKind.REJECTED,
            guides = emptyList(),
            blockers = rawBlockers,
            explanation = if (editorElements(rawProfile).firstOrNull { it.id == id }
                    ?.let(::editorViolatesChatGesture) == true
            ) {
                "Keep skip buttons outside the center double-tap chat area"
            } else {
                "No legal position without moving ${elementLabel(id)} or a fixed control"
            },
        )
    }

    fun clampEditorPlacement(id: HudElementId, placement: HudPlacement): HudPlacement {
        if (!HudElementRegistry.get(id).isMovable) return placement
        val safe = safeRect(width.toFloat(), height.toFloat())
        val testProfile = profile.copy(mode = HudProfileMode.CUSTOM, placements = profile.placements + (id to placement))
        val test = editorElements(testProfile).firstOrNull { it.id == id } ?: return placement
        val spec = HudElementRegistry.get(id)
        val rtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
        // Pin only explicit edge placements. Existing saved coordinates keep their semantics.
        val anchorToEnd = if (id == HudElementId.TIME_STATUS) {
            when {
                abs((if (rtl) test.visualRect.left - safe.left else safe.right - test.visualRect.right)) <= 1f -> true
                abs((if (rtl) safe.right - test.visualRect.right else test.visualRect.left - safe.left)) <= 1f -> false
                else -> placement.anchorToEnd
            }
        } else false
        val x = when (spec.pivot) {
            HudPivot.TOP_START -> if (rtl xor anchorToEnd) test.visualRect.right else test.visualRect.left
            else -> test.visualRect.centerX
        }
        val y = when (spec.pivot) {
            HudPivot.TOP_START -> test.visualRect.top
            HudPivot.BOTTOM_CENTER -> test.visualRect.bottom
            HudPivot.CENTER -> test.visualRect.centerY
        }
        return placement.copy(
            x = ((x - safe.left) / safe.width.coerceAtLeast(1f)).coerceIn(0f, 1f),
            y = ((y - safe.top) / safe.height.coerceAtLeast(1f)).coerceIn(0f, 1f),
            anchorToEnd = anchorToEnd,
        )
    }

    private fun editorProfileWith(id: HudElementId, placement: HudPlacement): HudProfile =
        profile.copy(
            mode = HudProfileMode.CUSTOM,
            placements = profile.placements + (id to placement),
        )

    private fun editorElements(candidateProfile: HudProfile, packed: Boolean = false): List<ResolvedHudElement> {
        val safe = safeRect(width.toFloat(), height.toFloat())
        val customProfile = candidateProfile.copy(mode = HudProfileMode.CUSTOM)
        val sizes = currentCanonicalMeasuredSizes()
        return resolveMeasured(safe, customProfile, playback.controls, sizes, previewDrop = !packed)
    }

    private fun editorProfileIsLegal(
        candidateProfile: HudProfile,
        selectedId: HudElementId? = null,
        affectedIds: Set<HudElementId>? = null,
    ): Boolean {
        val safe = safeRect(width.toFloat(), height.toFloat())
        val elements = editorElements(candidateProfile)
        if (selectedId != null) {
            val selected = elements.firstOrNull { it.id == selectedId } ?: return false
            if (!selected.visualRect.isInside(safe) || editorViolatesBottomChrome(selected) ||
                editorViolatesChatGesture(selected)
            ) return false
            return editorCollisionIds(selectedId, selectedPlacement(selectedId, selected, candidateProfile), candidateProfile).isEmpty()
        }
        return elements.all { element ->
            element.visualRect.isInside(safe) &&
                (affectedIds == null || element.id !in affectedIds ||
                    (!editorViolatesBottomChrome(element) && !editorViolatesChatGesture(element)))
        } &&
            !hasOverlappingElements(elements, affectedIds)
    }

    private fun hasOverlappingElements(elements: List<ResolvedHudElement>, affectedIds: Set<HudElementId>? = null): Boolean {
        for (i in elements.indices) {
            val first = elements[i]
            for (j in i + 1 until elements.size) {
                val second = elements[j]
                if (affectedIds != null && first.id !in affectedIds && second.id !in affectedIds) continue
                if (first.visualRect.overlaps(second.visualRect)) return true
            }
        }
        return false
    }

    private fun editorViolatesBottomChrome(element: ResolvedHudElement): Boolean =
        element.visualRect.bottom >
            safeRect(width.toFloat(), height.toFloat()).bottom - editorBottomClearance + 0.5f

    private fun editorViolatesChatGesture(element: ResolvedHudElement): Boolean {
        if (element.id != HudElementId.SEEK_BACK && element.id != HudElementId.SEEK_FORWARD) return false
        if (orientation != HudOrientation.LANDSCAPE) return false
        val preferences = context.prefs()
        if (!preferences.getBoolean(C.PLAYER_DOUBLE_TAP, true) || !preferences.isChatEnabled()) return false
        val safe = safeRect(width.toFloat(), height.toFloat())
        val chatGestureRect = HudRect(width * 0.4f, safe.top, width * 0.6f, safe.bottom)
        return element.visualRect.overlaps(chatGestureRect)
    }

    private fun selectedPlacement(
        id: HudElementId,
        element: ResolvedHudElement,
        candidateProfile: HudProfile,
    ): HudPlacement {
        return candidateProfile.placements[id] ?: visiblePlacement(id, element, HudPlacement(true, 0f, 0f, 1f))
    }

    private fun visiblePlacement(id: HudElementId, element: ResolvedHudElement, base: HudPlacement): HudPlacement {
        val safe = safeRect(width.toFloat(), height.toFloat())
        val spec = HudElementRegistry.get(id)
        val x = when (spec.pivot) {
            HudPivot.TOP_START -> if ((layoutDirection == View.LAYOUT_DIRECTION_RTL) xor element.anchorToEnd) element.visualRect.right else element.visualRect.left
            else -> element.visualRect.centerX
        }
        val y = when (spec.pivot) {
            HudPivot.TOP_START -> element.visualRect.top
            HudPivot.BOTTOM_CENTER -> element.visualRect.bottom
            HudPivot.CENTER -> element.visualRect.centerY
        }
        return base.copy(
            x = ((x - safe.left) / safe.width.coerceAtLeast(1f)).coerceIn(0f, 1f),
            y = ((y - safe.top) / safe.height.coerceAtLeast(1f)).coerceIn(0f, 1f),
            anchorToEnd = element.anchorToEnd,
            timeDock = null,
            timeLiftDp = 0,
        )
    }

    fun editorCollisionIds(
        id: HudElementId,
        placement: HudPlacement,
        candidateProfile: HudProfile = editorProfileWith(id, placement),
    ): Set<HudElementId> {
        val elements = editorElements(candidateProfile)
        val candidate = elements.firstOrNull { it.id == id } ?: return emptySet()
        return elements
            .asSequence()
            .filter { it.id != id && it.visualRect.overlaps(candidate.visualRect) }
            .mapTo(linkedSetOf()) { it.id }
    }

    private fun elementLabel(id: HudElementId): String = id.name
        .replace('_', ' ')
        .lowercase()
        .replaceFirstChar(Char::uppercase)

    private fun changedElements(before: HudProfile, after: HudProfile): Set<HudElementId> =
        HudElementRegistry.activeIds.filterTo(linkedSetOf()) { id ->
            before.placements[id] != after.placements[id]
        }

    private fun nearestGuide(
        coordinate: Float,
        guides: List<HudEditorGuide>,
        threshold: Float,
    ): HudEditorGuide? {
        fun priority(guide: HudEditorGuide): Int = when (guide.kind) {
            HudEditorGuideKind.SAFE_CENTER -> 0
            HudEditorGuideKind.SAFE_EDGE -> 1
            HudEditorGuideKind.SIBLING_GAP -> 2
            HudEditorGuideKind.SAFE_DIVISION -> 6
            HudEditorGuideKind.SIBLING_CENTER -> 3
            HudEditorGuideKind.SIBLING_EDGE -> 4
            HudEditorGuideKind.CONTROL_BASELINE -> 5
        }
        return guides.minWithOrNull(
            compareBy<HudEditorGuide>(
                // Near the canvas anchors, prefer precise alignment even if
                // a sibling edge happens to be a pixel closer.
                { guide ->
                    val canvas = guide.kind == HudEditorGuideKind.SAFE_CENTER ||
                        guide.kind == HudEditorGuideKind.SAFE_EDGE || guide.kind == HudEditorGuideKind.CONTROL_BASELINE ||
                        guide.kind == HudEditorGuideKind.SIBLING_GAP
                    if (canvas && abs(guide.snapCoordinate - coordinate) <= threshold / 2f) 0 else 1
                },
                { abs(it.snapCoordinate - coordinate) },
                { priority(it) },
                { it.source?.ordinal ?: -1 },
                { it.snapCoordinate },
            ),
        )?.takeIf { abs(it.snapCoordinate - coordinate) <= threshold }
    }

    /**
     * False for an enabled control the layout omits from the canvas, such as a
     * compact bottom-row control that would overlap protected transport bounds.
     */
    fun editorDrawsElement(candidateProfile: HudProfile, id: HudElementId): Boolean =
        editorElements(candidateProfile, packed = true).any { it.id == id }

    fun editorProfileHasCollision(candidateProfile: HudProfile): Boolean {
        val elements = editorElements(candidateProfile)
        return elements.any(::editorViolatesChatGesture) || hasOverlappingElements(elements)
    }

    fun collisionFreeEditorPlacement(id: HudElementId, placement: HudPlacement): HudPlacement? {
        repairEditorPlacement(id, placement.copy(enabled = true))?.let { return it }
        val semantic = HudDefaultLayout.semanticFallback(
            id,
            orientation,
            profile.defaultPolicyVersion,
        ).copy(
            enabled = true,
            scale = placement.scale,
        )
        val candidates = buildList {
            add(placement)
            add(semantic)
            listOf(.08f, .24f, .40f, .60f, .76f, .92f).forEach { x ->
                listOf(.88f, .72f, .50f, .20f).forEach { y ->
                    add(placement.copy(enabled = true, x = x, y = y))
                }
            }
        }
        return candidates
            .asSequence()
            .map { clampEditorPlacement(id, it.copy(enabled = true)) }
            .mapNotNull { candidate ->
                repairEditorPlacement(id, candidate) ?: candidate.takeIf {
                    editorProfileIsLegal(editorProfileWith(id, it), affectedIds = setOf(id))
                }
            }
            .firstOrNull { editorProfileIsLegal(editorProfileWith(id, it), affectedIds = setOf(id)) }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val traceHudMeasure = BuildConfig.PERF_DIAGNOSTICS
        if (traceHudMeasure) {
            val state = if (isShown) "visible" else "hidden"
            Trace.beginSection("Xtra.PlayerHud.onMeasure.$state")
        }
        try {
            measureHud(widthMeasureSpec, heightMeasureSpec)
        } finally {
            if (traceHudMeasure) Trace.endSection()
        }
    }

    private fun measureHud(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val measuredWidth = MeasureSpec.getSize(widthMeasureSpec).coerceAtLeast(1)
        val measuredHeight = MeasureSpec.getSize(heightMeasureSpec).coerceAtLeast(1)
        val safe = safeRect(measuredWidth.toFloat(), measuredHeight.toFloat())
        measuredSafeRect = safe
        val compact = safe.height < 260f * density
        findViewById<HudTimelineContent>(R.id.timelineContent)?.measure(
            MeasureSpec.makeMeasureSpec(safe.width.roundToInt().coerceAtLeast(1), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(
                (HudDefaultLayout.TIMELINE_TOUCH_TARGET_HEIGHT * density).roundToInt()
                    .coerceAtMost(safe.height.roundToInt().coerceAtLeast(1)),
                MeasureSpec.EXACTLY,
            ),
        )
        val inputs = if (editing) null else FrameInputs(
            safe, orientation, profile, playback, availability, layoutDirection,
            store.loadTimelineTimePosition(), findViewById<TextView>(R.id.liveTimeGroup).isClickable,
        )
        if (inputs == null || inputs != lastFrameInputs || !reuseFrameGeometry(safe)) {
            measureFrames(safe, compact)
            lastFrameInputs = inputs
        }
        edgeMarker?.let { marker ->
            val radius = edgeMarkerBar?.edgeMarkerRadiusPx() ?: 0f
            val size = (radius * 2f).roundToInt().coerceAtLeast(0)
            marker.measure(
                MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY),
            )
        }
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child !is HudElementFrame && child !is HudTimelineContent && child !== edgeMarker) {
                child.measure(
                    MeasureSpec.makeMeasureSpec(measuredWidth, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(measuredHeight, MeasureSpec.EXACTLY),
                )
            }
        }
        setMeasuredDimension(
            resolveSize(measuredWidth, widthMeasureSpec),
            resolveSize(measuredHeight, heightMeasureSpec),
        )
    }

    // Clock and buffer updates often replace digits without changing either row's size.
    // Keep measuring the timeline and overlays independently, even on a geometry hit.
    private fun reuseFrameGeometry(safe: HudRect): Boolean {
        val id = HudElementId.TIME_STATUS
        if (frames.any { (key, frame) -> key != id && frame.isLayoutRequested }) return false
        val frame = frames[id] ?: return true
        if (!frame.isLayoutRequested) return true
        val status = resolved[id] ?: return false
        val previous = timeMeasurements.entries.singleOrNull() ?: return false
        if (previous.key != status.effectiveScale) return false
        val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        // The default clock is already at its canonical scale. Custom scales
        // need both measurements since text rounding can differ at each size.
        val scale = status.effectiveScale
        if (scale != 1f) frame.resetPresentationMetrics()
        frame.measureNatural(unspecified, unspecified)
        if (measuredTimeRows(1f, frame.naturalVisualSize()) != canonicalTimeRows) return false
        if (scale != 1f) {
            frame.applyPresentationScale(scale)
            frame.measureNatural(unspecified, unspecified)
        }
        if (measuredTimeRows(scale, frame.naturalVisualSize()) != previous.value) return false
        frame.measure(
            MeasureSpec.makeMeasureSpec(status.hitRect.width.roundToInt().coerceAtLeast(1), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(status.hitRect.height.roundToInt().coerceAtLeast(1), MeasureSpec.EXACTLY),
        )
        return true
    }

    private fun measureFrames(safe: HudRect, compact: Boolean) {
        frames.values.forEach(HudElementFrame::resetPresentationMetrics)
        if (compactMetricsApplied != compact) {
            applyCompactMetrics(compact)
            compactMetricsApplied = compact
        }
        applyMetadataWidth(safe)
        frames.values.forEach(HudElementFrame::captureCanonicalPresentationMetrics)
        val frameWidthSpec = MeasureSpec.makeMeasureSpec(safe.width.roundToInt().coerceAtLeast(1), MeasureSpec.AT_MOST)
        val frameHeightSpec = MeasureSpec.makeMeasureSpec(safe.height.roundToInt().coerceAtLeast(1), MeasureSpec.AT_MOST)
        val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val measuredSizes = frames.mapValues { (id, frame) ->
            if (id == HudElementId.TIME_STATUS) {
                frame.measureNatural(unspecified, unspecified)
                val rows = measuredTimeRows(1f, frame.naturalVisualSize())
                canonicalTimeRows = rows
                rows.stacked.visualSize
            } else {
                frame.measureNatural(frameWidthSpec, frameHeightSpec)
                frame.naturalVisualSize()
            }
        }
        canonicalMeasuredSizes = measuredSizes
        timeMeasurements.clear()
        resolved = resolveMeasured(safe, profile, availability, measuredSizes, applyToView = true).associateBy { it.id }
        frames.forEach { (id, frame) ->
            val element = resolved[id]
            frame.setGeometry(element)
            frame.setActive(element != null)
            frame.setInteractionBlocked(interactionLocked && id != HudElementId.INTERACTION_LOCK)
            if (element != null) {
                frame.applyPresentationScale(element.effectiveScale)
                frame.measure(
                    MeasureSpec.makeMeasureSpec(element.hitRect.width.roundToInt().coerceAtLeast(1), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(element.hitRect.height.roundToInt().coerceAtLeast(1), MeasureSpec.EXACTLY),
                )
            }
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val fixedTimeline = findViewById<HudTimelineContent>(R.id.timelineContent)
        val safe = safeRect(width.toFloat(), height.toFloat())
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child is HudElementFrame) {
                val rect = resolved[(child.tag as? String)?.let { runCatching { HudElementId.valueOf(it) }.getOrNull() }]
                    ?.hitRect
                if (rect != null) {
                    child.layout(rect.left.roundToInt(), rect.top.roundToInt(), rect.right.roundToInt(), rect.bottom.roundToInt())
                } else {
                    child.layout(0, 0, 0, 0)
                }
            } else if (child === fixedTimeline) {
                child.layout(
                    safe.left.roundToInt(),
                    (safe.bottom - child.measuredHeight).roundToInt(),
                    safe.right.roundToInt(),
                    safe.bottom.roundToInt(),
                )
            } else if (child === edgeMarker) {
                child.layout(0, 0, child.measuredWidth, child.measuredHeight)
            } else {
                child.layout(0, 0, width, height)
            }
        }
        updateEdgeMarker()
        // Measurement can precede the video's new layout during rotation.
        // Paused playback must also resolve geometry against its final viewport.
        if (safe != measuredSafeRect) {
            removeCallbacks(refreshViewportLayout)
            postOnAnimation(refreshViewportLayout)
        }
    }

    private fun updateEdgeMarker() {
        val marker = edgeMarker ?: return
        val bar = edgeMarkerBar ?: run {
            marker.visibility = GONE
            return
        }
        val fraction = bar.edgeMarkerFraction()
        if (bar.visibility != VISIBLE || fraction == null || bar.width <= 0 || bar.height <= 0) {
            marker.visibility = GONE
            return
        }
        val radius = bar.edgeMarkerRadiusPx()
        if (radius <= 0f) {
            marker.visibility = GONE
            return
        }
        val barRect = edgeMarkerBounds
        barRect.set(0, 0, bar.width, bar.height)
        offsetDescendantRectToMyCoords(bar, barRect)
        val centerX = barRect.left + bar.edgeMarkerCenterX(fraction)
        val size = (radius * 2f).roundToInt().coerceAtLeast(1)
        marker.setMarkerColor(bar.edgeMarkerColor())
        marker.visibility = VISIBLE
        val markerLeft = (centerX - size / 2f).roundToInt()
        // The line is painted on the last pixels of the video. Center the knob
        // on the line itself, like a conventional video player, instead of
        // floating it wholly above the boundary. PlayerHudLayout and its
        // player/preview hosts deliberately allow this small overflow.
        val lineCenterY = barRect.top + bar.edgeMarkerLineCenterY()
        val markerTop = (lineCenterY - size / 2f).roundToInt()
        marker.layout(markerLeft, markerTop, markerLeft + size, markerTop + size)
    }

    private class EdgeMarkerView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        fun setMarkerColor(color: Int) {
            if (paint.color != color) {
                paint.color = color
                invalidate()
            }
        }

        override fun onDraw(canvas: Canvas) {
            val radius = minOf(width, height) / 2f
            if (radius > 0f) canvas.drawCircle(width / 2f, height / 2f, radius, paint)
        }
    }

    /**
     * A live control can sit over the upper part of the 48dp scrub target.
     * Let it handle taps normally while the bar evaluates the same gesture
     * with its existing direction, slop and multi-pointer rules.
     */
    private fun dispatchPlaybackTouch(event: MotionEvent): Boolean {
        val bar = edgeMarkerBar ?: return super.dispatchTouchEvent(event)
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            sharingScrub = false
            val handled = super.dispatchTouchEvent(event)
            // If the bar already received DOWN through ordinary dispatch,
            // it owns the gesture and must not receive a second copy.
            if (!handled || !liveHud || bar.hasPendingScrub || !bar.isShown || !bar.isEnabled) return handled
            bar.getDrawingRect(scrubBounds)
            offsetDescendantRectToMyCoords(bar, scrubBounds)
            if (scrubBounds.contains(event.x.toInt(), event.y.toInt())) {
                sharingScrub = dispatchToBar(bar, event)
            }
            return handled
        }
        if (!sharingScrub) return super.dispatchTouchEvent(event)

        val wasScrubbing = bar.isTouchScrubbing
        dispatchToBar(bar, event)
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) sharingScrub = false
        if (wasScrubbing) return true
        if (!bar.isTouchScrubbing) return super.dispatchTouchEvent(event)

        // The drag won. Cancel the original child exactly once, including
        // its pressed state and any pending click or long press.
        val cancel = MotionEvent.obtain(event)
        try {
            cancel.action = MotionEvent.ACTION_CANCEL
            super.dispatchTouchEvent(cancel)
        } finally {
            cancel.recycle()
        }
        return true
    }

    private fun dispatchToBar(bar: HudTimeBar, event: MotionEvent): Boolean {
        val local = MotionEvent.obtain(event)
        return try {
            local.offsetLocation(-scrubBounds.left.toFloat(), -scrubBounds.top.toFloat())
            bar.dispatchTouchEvent(local)
        } finally {
            local.recycle()
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (interactionLocked) {
            return dispatchLockedTouchEvent(event)
        }
        if (!editing) return dispatchPlaybackTouch(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                editorSelected = resolved.values
                    .asSequence()
                    .filter { HudElementRegistry.get(it.id).isMovable && it.visualRect.contains(event.x, event.y) }
                    .minWithOrNull(
                        compareBy<ResolvedHudElement>(
                            { distanceToRect(it.visualRect, event.x, event.y) },
                            // Later children are visually on top when two
                            // controls are intentionally touching.
                            { -it.id.ordinal },
                        ),
                    )
                    ?.id
                editorSelected?.let { id ->
                    parent?.requestDisallowInterceptTouchEvent(true)
                    editorStartX = event.x
                    editorStartY = event.y
                    editorStartProfile = profile
                    dragStartIds = resolved.keys
                    val base = profile.placements[id] ?: defaultPlacement(id)
                    editorStartPlacement = resolved[id]?.let { visiblePlacement(id, it, base) } ?: base
                    editorDragging = false
                    editorOnSelected?.invoke(id)
                    return true
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val id = editorSelected ?: return false
                val start = editorStartPlacement ?: return true
                val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
                if (!editorDragging && hypot(event.x - editorStartX, event.y - editorStartY) > slop) {
                    editorDragging = true
                    editorOnDragStarted?.invoke(id)
                }
                if (editorDragging) {
                    val next = clampEditorPlacement(
                        id,
                        start.copy(
                            x = start.x + (event.x - editorStartX) / safeRect(width.toFloat(), height.toFloat()).width.coerceAtLeast(1f),
                            y = start.y + (event.y - editorStartY) / safeRect(width.toFloat(), height.toFloat()).height.coerceAtLeast(1f),
                            autoArrange = false,
                        ),
                    )
                    updateEditorPlacement(id, next)
                    editorOnMoved?.invoke(id, next)
                    return true
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val id = editorSelected
                val canceled = event.actionMasked == MotionEvent.ACTION_CANCEL
                if (id != null && editorDragging) {
                    if (canceled) editorStartProfile?.let { profile = it; requestLayout() }
                    editorOnDropped?.invoke(id, canceled, editorStartPlacement)
                }
                editorSelected = null
                editorStartPlacement = null
                editorStartProfile = null
                dragStartIds = emptySet()
                editorDragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                return id != null
            }
        }
        return false
    }

    /**
     * Keep the lock effective even when the player gesture layer sends a
     * motion event directly to this root instead of through PlayerLayout.
     */
    private fun dispatchLockedTouchEvent(event: MotionEvent): Boolean {
        val unlock = interactionUnlockView?.takeIf { it.isShown }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                interactionUnlockGesture = unlock != null && isInsideInteractionUnlock(event, unlock)
            }
            MotionEvent.ACTION_POINTER_DOWN -> interactionUnlockGesture = false
        }
        if (!interactionUnlockGesture) {
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                interactionUnlockGesture = false
            }
            return true
        }
        val handled = super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            interactionUnlockGesture = false
        }
        return handled || true
    }

    private fun isInsideInteractionUnlock(event: MotionEvent, unlock: View): Boolean {
        unlock.getDrawingRect(interactionUnlockHitRect)
        offsetDescendantRectToMyCoords(unlock, interactionUnlockHitRect)
        val minimumTarget = (48f * density).roundToInt()
        if (interactionUnlockHitRect.width() < minimumTarget || interactionUnlockHitRect.height() < minimumTarget) {
            val centerX = interactionUnlockHitRect.centerX()
            val centerY = interactionUnlockHitRect.centerY()
            val width = maxOf(interactionUnlockHitRect.width(), minimumTarget)
            val height = maxOf(interactionUnlockHitRect.height(), minimumTarget)
            interactionUnlockHitRect.set(
                centerX - width / 2,
                centerY - height / 2,
                centerX + (width + 1) / 2,
                centerY + (height + 1) / 2,
            )
        }
        return interactionUnlockHitRect.contains(event.x.roundToInt(), event.y.roundToInt())
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean = if (!editing) {
        false
    } else {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> resolved.values.any {
                HudElementRegistry.get(it.id).isMovable && it.visualRect.contains(event.x, event.y)
            }
            else -> editorSelected != null
        }
    }

    private fun distanceToRect(rect: HudRect, x: Float, y: Float): Float {
        val dx = when {
            x < rect.left -> rect.left - x
            x > rect.right -> x - rect.right
            else -> 0f
        }
        val dy = when {
            y < rect.top -> rect.top - y
            y > rect.bottom -> y - rect.bottom
            else -> 0f
        }
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }

    override fun generateDefaultLayoutParams(): LayoutParams =
        MarginLayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)

    override fun generateLayoutParams(attrs: AttributeSet): LayoutParams {
        val androidNamespace = "http://schemas.android.com/apk/res/android"
        val hasWidth = attrs.getAttributeValue(androidNamespace, "layout_width") != null
        val hasHeight = attrs.getAttributeValue(androidNamespace, "layout_height") != null
        return if (hasWidth && hasHeight) {
            MarginLayoutParams(context, attrs)
        } else {
            MarginLayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        }
    }

    override fun generateLayoutParams(params: ViewGroup.LayoutParams): LayoutParams =
        MarginLayoutParams(params)

    override fun checkLayoutParams(params: ViewGroup.LayoutParams): Boolean =
        params is MarginLayoutParams

    private fun resolve(
        safe: HudRect,
        value: HudProfile,
        visible: Set<HudElementId>,
        sizes: Map<HudElementId, HudSize> = currentCanonicalMeasuredSizes(),
        measuredPresentations: Map<HudElementId, HudMeasuredPresentation> = emptyMap(),
        previewDrop: Boolean = false,
    ): List<ResolvedHudElement> = HudLayoutEngine(
        density = density,
        rtl = layoutDirection == View.LAYOUT_DIRECTION_RTL,
        television = context.isTelevision(),
        televisionEdgePadding = resources.getDimension(R.dimen.tv_safe_horizontal),
    ).resolve(
        safe,
        orientation,
        value,
        sizes,
        availability = visible,
        liveTimePosition = store.loadTimelineTimePosition(),
        measuredPresentations = measuredPresentations,
        previewDrop = previewDrop,
        live = liveHud,
    )

    private fun currentCanonicalMeasuredSizes(): Map<HudElementId, HudSize> =
        canonicalMeasuredSizes.ifEmpty { frames.mapValues { it.value.naturalVisualSize() } }

    private fun resolveMeasured(
        safe: HudRect,
        candidate: HudProfile,
        visible: Set<HudElementId>,
        sizes: Map<HudElementId, HudSize>,
        previewDrop: Boolean = false,
        applyToView: Boolean = false,
    ): List<ResolvedHudElement> {
        val id = HudElementId.TIME_STATUS
        val frame = frames[id]
        if (id !in visible || frame == null) return resolve(safe, candidate, visible, sizes, previewDrop = previewDrop)
        // Re-evaluate the orientation at the proposed position, even while
        // dragging. Only the pixel measurements are reusable across candidates.
        val requested = resolve(safe, candidate, visible, sizes, previewDrop = true)
        val status = requested.firstOrNull { it.id == id }
            ?: return resolve(safe, candidate, visible, sizes, previewDrop = previewDrop)
        val measurements = timeMeasurements.getOrPut(status.effectiveScale) {
            measureTimeStatusPresentation(frame, status, safe)
        }
        val play = requested.firstOrNull { it.id == HudElementId.PLAY_PAUSE }?.visualRect
        val bounds = safe.copy(bottom = safe.bottom - HudDefaultLayout.bottomClearance(liveHud) * density)
        val presentation = measurements.choose(status.visualRect, play, bounds)
        if (applyToView) {
            findViewById<LinearLayout>(R.id.timeStatusLayout).orientation =
                if (presentation === measurements.inline) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        }
        val elements = resolve(safe, candidate, visible, sizes, mapOf(id to presentation), previewDrop)
        return if (!editing && findViewById<TextView>(R.id.liveTimeGroup).isClickable) {
            HudLayoutEngine(density).fitGoLive(elements, safe, liveHud)
        } else elements
    }

    private fun measuredTimeRows(scale: Float, parent: HudSize): HudTimePresentations {
        fun row(id: Int) = findViewById<TextView>(id)?.takeUnless { it.visibility == GONE }?.let {
            HudSize(it.measuredWidth.toFloat(), it.measuredHeight.toFloat())
        }
        return HudTimePresentations.fromRows(scale, parent, row(R.id.liveTimeGroup), row(R.id.bufferHealthGroup))
    }

    private fun measureTimeStatusPresentation(
        frame: HudElementFrame,
        element: ResolvedHudElement,
        safe: HudRect,
    ): HudTimePresentations {
        val widthMeasureSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val heightMeasureSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val requestedScale = element.effectiveScale.coerceAtLeast(HudElementFrame.MIN_PRESENTATION_SCALE)

        fun probe(scale: Float): HudTimePresentations {
            val parent = frame.measureNaturalAtPresentationScale(scale, widthMeasureSpec, heightMeasureSpec)
            return measuredTimeRows(scale, parent)
        }

        fun fits(rows: HudTimePresentations): Boolean =
            rows.stacked.visualSize.width <= safe.width && rows.stacked.visualSize.height <= safe.height

        val requested = probe(requestedScale)
        if (fits(requested)) return requested
        var low = HudElementFrame.MIN_PRESENTATION_SCALE
        var high = requestedScale
        var best = probe(low)
        // The layout engine omits an impossible fit for this viewport only.
        if (!fits(best)) return best
        repeat(12) {
            val middle = (low + high) / 2f
            val rows = probe(middle)
            if (fits(rows)) {
                low = middle
                best = rows
            } else {
                high = middle
            }
        }
        return best
    }

    private fun safeRect(rootWidth: Float, rootHeight: Float): HudRect {
        // Fit and zoom resize the video surface, never the HUD or its touch targets.
        val insets = safeInsetsOverride ?: safeInsets
        return HudRect(
            insets.left.toFloat().coerceAtMost(rootWidth / 2f),
            insets.top.toFloat().coerceAtMost(rootHeight / 2f),
            (rootWidth - insets.right).coerceAtLeast(rootWidth / 2f),
            (rootHeight - insets.bottom).coerceAtLeast(rootHeight / 2f),
        )
    }

    private fun runtimeAvailability(): Set<HudElementId> = HudElementRegistry.activeIds.filterTo(mutableSetOf()) { id ->
        val frame = frames[id] ?: return@filterTo false
        when (id) {
            HudElementId.STREAM_INFO -> listOf(R.id.channelAvatar, R.id.channel, R.id.title, R.id.category, R.id.viewersLayout).any(::isShown)
            HudElementId.TIME_STATUS -> isShown(R.id.liveTimeGroup) || isShown(R.id.bufferHealthGroup)
            HudElementId.CAPTIONS -> listOf(R.id.liveCaptions, R.id.subtitles).any(::isShown)
            else -> hasBoundAction(frame)
        }
    }

    private fun isShown(id: Int): Boolean = findViewById<View>(id)?.visibility == VISIBLE

    private fun hasBoundAction(view: View): Boolean {
        if (view.visibility != VISIBLE) return false
        if (view.hasOnClickListeners() || view.isLongClickable || view is androidx.mediarouter.app.MediaRouteButton) return true
        if (view !is ViewGroup) return false
        return (0 until view.childCount).any { hasBoundAction(view.getChildAt(it)) }
    }

    private fun defaultPlacement(id: HudElementId): HudPlacement {
        val defaultProfile = PlayerHudDefaults.config().profile(orientation).copy(
            globalScale = profile.globalScale,
            defaultPolicyVersion = profile.defaultPolicyVersion,
        )
        return editorElements(defaultProfile)
            .firstOrNull { it.id == id }
            ?.let { element ->
                val safe = safeRect(width.toFloat(), height.toFloat())
                val spec = HudElementRegistry.get(id)
                val x = when (spec.pivot) {
                    HudPivot.TOP_START -> if ((layoutDirection == View.LAYOUT_DIRECTION_RTL) xor element.anchorToEnd) element.visualRect.right else element.visualRect.left
                    else -> element.visualRect.centerX
                }
                val y = when (spec.pivot) {
                    HudPivot.TOP_START -> element.visualRect.top
                    HudPivot.BOTTOM_CENTER -> element.visualRect.bottom
                    HudPivot.CENTER -> element.visualRect.centerY
                }
                HudPlacement(true, (x - safe.left) / safe.width.coerceAtLeast(1f), (y - safe.top) / safe.height.coerceAtLeast(1f), 1f)
            }
            ?: HudDefaultLayout.semanticFallback(id, orientation, profile.defaultPolicyVersion).copy(
                enabled = false,
                scale = profile.placements[id]?.scale ?: 1f,
            )
    }

    private fun applyMetadataWidth(safe: HudRect) {
        val compositionWidth = HudLayoutEngine(
            density = density,
            rtl = layoutDirection == View.LAYOUT_DIRECTION_RTL,
            television = context.isTelevision(),
            televisionEdgePadding = resources.getDimension(R.dimen.tv_safe_horizontal),
        ).metadataWidthBudget(safe, orientation, profile, availability, liveHud)
            .coerceAtMost(safe.width)
            .coerceAtLeast(1f)
        val topLeft = findViewById<LinearLayout>(R.id.topLeftLayout)
        val horizontalBackgroundPadding = (topLeft?.paddingLeft ?: 0) + (topLeft?.paddingRight ?: 0)
        val avatar = findViewById<View>(R.id.channelAvatar)
        val avatarParams = avatar?.layoutParams as? ViewGroup.MarginLayoutParams
        val avatarWidth = if (avatar?.visibility == View.GONE) {
            0f
        } else {
            (avatarParams?.width ?: (40f * density).roundToInt()).toFloat() +
                (avatarParams?.rightMargin ?: (10f * density).roundToInt())
        }
        val textWidth = (compositionWidth - horizontalBackgroundPadding - avatarWidth)
            .coerceAtLeast(40f * density)
            .roundToInt()

        // Give the metadata composition one deterministic width. The details
        // row is packed: Playing and the viewer target keep their measured
        // widths, while category is the only field allowed to shrink.
        topLeft?.updateLayoutParams<ViewGroup.LayoutParams> {
            width = compositionWidth.roundToInt().coerceAtLeast(1)
        }
        findViewById<LinearLayout>(R.id.infoLayout)?.updateLayoutParams<LinearLayout.LayoutParams> {
            width = 0
            weight = 1f
        }
        findViewById<LinearLayout>(R.id.titleAndViewersLayout)?.updateLayoutParams<LinearLayout.LayoutParams> {
            width = ViewGroup.LayoutParams.MATCH_PARENT
            weight = 0f
        }
        findViewById<LinearLayout>(R.id.streamDetailsLayout)?.updateLayoutParams<LinearLayout.LayoutParams> {
            width = ViewGroup.LayoutParams.MATCH_PARENT
            weight = 0f
        }
        val playing = findViewById<TextView>(R.id.playingLabel)
        val category = findViewById<TextView>(R.id.category)
        val viewers = findViewById<View>(R.id.viewersLayout)
        val compact = safe.height < 260f * density
        findViewById<LinearLayout>(R.id.streamDetailsLayout)?.orientation =
            if (compact) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        findViewById<LinearLayout>(R.id.titleAndViewersLayout)?.updateLayoutParams<LinearLayout.LayoutParams> {
            topMargin = ((if (compact) 1f else 2f) * density).roundToInt()
        }
        findViewById<LinearLayout>(R.id.streamDetailsLayout)?.updateLayoutParams<LinearLayout.LayoutParams> {
            topMargin = ((if (compact) 1f else 2f) * density).roundToInt()
        }
        findViewById<LinearLayout>(R.id.playingCategoryLayout)?.updateLayoutParams<LinearLayout.LayoutParams> {
            width = if (compact) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT
            weight = 0f
        }
        viewers?.updateLayoutParams<LinearLayout.LayoutParams> {
            width = ViewGroup.LayoutParams.WRAP_CONTENT
            weight = 0f
        }

        playing?.updateLayoutParams<LinearLayout.LayoutParams> {
            width = ViewGroup.LayoutParams.WRAP_CONTENT
            weight = 0f
            marginEnd = (4f * density).roundToInt()
        }
        category?.updateLayoutParams<LinearLayout.LayoutParams> {
            width = ViewGroup.LayoutParams.WRAP_CONTENT
            weight = 0f
            marginStart = 0
            marginEnd = ((if (compact) 2f else 4f) * density).roundToInt()
        }
        val fixedDetailsWidth = measuredWrapContentWidth(playing, safe.height) +
            if (compact) 0 else measuredWrapContentWidth(viewers, safe.height)
        val categoryMargins = (category?.layoutParams as? ViewGroup.MarginLayoutParams)?.let {
            it.leftMargin + it.rightMargin
        } ?: 0
        val categoryMaxWidth = (textWidth - fixedDetailsWidth - categoryMargins).coerceAtLeast(1)

        listOf(R.id.channel, R.id.title).forEach { id ->
            findViewById<TextView>(id)?.let { textView ->
                if (textView.maxWidth != textWidth) textView.maxWidth = textWidth
            }
        }
        category?.let {
            it.maxWidth = categoryMaxWidth
            it.maxLines = 1
            it.ellipsize = android.text.TextUtils.TruncateAt.END
        }
        findViewById<TextView>(R.id.viewersText)?.apply {
            maxLines = 1
            ellipsize = null
        }
    }

    private fun measuredWrapContentWidth(view: View?, availableHeight: Float): Int {
        if (view == null || view.visibility != VISIBLE) return 0
        view.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(
                availableHeight.roundToInt().coerceAtLeast(1),
                View.MeasureSpec.AT_MOST,
            ),
        )
        val margins = (view.layoutParams as? ViewGroup.MarginLayoutParams)?.let {
            it.leftMargin + it.rightMargin
        } ?: 0
        return view.measuredWidth + margins
    }

    private fun applyCompactMetrics(compact: Boolean) {
        // The two caption buttons are nested in a shared frame. Preserve
        // match_parent so the visible icon stays centered at every HUD scale.
        val buttonSize = (if (compact) 36 else 40) * density
        val seekSize = (if (compact) 44 else 48) * density
        val playSize = (if (compact) 56 else 60) * density
        listOf(
            R.id.follow, R.id.aspectRatio, R.id.volume, R.id.clip,
            R.id.toggleChat, R.id.fullscreen, R.id.menu, R.id.interactionLock, R.id.minimize,
            R.id.download, R.id.speed, R.id.vodGames, R.id.restart, R.id.seekLive,
            R.id.audioOnly, R.id.audioCompressor, R.id.toggleChatInput, R.id.sleepTimer, R.id.hudCastButton,
        ).forEach { id -> resizeView(id, buttonSize.roundToInt()) }
        resizeView(R.id.rewind, seekSize.roundToInt())
        resizeView(R.id.fastForward, seekSize.roundToInt())
        listOf(R.id.rewind, R.id.fastForward).forEach { id ->
            findViewById<TextView>(id)?.apply {
                setPadding(paddingLeft, paddingTop, paddingRight, ((if (compact) 16 else 18) * density).roundToInt())
            }
        }
        resizeView(R.id.playPause, playSize.roundToInt())
        findViewById<TextView>(R.id.channel)?.apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, if (compact) 12f else 15f)
            includeFontPadding = !compact
        }
        findViewById<TextView>(R.id.title)?.apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, if (compact) 11f else 15f)
            includeFontPadding = !compact
            // Two lines keep the card from covering the picture.
            maxLines = 2
        }
        findViewById<TextView>(R.id.playingLabel)?.apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, if (compact) 10f else 12f)
            includeFontPadding = !compact
        }
        findViewById<TextView>(R.id.category)?.apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, if (compact) 10f else 12f)
            includeFontPadding = !compact
        }
        findViewById<TextView>(R.id.viewersText)?.apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, if (compact) 10f else 12f)
            includeFontPadding = !compact
        }
        val avatarSize = (if (compact) 32 else 40) * density
        resizeView(R.id.channelAvatar, avatarSize.roundToInt())
    }

    private fun resizeView(id: Int, size: Int) {
        findViewById<View>(id)?.updateLayoutParams<ViewGroup.LayoutParams> {
            width = size
            height = size
        }
    }

    private fun showPreviewContent() {
        findViewById<ImageView>(R.id.channelAvatar)?.apply {
            setImageDrawable(null)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFF5B516B.toInt())
            }
            visibility = VISIBLE
        }
        findViewById<TextView>(R.id.channel)?.apply { visibility = VISIBLE; text = "sample_channel" }
        findViewById<TextView>(R.id.title)?.apply { visibility = VISIBLE; text = "A sample stream title" }
        findViewById<TextView>(R.id.playingLabel)?.visibility = VISIBLE
        findViewById<TextView>(R.id.category)?.apply { visibility = VISIBLE; text = "Just Chatting" }
        findViewById<View>(R.id.viewersLayout)?.visibility = VISIBLE
        findViewById<TextView>(R.id.viewersText)?.apply { visibility = VISIBLE; text = "for 12,345 viewers" }
        // Keep the XML hierarchy's ordinary controls as the preview's
        // canonical presentation. Only data-bearing fields need synthetic
        // content; recursively forcing every descendant visible makes preview
        // availability disagree with runtime (notably captions).
        findViewById<View>(R.id.liveCaptions)?.visibility = if (liveHud) VISIBLE else GONE
        findViewById<View>(R.id.subtitles)?.visibility = if (liveHud) GONE else VISIBLE
        findViewById<TextView>(R.id.liveTimeGroup)?.apply {
            visibility = if (liveHud) VISIBLE else GONE
            text = PREVIEW_LIVE_TIME
            contentDescription = context.getString(R.string.player_position, PREVIEW_LIVE_TIME)
        }
        findViewById<TextView>(R.id.bufferHealthGroup)?.apply {
            visibility = if (liveHud) VISIBLE else GONE
            text = "5s↓ / 8s"
            contentDescription = "5 seconds buffered, decreasing, 8 seconds behind live"
        }
        findViewById<HudTimelineContent>(R.id.timelineContent)?.setLiveRewindEnabled(liveHud)
    }

    private fun currentOrientation(): HudOrientation = if (
        resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
    ) HudOrientation.PORTRAIT else HudOrientation.LANDSCAPE

    private fun hypot(x: Float, y: Float): Float = kotlin.math.sqrt(x * x + y * y)

}
