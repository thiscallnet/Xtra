package com.github.andreyasadchy.xtra.ui.settings.hud

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowCompat
import androidx.core.view.doOnLayout
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.navigation.fragment.findNavController
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.PlayerLayoutBinding
import com.github.andreyasadchy.xtra.ui.player.hud.HudDefaultLayout
import com.github.andreyasadchy.xtra.ui.player.hud.HudConfigShareCodec
import com.github.andreyasadchy.xtra.ui.player.hud.HudConfigJson
import com.github.andreyasadchy.xtra.ui.player.hud.HudConfigMigration
import com.github.andreyasadchy.xtra.ui.player.hud.HudElementId
import com.github.andreyasadchy.xtra.ui.player.hud.HudElementRegistry
import com.github.andreyasadchy.xtra.ui.player.hud.HudEditorHorizontalAlignment
import com.github.andreyasadchy.xtra.ui.player.hud.HudEditorVerticalAlignment
import com.github.andreyasadchy.xtra.ui.player.hud.HudOrientation
import com.github.andreyasadchy.xtra.ui.player.hud.HudPlacement
import com.github.andreyasadchy.xtra.ui.player.hud.HudPivot
import com.github.andreyasadchy.xtra.ui.player.hud.HudPlayback
import com.github.andreyasadchy.xtra.ui.player.hud.HudTemplate
import com.github.andreyasadchy.xtra.ui.player.hud.HudProfile
import com.github.andreyasadchy.xtra.ui.player.hud.HudProfileMode
import com.github.andreyasadchy.xtra.ui.player.hud.HudScale
import com.github.andreyasadchy.xtra.ui.player.hud.PlayerHudConfig
import com.github.andreyasadchy.xtra.ui.player.hud.PlayerHudDefaults
import com.github.andreyasadchy.xtra.ui.player.hud.PlayerHudLayout
import com.github.andreyasadchy.xtra.ui.player.hud.hudPreviewWidth
import com.github.andreyasadchy.xtra.ui.player.hud.profile
import com.github.andreyasadchy.xtra.ui.settings.SettingsActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import java.util.ArrayDeque
import kotlin.math.roundToInt

/**
 * Full-screen HUD editor. The preview is an actual Media3 player with the
 * production HUD hierarchy overlaid on it; only its media source is local and
 * deterministic so opening settings never depends on login or network state.
 */
class PlayerHudEditorFragment : Fragment() {
    private companion object {
        const val HISTORY_LIMIT = 50
        const val PREVIEW_LIVE_EDGE_MS = 4L * 60L * 60L * 1000L + 20L * 60L * 1000L + 27L * 1000L
    }

    private lateinit var editorContext: Context
    private var previousLightStatusBar = false
    private var previousLightNavigationBar = false
    private val density get() = resources.displayMetrics.density
    private lateinit var store: com.github.andreyasadchy.xtra.ui.player.hud.HudConfigStore

    private lateinit var preview: PlayerHudLayout
    private lateinit var previewBinding: PlayerLayoutBinding
    private lateinit var previewPlayerView: PlayerView
    private lateinit var previewContainer: PreviewAspectFrameLayout
    private lateinit var guideOverlay: HudGuideOverlayView
    private lateinit var selectedText: TextView
    private lateinit var scaleValueText: TextView
    private lateinit var globalScaleValueText: TextView
    private lateinit var enabledSwitch: MaterialSwitch
    private lateinit var placementHintText: TextView
    private lateinit var alignmentTitle: TextView
    private lateinit var alignmentRow: LinearLayout
    private lateinit var liftSlider: Slider
    private lateinit var liftLabel: TextView
    private lateinit var timeDockRow: LinearLayout
    private lateinit var timeDockButtons: Map<HudEditorHorizontalAlignment, MaterialButton>
    private lateinit var timeAlignButton: MaterialButton
    private lateinit var scaleSlider: Slider
    private lateinit var globalScaleSlider: Slider
    private lateinit var movementRow: LinearLayout
    private lateinit var selectedControlsContainer: LinearLayout
    private lateinit var swapButton: MaterialButton
    private var playback = HudPlayback.LIVE
    private lateinit var liveButton: MaterialButton
    private lateinit var vodButton: MaterialButton
    private lateinit var snapSwitch: MaterialSwitch
    private lateinit var portraitButton: MaterialButton
    private lateinit var landscapeButton: MaterialButton
    private lateinit var undoButton: ImageButton
    private lateinit var redoButton: ImageButton
    private lateinit var elementList: LinearLayout
    private var controlPicker: androidx.appcompat.app.AlertDialog? = null
    private val editorDialogs = mutableSetOf<androidx.appcompat.app.AlertDialog>()
    private lateinit var editorScroll: NestedScrollView

    private var previewPlayer: ExoPlayer? = null
    private var workingConfig: PlayerHudConfig = PlayerHudDefaults.config()
    private var orientation = HudOrientation.PORTRAIT
    // Start with a real selection so the controls are measured as visible on
    // the first pass. Selecting from preview.doOnLayout would otherwise make
    // these children visible after the parent had already measured them as
    // GONE, leaving their measured size at 0 until another unrelated layout.
    private var selected: HudElementId? = HudElementId.PLAY_PAUSE
    private var dragStartSnapshot: HudEditorSnapshot? = null
    private var sliderStartSnapshot: HudEditorSnapshot? = null
    private var suppressPanelCallbacks = false
    private val elementSwitches = linkedMapOf<HudElementId, MaterialSwitch>()
    private val elementRows = linkedMapOf<HudElementId, View>()
    private val undoStack = ArrayDeque<HudEditorSnapshot>()
    private val redoStack = ArrayDeque<HudEditorSnapshot>()

    private data class HudEditorSnapshot(
        val config: PlayerHudConfig,
        val playback: HudPlayback,
        val orientation: HudOrientation,
        val selected: HudElementId?,
    )

    private val sliderHistoryListener = object : Slider.OnSliderTouchListener {
        override fun onStartTrackingTouch(slider: Slider) {
            sliderStartSnapshot = snapshot()
        }

        override fun onStopTrackingTouch(slider: Slider) {
            finishSliderAction()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = com.github.andreyasadchy.xtra.ui.player.hud.HudConfigStore(requireContext())
        workingConfig = savedInstanceState?.getString("hudDraft")?.let(HudConfigJson::decode) ?: store.load()
        orientation = if (resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) {
            HudOrientation.LANDSCAPE
        } else {
            HudOrientation.PORTRAIT
        }
        savedInstanceState?.let { state ->
            playback = if (state.getBoolean("hudVod")) HudPlayback.VOD else HudPlayback.LIVE
            orientation = state.getString("hudOrientation")?.let { runCatching { HudOrientation.valueOf(it) }.getOrNull() } ?: orientation
            selected = state.getString("hudSelected")?.let { runCatching { HudElementId.valueOf(it) }.getOrNull() }
            restoreHistory(state, "hudUndo", undoStack)
            restoreHistory(state, "hudRedo", redoStack)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        finishSliderAction()
        super.onSaveInstanceState(outState)
        outState.putString("hudDraft", HudConfigJson.encode(workingConfig))
        outState.putBoolean("hudVod", playback == HudPlayback.VOD)
        outState.putString("hudOrientation", orientation.name)
        outState.putString("hudSelected", selected?.name)
        saveHistory(outState, "hudUndo", undoStack)
        saveHistory(outState, "hudRedo", redoStack)
    }

    private fun saveHistory(state: Bundle, key: String, history: ArrayDeque<HudEditorSnapshot>) {
        state.putParcelableArrayList(key, ArrayList(history.map { snapshot ->
            Bundle().apply {
                putString("setup", HudConfigShareCodec.encode(snapshot.config))
                putBoolean("vod", snapshot.playback == HudPlayback.VOD)
                putString("orientation", snapshot.orientation.name)
                putString("selected", snapshot.selected?.name)
            }
        }))
    }

    @Suppress("DEPRECATION")
    private fun restoreHistory(state: Bundle, key: String, history: ArrayDeque<HudEditorSnapshot>) {
        state.getParcelableArrayList<Bundle>(key)?.takeLast(HISTORY_LIMIT)?.forEach { entry ->
            val config = entry.getString("setup")?.let(HudConfigShareCodec::decode) ?: return@forEach
            val savedOrientation = entry.getString("orientation")?.let {
                runCatching { HudOrientation.valueOf(it) }.getOrNull()
            } ?: return@forEach
            history.addLast(HudEditorSnapshot(
                config,
                if (entry.getBoolean("vod")) HudPlayback.VOD else HudPlayback.LIVE,
                savedOrientation,
                entry.getString("selected")?.let { runCatching { HudElementId.valueOf(it) }.getOrNull() },
            ))
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        editorContext = androidx.appcompat.view.ContextThemeWrapper(requireContext(), R.style.PlayerHudEditorTheme)
        val root = FrameLayout(editorContext).apply {
            setBackgroundColor(Color.rgb(20, 18, 24))
            clipChildren = false
        }

        var systemInsets = Rect()
        fun applySystemInsets() {
            val location = IntArray(2)
            root.getLocationOnScreen(location)
            val screenHeight = resources.displayMetrics.heightPixels
            val rootBottom = location[1] + root.height
            root.updatePadding(
                left = systemInsets.left,
                right = systemInsets.right,
                top = (systemInsets.top - location[1]).coerceAtLeast(0),
                bottom = (systemInsets.bottom - (screenHeight - rootBottom)).coerceAtLeast(0),
            )
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val values = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            systemInsets = Rect(values.left, values.top, values.right, values.bottom)
            applySystemInsets()
            insets
        }
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> applySystemInsets() }

        editorScroll = NestedScrollView(editorContext).apply {
            clipChildren = true
            clipToPadding = false
            isFillViewport = true
            isNestedScrollingEnabled = true
            isVerticalScrollBarEnabled = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addOnLayoutChangeListener { view, left, top, right, bottom, _, _, _, _ ->
                view.clipBounds = Rect(0, 0, right - left, bottom - top)
            }
        }
        val content = LinearLayout(editorContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(32))
        }
        editorScroll.addView(content, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        val wide = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val shortLandscape = wide && resources.configuration.screenHeightDp < 400
        val body = LinearLayout(editorContext).apply {
            orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        root.addView(body, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply {
            topMargin = dp(56)
        })
        root.addView(buildAppBar(), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)))
        val previewPane = LinearLayout(editorContext).apply {
            orientation = LinearLayout.VERTICAL
            if (wide) gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(4), dp(12), dp(8))
            clipChildren = false
            clipToPadding = false
        }
        body.addView(previewPane, if (wide) {
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, if (shortLandscape) 3f else 1f)
        } else {
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        })
        body.addView(editorScroll, if (wide) {
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, if (shortLandscape) 2f else 1f)
        } else {
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        })

        val orientationSelector = LinearLayout(editorContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        liveButton = orientationButton("Live") { selectPlayback(HudPlayback.LIVE) }
        vodButton = orientationButton("VOD") { selectPlayback(HudPlayback.VOD) }
        portraitButton = orientationButton("Portrait") { selectOrientation(HudOrientation.PORTRAIT) }
        landscapeButton = orientationButton("Landscape") { selectOrientation(HudOrientation.LANDSCAPE) }
        val modeSelector = LinearLayout(editorContext)
        modeSelector.addView(liveButton, LinearLayout.LayoutParams(0, dp(48), 1f))
        modeSelector.addView(vodButton, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginStart = dp(2) })
        orientationSelector.addView(portraitButton, LinearLayout.LayoutParams(0, dp(48), .85f))
        orientationSelector.addView(landscapeButton, LinearLayout.LayoutParams(0, dp(48), 1.15f).apply { marginStart = dp(2) })
        val paneWidth = resources.configuration.screenWidthDp / if (wide) 2 else 1
        val selectors = LinearLayout(editorContext).apply {
            val stacked = shortLandscape || paneWidth < 340 || resources.configuration.fontScale > 1.15f
            orientation = if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            if (stacked) {
                addView(modeSelector)
                addView(orientationSelector)
            } else {
                addView(modeSelector, LinearLayout.LayoutParams(0, dp(48), .75f))
                addView(orientationSelector, LinearLayout.LayoutParams(0, dp(48), 1.25f).apply { marginStart = dp(12) })
            }
        }
        if (shortLandscape) {
            content.addView(selectors)
            content.addView(instructionLabel())
        } else {
            previewPane.addView(selectors)
        }
        snapSwitch = MaterialSwitch(editorContext).apply {
            text = "Snap"
            contentDescription = "Snap to alignment guides"
            setTextColor(Color.WHITE)
            textSize = 12f
            setOnCheckedChangeListener { _, checked ->
                if (!suppressPanelCallbacks) {
                    val before = snapshot()
                    setProfile(currentProfile().copy(snapToGuides = checked))
                    commitAction(before)
                }
            }
        }
        content.addView(LinearLayout(editorContext).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(alignmentButton("Templates") { showTemplates() }, LinearLayout.LayoutParams(0, dp(48), 1.2f))
            addView(alignmentButton("Auto-fit") {
                val fit = preview.autoFitProfile()
                if (fit == null) guideOverlay.showDropFeedback("No room for all controls")
                else replaceProfile(fit)
            }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginStart = dp(4) })
            if (shortLandscape || paneWidth < 300 || resources.configuration.fontScale > 1.15f) {
                content.addView(snapSwitch)
            } else {
                addView(snapSwitch, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)).apply { marginStart = dp(8) })
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })
        previewContainer = PreviewAspectFrameLayout(editorContext).apply {
            setBackgroundColor(Color.BLACK)
            elevation = dp(2).toFloat()
            // The progress handle straddles the video/content boundary, like
            // a conventional video player. Let the lower half remain visible
            // instead of clipping it at the preview's last row of pixels.
            clipChildren = false
            clipToPadding = false
        }
        previewBinding = PlayerLayoutBinding.inflate(inflater.cloneInContext(editorContext), previewContainer, false)
        preview = previewBinding.root
        preview.inflateCastButton()
        preview.visibility = View.VISIBLE
        // The picker and inspector provide keyboard/accessibility editing.
        // Preview buttons select geometry by touch rather than play video.
        preview.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        preview.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        preview.alpha = 1f
        preview.setSafeInsetsOverride(Rect())
        preview.setPreviewPlayback(playback)

        previewPlayerView = inflater.cloneInContext(editorContext).inflate(
            R.layout.view_stream_preview,
            previewContainer,
            false,
        ) as PlayerView
        previewPlayerView.apply {
            useController = false
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            setKeepContentOnPlayerReset(true)
            setShutterBackgroundColor(Color.BLACK)
            isClickable = false
            isFocusable = false
        }
        previewContainer.addView(
            previewPlayerView,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER),
        )
        previewContainer.addView(
            preview,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER),
        )
        guideOverlay = HudGuideOverlayView(editorContext, preview).apply {
            isClickable = false
            isFocusable = false
        }
        previewContainer.addView(
            guideOverlay,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER),
        )
        previewPane.addView(
            previewContainer,
            LinearLayout.LayoutParams(
                if (wide) ViewGroup.LayoutParams.WRAP_CONTENT else ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            },
        )
        if (!shortLandscape) previewPane.addView(instructionLabel())

        val selectedPanel = LinearLayout(editorContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = roundedBackground(0xFF29242F.toInt())
        }
        selectedText = TextView(editorContext).apply {
            text = "Choose a control to edit"
            textSize = 16f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER_VERTICAL
            minHeight = dp(48)
            setPadding(0, 0, dp(8), 0)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        val selectionRow = LinearLayout(editorContext).apply { gravity = Gravity.CENTER_VERTICAL }
        selectionRow.addView(selectedText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        selectionRow.addView(alignmentButton("Choose...") { showControlPicker() }, LinearLayout.LayoutParams(dp(if (shortLandscape) 72 else 88), dp(48)))
        selectedPanel.addView(selectionRow)

        selectedControlsContainer = LinearLayout(editorContext).apply {
            orientation = LinearLayout.VERTICAL
        }
        selectedPanel.addView(
            selectedControlsContainer,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )

        movementRow = LinearLayout(editorContext).apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            addView(moveButton("←", R.string.settings_move_left, -1, 0), weightedButtonParams())
            addView(moveButton("↑", R.string.settings_move_up, 0, -1), weightedButtonParams())
            addView(moveButton("↓", R.string.settings_move_down, 0, 1), weightedButtonParams())
            addView(moveButton("→", R.string.settings_move_right, 1, 0), weightedButtonParams(last = true))
        }
        selectedControlsContainer.addView(movementRow)

        val enabledRow = LinearLayout(editorContext).apply {
            gravity = Gravity.CENTER_VERTICAL
        }
        enabledRow.addView(TextView(editorContext).apply {
            text = "Show this control"
            textSize = 14f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        enabledSwitch = MaterialSwitch(editorContext).apply {
            contentDescription = "Show this control"
            setOnCheckedChangeListener { _, value ->
                if (!suppressPanelCallbacks) {
                    selected?.let { id ->
                        if (!value && id in essentialControls) {
                            confirmHideEssentialControl(id)
                        } else {
                            updateSelected(id, transform = { placement ->
                                placementWithEnabledState(id, placement, value)
                            })
                        }
                    }
                }
            }
        }
        enabledRow.addView(enabledSwitch, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
        selectedControlsContainer.addView(enabledRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)))
        placementHintText = TextView(editorContext).apply {
            text = "Not on the canvas at this size. Playback shows it under More options."
            textSize = 12f
            setTextColor(0xFFB8B0C2.toInt())
            isVisible = false
        }
        selectedControlsContainer.addView(
            placementHintText,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4)
                bottomMargin = dp(8)
            },
        )

        val scaleHeader = LinearLayout(editorContext).apply { gravity = Gravity.CENTER_VERTICAL }
        scaleHeader.addView(TextView(editorContext).apply {
            text = "Selected control size"
            textSize = 14f
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, dp(32), 1f))
        scaleValueText = TextView(editorContext).apply {
            setTextColor(0xFFD0C2FF.toInt())
            gravity = Gravity.CENTER_VERTICAL
            textSize = 13f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        scaleHeader.addView(scaleValueText, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)))
        selectedControlsContainer.addView(scaleHeader)
        scaleSlider = Slider(editorContext).apply {
            contentDescription = "Selected control size"
            valueFrom = HudScale.ELEMENT_MIN * 100f
            valueTo = HudScale.ELEMENT_MAX * 100f
            stepSize = 1f
            addOnChangeListener { _, value, fromUser ->
                if (fromUser && !suppressPanelCallbacks) {
                    selected?.let {
                        updateSelected(
                            it,
                            transform = { placement -> placement.copy(scale = value.roundToInt() / 100f) },
                            recordHistory = sliderStartSnapshot == null,
                        )
                    }
                }
            }
            addOnSliderTouchListener(sliderHistoryListener)
        }
        selectedControlsContainer.addView(scaleSlider, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)))

        alignmentTitle = TextView(editorContext).apply {
            textSize = 14f
            setTextColor(Color.WHITE)
        }
        selectedControlsContainer.addView(alignmentTitle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(32)))
        alignmentRow = LinearLayout(editorContext).apply { orientation = LinearLayout.HORIZONTAL }
        alignmentRow.addView(alignmentButton("Center X") {
            alignSelected(horizontal = HudEditorHorizontalAlignment.CENTER)
        }, weightedButtonParams())
        alignmentRow.addView(alignmentButton("Center Y") {
            alignSelected(vertical = HudEditorVerticalAlignment.CENTER)
        }, weightedButtonParams())
        alignmentRow.addView(alignmentButton("Align...") { showAlignmentDialog() }, weightedButtonParams(last = true))
        selectedControlsContainer.addView(alignmentRow)
        timeDockRow = LinearLayout(editorContext).apply { orientation = LinearLayout.HORIZONTAL }
        timeDockButtons = mapOf(
            HudEditorHorizontalAlignment.LEFT to "Left",
            HudEditorHorizontalAlignment.CENTER to "Center",
            HudEditorHorizontalAlignment.RIGHT to "Right",
        ).mapValues { (dock, label) ->
            alignmentButton(label) {
                updateSelected(HudElementId.TIME_STATUS, transform = { it.copy(enabled = true, timeDock = dock) })
            }.also { timeDockRow.addView(it, weightedButtonParams(last = dock == HudEditorHorizontalAlignment.RIGHT)) }
        }
        selectedControlsContainer.addView(timeDockRow)
        liftLabel = TextView(editorContext).apply {
            textSize = 14f
            gravity = Gravity.CENTER_VERTICAL
            setTextColor(Color.WHITE)
        }
        selectedControlsContainer.addView(liftLabel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(32)))
        liftSlider = Slider(editorContext).apply {
            contentDescription = "Raise timer above timeline"
            valueTo = HudDefaultLayout.MAX_TIME_LIFT.toFloat()
            stepSize = 1f
            setLabelFormatter { "+${it.roundToInt()} dp" }
            addOnSliderTouchListener(sliderHistoryListener)
            addOnChangeListener { _, value, fromUser ->
                if (fromUser && !suppressPanelCallbacks) {
                    updateSelected(
                        HudElementId.TIME_STATUS,
                        transform = { it.copy(timeLiftDp = value.roundToInt()) },
                        recordHistory = sliderStartSnapshot == null,
                    )
                }
            }
        }
        selectedControlsContainer.addView(liftSlider, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)))
        val resetRow = LinearLayout(editorContext).apply { orientation = LinearLayout.HORIZONTAL }
        resetRow.addView(alignmentButton("Reset control") { selected?.let(::resetElement) }, LinearLayout.LayoutParams(0, dp(48), 1f))
        selectedControlsContainer.addView(resetRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)).apply {
            topMargin = dp(4)
        })
        swapButton = MaterialButton(editorContext).apply {
            text = "Swap..."
            isAllCaps = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            minWidth = 0
            minimumWidth = 0
            insetLeft = 0
            insetRight = 0
            setPadding(dp(4), 0, dp(4), 0)
            configureSecondaryButton()
            setOnClickListener { showSwapDialog() }
        }
        timeAlignButton = alignmentButton("Align...") { showAlignmentDialog() }
        resetRow.addView(timeAlignButton, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
            marginStart = dp(8)
        })
        resetRow.addView(swapButton, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
            marginStart = dp(8)
        })
        content.addView(selectedPanel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(12)
        })

        val overallPanel = LinearLayout(editorContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(8))
            background = roundedBackground(0xFF29242F.toInt())
        }
        val globalHeader = LinearLayout(editorContext).apply { gravity = Gravity.CENTER_VERTICAL }
        globalHeader.addView(TextView(editorContext).apply {
            text = "Overall HUD size"
            textSize = 14f
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, dp(32), 1f))
        globalScaleValueText = TextView(editorContext).apply {
            setTextColor(0xFFD0C2FF.toInt())
            gravity = Gravity.CENTER_VERTICAL
            textSize = 13f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        globalHeader.addView(globalScaleValueText, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)))
        overallPanel.addView(globalHeader)
        globalScaleSlider = Slider(editorContext).apply {
            contentDescription = "Overall HUD size"
            valueFrom = HudScale.GLOBAL_MIN * 100f
            valueTo = HudScale.GLOBAL_MAX * 100f
            stepSize = 1f
            addOnChangeListener { _, value, fromUser ->
                if (fromUser && !suppressPanelCallbacks) {
                    val before = snapshot()
                    if (currentProfile().mode == HudProfileMode.DEFAULT) materializeDefault()
                    setProfile(currentProfile().copy(globalScale = value.roundToInt() / 100f))
                    if (sliderStartSnapshot == null) commitAction(before)
                }
            }
            addOnSliderTouchListener(sliderHistoryListener)
        }
        overallPanel.addView(globalScaleSlider, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)))

        content.addView(overallPanel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(12)
        })
        content.addView(TextView(editorContext).apply {
            text = getString(R.string.settings_hud_editor_save_hint)
            textSize = 12f
            setTextColor(0xFFB8B0C2.toInt())
            setPadding(dp(4), dp(12), dp(4), 0)
        })

        preview.setEditing(
            true,
            onSelected = { id ->
                guideOverlay.clearCollision()
                selectElement(id)
                editorScroll.smoothScrollTo(0, 0)
            },
            onDragStarted = { id ->
                dragStartSnapshot = snapshot()
                guideOverlay.setDragging(true)
                guideOverlay.selected = id
                guideOverlay.invalidate()
            },
            onMoved = { id, value ->
                selected = id
                updateWorkingPlacement(id, value)
                guideOverlay.selected = id
                val snap = preview.editorSnapPreview(id, value)
                guideOverlay.setDragging(true)
                guideOverlay.clearCollision()
                guideOverlay.setProspectiveGuides(snap.guides)
                guideOverlay.invalidate()
            },
            onDropped = { id, canceled, dragStart ->
                val before = dragStartSnapshot
                if (canceled) {
                    before?.let(::applySnapshot)
                    guideOverlay.clearCollision()
                    guideOverlay.setDragging(false)
                } else {
                    val raw = preview.editorPlacement(id) ?: placement(id)
                    val result = preview.resolveEditorDrop(id, dragStart ?: placement(id), raw)
                    if (result.profile == null) {
                        before?.let(::applySnapshot)
                        guideOverlay.setDragging(false)
                        guideOverlay.setCollision(id, result.blockers)
                        guideOverlay.showDropFeedback(result.explanation)
                    } else {
                        setProfile(result.profile)
                        before?.let { commitAction(it) }
                        guideOverlay.clearCollision()
                        guideOverlay.setDragging(false)
                        guideOverlay.showDropResult(result)
                    }
                }
                dragStartSnapshot = null
                guideOverlay.invalidate()
                updateSelectedPanel()
            },
        )

        selectOrientation(orientation)
        preview.doOnLayout {
            selectElement(selected)
            updateElementList()
        }
        return root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        (requireActivity() as? SettingsActivity)?.setSettingsChromeVisible(false)
        WindowCompat.getInsetsController(requireActivity().window, view).apply {
            previousLightStatusBar = isAppearanceLightStatusBars
            previousLightNavigationBar = isAppearanceLightNavigationBars
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
    }

    override fun onStart() {
        super.onStart()
        // Prepare against the laid-out video surface, after settings chrome
        // and safe insets have established the final preview viewport.
        previewContainer.doOnPreDraw {
            if (viewLifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                if (previewPlayer == null) startPreviewPlayer() else previewPlayer?.play()
                syncPreviewProgress()
            }
        }
    }

    override fun onStop() {
        finishSliderAction()
        previewPlayer?.pause()
        super.onStop()
    }

    override fun onDestroyView() {
        editorDialogs.toList().forEach { it.dismiss() }
        editorDialogs.clear()
        controlPicker?.dismiss()
        controlPicker = null
        elementSwitches.clear()
        elementRows.clear()
        previewPlayerView.player = null
        previewPlayer?.release()
        previewPlayer = null
        WindowCompat.getInsetsController(requireActivity().window, requireActivity().window.decorView).apply {
            isAppearanceLightStatusBars = previousLightStatusBar
            isAppearanceLightNavigationBars = previousLightNavigationBar
        }
        (requireActivity() as? SettingsActivity)?.setSettingsChromeVisible(true)
        super.onDestroyView()
    }

    private fun startPreviewPlayer() {
        previewPlayer = ExoPlayer.Builder(requireContext()).build().also { player ->
            player.repeatMode = Player.REPEAT_MODE_ALL
            player.volume = 0f
            player.setMediaItem(
                MediaItem.fromUri(Uri.parse("android.resource://${requireContext().packageName}/${R.raw.player_preview}")),
            )
            previewPlayerView.player = player
            player.prepare()
            player.playWhenReady = true
        }
        syncPreviewProgress()
    }

    private fun syncPreviewProgress() {
        if (previewPlayer == null) return
        val live = playback == HudPlayback.LIVE
        val duration = if (live) PREVIEW_LIVE_EDGE_MS else 90 * 60_000L
        val position = if (live) duration else (32 * 60 + 23) * 1000L
        previewBinding.timelineContent.setTimeLabels(finite = !live, durationMs = duration)
        previewBinding.position.text = android.text.format.DateUtils.formatElapsedTime(position / 1000)
        previewBinding.duration.text = android.text.format.DateUtils.formatElapsedTime(duration / 1000)
        previewBinding.progressBar.setDuration(duration)
        previewBinding.progressBar.setPosition(position)
        previewBinding.progressBar.setBufferedPosition(position)
        previewBinding.progressBar.setPlayedColor(0xFFB388FF.toInt())
        previewBinding.progressBar.setScrubberColor(0xFFB388FF.toInt())
    }

    private fun buildAppBar(): View = LinearLayout(editorContext).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(4), dp(4), dp(4), dp(4))
        setBackgroundColor(0xFF141218.toInt())
        elevation = dp(4).toFloat()
        addView(historyButton(R.drawable.ic_close, "Cancel") {
            findNavController().popBackStack()
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        addView(TextView(context).apply {
            text = if (resources.configuration.screenWidthDp < 360) "HUD" else "Player HUD"
            contentDescription = getString(R.string.settings_customize_hud)
            textSize = 18f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginStart = dp(4) })
        undoButton = historyButton(R.drawable.ic_undo_24, "Undo") { undo() }
        addView(undoButton, LinearLayout.LayoutParams(dp(48), dp(48)))
        redoButton = historyButton(R.drawable.ic_redo_24, "Redo") { redo() }
        addView(redoButton, LinearLayout.LayoutParams(dp(48), dp(48)))
        addView(historyButton(R.drawable.baseline_more_vert_black_24, "Layout options") { showLayoutOptions() }, LinearLayout.LayoutParams(dp(48), dp(48)))
        addView(MaterialButton(context).apply {
            text = "Save"
            isAllCaps = false
            configureToolbarTextButton()
            setOnClickListener {
                store.save(workingConfig)
                (requireActivity() as? SettingsActivity)?.setHudResult()
                findNavController().popBackStack()
            }
        }, LinearLayout.LayoutParams(dp(64), dp(48)))
    }

    private fun historyButton(icon: Int, description: String, action: () -> Unit): ImageButton =
        ImageButton(editorContext).apply {
            setImageResource(icon)
            imageTintList = ColorStateList.valueOf(Color.WHITE)
            scaleType = android.widget.ImageView.ScaleType.CENTER
            background = RippleDrawable(
                ColorStateList.valueOf(0x33FFFFFF),
                roundedBackground(Color.TRANSPARENT),
                null,
            )
            contentDescription = description
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            setPadding(0, 0, 0, 0)
            setOnClickListener { action() }
        }

    private fun MaterialButton.configureToolbarTextButton() {
        textSize = 14f
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        minWidth = 0
        minimumWidth = 0
        insetTop = 0
        insetBottom = 0
        insetLeft = 0
        insetRight = 0
        setPadding(dp(4), 0, dp(4), 0)
    }

    private fun instructionLabel(): TextView = TextView(editorContext).apply {
        text = getString(R.string.settings_hud_editor_drag_hint)
        textSize = 12f
        setTextColor(0xFFB8B0C2.toInt())
        setPadding(0, dp(8), 0, 0)
        maxLines = 2
    }

    private fun orientationButton(text: String, action: () -> Unit): MaterialButton = MaterialButton(editorContext).apply {
        textSize = 12f
        this.text = text
        isAllCaps = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        minWidth = 0
        minimumWidth = 0
        insetLeft = 0
        insetRight = 0
        setPadding(dp(4), 0, dp(4), 0)
        setOnClickListener { action() }
    }

    private fun moveButton(label: String, description: Int, dx: Int, dy: Int): MaterialButton {
        fun move(first: Boolean): Boolean {
            val id = selected ?: return false
            val before = snapshot()
            val next = preview.nudgeEditorControl(id, dx, dy) ?: return false
            guideOverlay.clearCollision()
            setProfile(next)
            if (first) commitAction(before)
            return true
        }

        return alignmentButton(label) { move(first = true) }.apply {
            contentDescription = getString(description)
            textSize = 22f
            setOnLongClickListener {
                if (move(first = true) && isPressed) {
                    // Only the first step adds an undo entry. Any other edit ends the hold.
                    val repeat = object : Runnable {
                        var expected = snapshot()
                        override fun run() {
                            if (!isPressed || !isShown || !hasWindowFocus() || expected != snapshot()) return
                            if (!move(first = false)) return
                            expected = snapshot()
                            postDelayed(this, 65L)
                        }
                    }
                    postDelayed(repeat, 65L)
                }
                true
            }
        }
    }

    private fun alignmentButton(text: String, action: () -> Unit): MaterialButton = MaterialButton(editorContext).apply {
        this.text = text
        isAllCaps = false
        textSize = 12f
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        minWidth = 0
        minimumWidth = 0
        insetLeft = 0
        insetRight = 0
        setPadding(dp(4), 0, dp(4), 0)
        configureSecondaryButton()
        setOnClickListener { action() }
    }

    private fun MaterialButton.configureSecondaryButton() {
        // Tonal pill: reads as a button without the heavy outline.
        cornerRadius = dp(24)
        backgroundTintList = ColorStateList.valueOf(0xFF3A3345.toInt())
        strokeWidth = 0
        setTextColor(0xFFE9DDFF.toInt())
    }

    private fun weightedButtonParams(last: Boolean = false) = LinearLayout.LayoutParams(0, dp(48), 1f).apply {
        if (!last) marginEnd = dp(4)
    }

    private fun showControlPicker() {
        elementSwitches.clear()
        elementRows.clear()
        elementList = LinearLayout(editorContext).apply { orientation = LinearLayout.VERTICAL }
        HudElementRegistry.all.filter { it.isMovable && it.id in playback.controls }.forEach { addElementRow(it.id) }
        updateElementList()
        val scroll = NestedScrollView(editorContext).apply { addView(elementList) }
        controlPicker = MaterialAlertDialogBuilder(editorContext)
            .setTitle(R.string.settings_hud_editor_choose_control)
            .setView(scroll)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        controlPicker?.setOnDismissListener {
            elementSwitches.clear()
            elementRows.clear()
            controlPicker = null
        }
        controlPicker?.show()
    }

    private fun trackDialog(dialog: androidx.appcompat.app.AlertDialog) {
        editorDialogs.add(dialog)
        dialog.setOnDismissListener { editorDialogs.remove(dialog) }
    }

    private val essentialControls = setOf(HudElementId.PLAY_PAUSE, HudElementId.MORE)

    /** Hiding these can leave the player without a way back, so ask first. */
    private fun confirmHideEssentialControl(id: HudElementId) {
        suppressPanelCallbacks = true
        enabledSwitch.isChecked = true
        suppressPanelCallbacks = false
        MaterialAlertDialogBuilder(editorContext)
            .setTitle("Hide ${displayName(id).lowercase()}?")
            .setMessage(
                "This control is how you play, pause or reach player options. " +
                    "You can show it again here at any time.",
            )
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton("Hide") { _, _ ->
                updateSelected(id, transform = { placement -> placement.copy(enabled = false) })
            }
            .show().also(::trackDialog)
    }

    private fun showResetUndo(message: String) {
        val anchor = view ?: return
        com.google.android.material.snackbar.Snackbar.make(anchor, message, com.google.android.material.snackbar.Snackbar.LENGTH_LONG)
            .setAction("Undo") { undo() }
            .show()
    }

    private fun replaceProfile(value: HudProfile) {
        val before = snapshot()
        setProfile(value)
        selectElement(null)
        commitAction(before)
    }

    private fun showTemplates() {
        val options = listOf(
            "Classic" to HudTemplate.CLASSIC,
            "Compact" to HudTemplate.COMPACT,
            "Minimal" to HudTemplate.MINIMAL,
        )
        MaterialAlertDialogBuilder(editorContext)
            .setTitle("Apply template to this layout")
            .setItems(options.map { it.first }.toTypedArray()) { _, index ->
                replaceProfile(options[index].second.create(playback).copy(snapToGuides = currentProfile().snapToGuides))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show().also(::trackDialog)
    }

    private fun showLayoutOptions() {
        val actions = listOf<Pair<String, () -> Unit>>(
            getString(R.string.settings_hud_use_for_both) to { useCurrentSetupForBoth() },
            getString(R.string.settings_hud_copy_setup) to { copySetup() },
            getString(R.string.settings_hud_paste_setup) to { pasteSetup() },
            "Restore recommended layout (this orientation)" to {
                val before = snapshot()
                setProfile(PlayerHudDefaults.config().profile(orientation))
                selectElement(null)
                commitAction(before)
                showResetUndo("Recommended layout restored")
            },
            "Reset both orientations for this mode" to {
                val before = snapshot()
                workingConfig = workingConfig
                    .withProfile(HudOrientation.PORTRAIT, playback, PlayerHudDefaults.config().portrait)
                    .withProfile(HudOrientation.LANDSCAPE, playback, PlayerHudDefaults.config().landscape)
                setProfile(currentProfile())
                selectElement(null)
                commitAction(before)
                showResetUndo("Recommended layout restored")
            },
        )
        MaterialAlertDialogBuilder(editorContext)
            .setTitle("Layout options")
            .setItems(actions.map { it.first }.toTypedArray()) { _, which -> actions[which].second() }
            .setNegativeButton(android.R.string.cancel, null)
            .show().also(::trackDialog)
    }

    private fun addElementRow(id: HudElementId) {
        val row = LinearLayout(editorContext).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(12), 0, dp(8), 0)
            background = roundedBackground(0x0029242F)
            setOnClickListener {
                selectElement(id)
                controlPicker?.dismiss()
                editorScroll.scrollTo(0, 0)
            }
        }
        row.addView(TextView(editorContext).apply {
            text = displayName(id)
            textSize = 14f
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            minWidth = 0
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val toggle = MaterialSwitch(editorContext).apply {
            contentDescription = "Show ${displayName(id)}"
            minWidth = 0
            minimumWidth = dp(48)
            setOnCheckedChangeListener { _, value ->
                if (!suppressPanelCallbacks) {
                    selectElement(id)
                    updateSelected(id, transform = { placement ->
                        placementWithEnabledState(id, placement, value)
                    })
                }
            }
        }
        elementSwitches[id] = toggle
        elementRows[id] = row
        row.addView(toggle, LinearLayout.LayoutParams(dp(56), dp(48)))
        elementList.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)))
    }

    private fun selectPlayback(value: HudPlayback) {
        if (playback == value) return
        finishSliderAction()
        playback = value
        preview.setPreviewPlayback(value)
        syncPreviewProgress()
        selectElement(null)
        selectOrientation(orientation)
    }

    private fun selectOrientation(value: HudOrientation) {
        orientation = value
        updateOrientationButtons()
        setProfile(currentProfile())
        selected?.let(::selectElement)
        updateElementList()
    }

    private fun updateOrientationButtons() {
        previewContainer.previewOrientation = orientation
        listOf(
            liveButton to (playback == HudPlayback.LIVE),
            vodButton to (playback == HudPlayback.VOD),
            portraitButton to (orientation == HudOrientation.PORTRAIT),
            landscapeButton to (orientation == HudOrientation.LANDSCAPE),
        ).forEach { (button, isSelected) ->
            button.isSelected = isSelected
            button.backgroundTintList = ColorStateList.valueOf(
                if (isSelected) 0xFFD0C2FF.toInt() else 0xFF332D3B.toInt(),
            )
            button.setTextColor(if (isSelected) 0xFF241A3A.toInt() else Color.WHITE)
        }
    }

    private fun setProfile(value: HudProfile) {
        workingConfig = workingConfig.withProfile(orientation, playback, value)
        preview.setHudOrientationAndProfile(orientation, value)
        guideOverlay.invalidate()
        updateSelectedPanel()
        updateElementList()
        updateHistoryButtons()
    }

    private fun finishSliderAction() {
        sliderStartSnapshot?.let { commitAction(it) }
        sliderStartSnapshot = null
    }

    private fun snapshot(): HudEditorSnapshot = HudEditorSnapshot(workingConfig, playback, orientation, selected)

    private fun commitAction(before: HudEditorSnapshot) {
        val after = snapshot()
        if (before.config == after.config) return
        undoStack.addLast(before)
        while (undoStack.size > HISTORY_LIMIT) undoStack.removeFirst()
        redoStack.clear()
        updateHistoryButtons()
    }

    private fun applySnapshot(value: HudEditorSnapshot) {
        workingConfig = value.config
        playback = value.playback
        preview.setPreviewPlayback(playback)
        syncPreviewProgress()
        orientation = value.orientation
        selected = value.selected
        updateOrientationButtons()
        preview.setHudOrientationAndProfile(orientation, currentProfile())
        guideOverlay.clearCollision()
        guideOverlay.setDragging(false)
        guideOverlay.selected = selected
        updateSelectedPanel()
        updateElementList()
        updateHistoryButtons()
        guideOverlay.invalidate()
    }

    private fun undo() {
        if (undoStack.isEmpty()) return
        val target = undoStack.removeLast()
        redoStack.addLast(snapshot())
        applySnapshot(target)
    }

    private fun redo() {
        if (redoStack.isEmpty()) return
        val target = redoStack.removeLast()
        undoStack.addLast(snapshot())
        applySnapshot(target)
    }

    private fun updateHistoryButtons() {
        if (!::undoButton.isInitialized || !::redoButton.isInitialized) return
        undoButton.isEnabled = undoStack.isNotEmpty()
        redoButton.isEnabled = redoStack.isNotEmpty()
        undoButton.alpha = if (undoButton.isEnabled) 1f else 0.45f
        redoButton.alpha = if (redoButton.isEnabled) 1f else 0.45f
    }

    private fun currentProfile(): HudProfile = workingConfig.profile(orientation, playback)

    private fun placement(id: HudElementId): HudPlacement = currentProfile().placements[id]
        ?: if (preview.isLaidOut) {
            preview.defaultEditorPlacement(id)
        } else {
            HudDefaultLayout.semanticFallback(id, orientation, currentProfile().defaultPolicyVersion)
        }

    private fun materializeDefault() {
        if (currentProfile().mode != HudProfileMode.DEFAULT) return
        val materialized = preview.materializedDefaultProfile()
        workingConfig = workingConfig.withProfile(orientation, playback, materialized)
    }

    private fun selectElement(id: HudElementId?) {
        selected = id
        guideOverlay.clearCollision()
        guideOverlay.selected = id
        updateSelectedPanel()
        updateElementList()
        guideOverlay.invalidate()
    }

    private fun updateSelectedPanel() {
        suppressPanelCallbacks = true
        snapSwitch.isChecked = currentProfile().snapToGuides
        bindSlider(globalScaleSlider, (HudScale.GLOBAL_MIN * 100f).roundToInt(), (HudScale.GLOBAL_MAX * 100f).roundToInt(), (currentProfile().globalScale * 100f).roundToInt())
        globalScaleValueText.text = "${globalScaleSlider.value.roundToInt()}%"
        suppressPanelCallbacks = false
        val id = selected ?: run {
            selectedText.text = "Choose a control to edit"
            setSelectedControlsVisible(false)
            return
        }
        val value = placement(id)
        selectedText.text = displayName(id)
        val isTime = id == HudElementId.TIME_STATUS
        alignmentTitle.text = if (isTime) "Place above timeline" else "Align selected control"
        timeAlignButton.isVisible = isTime
        alignmentRow.isVisible = !isTime
        timeDockRow.isVisible = isTime
        liftSlider.isVisible = isTime && value.timeDock != null && value.enabled
        liftLabel.isVisible = liftSlider.isVisible
        if (liftSlider.isVisible) {
            liftLabel.text = "Raise timer  +${value.timeLiftDp} dp"
            bindSlider(liftSlider, 0, HudDefaultLayout.MAX_TIME_LIFT, value.timeLiftDp)
        }
        timeDockButtons.forEach { (dock, button) ->
            button.isSelected = value.timeDock == dock
            button.backgroundTintList = ColorStateList.valueOf(
                if (button.isSelected) 0xFFD0C2FF.toInt() else 0xFF3A3345.toInt(),
            )
            button.setTextColor(if (button.isSelected) 0xFF241A3A.toInt() else 0xFFE9DDFF.toInt())
        }
        setSelectedControlsVisible(true)
        val spec = HudElementRegistry.get(id)
        setSwapButtonVisible(value.enabled && spec.isInteractive && spec.pivot == HudPivot.CENTER)
        suppressPanelCallbacks = true
        enabledSwitch.isChecked = value.enabled
        // Canvas placement needs a measured safe area. The post-layout refresh
        // in onCreateView updates this hint once the preview has a size.
        placementHintText.isVisible = value.enabled && preview.isLaidOut &&
            !preview.editorDrawsElement(currentProfile(), id)
        movementRow.isVisible = value.enabled && spec.isMovable && !placementHintText.isVisible
        bindSlider(
            scaleSlider,
            (spec.minimumScale * 100f).roundToInt(),
            (spec.maximumScale * 100f).roundToInt(),
            (value.scale * 100f).roundToInt(),
        )
        scaleValueText.text = "${scaleSlider.value.roundToInt()}%"
        suppressPanelCallbacks = false
    }

    private fun setSelectedControlsVisible(visible: Boolean) {
        if (selectedControlsContainer.isVisible == visible) return
        selectedControlsContainer.isVisible = visible
        selectedControlsContainer.requestLayout()
        editorScroll.requestLayout()
    }

    private fun setSwapButtonVisible(visible: Boolean) {
        if (swapButton.isVisible == visible) return
        swapButton.isVisible = visible
        selectedControlsContainer.requestLayout()
        editorScroll.requestLayout()
    }

    private fun placementWithEnabledState(
        id: HudElementId,
        placement: HudPlacement,
        enabled: Boolean,
    ): HudPlacement {
        val isNewPlacement = id !in currentProfile().placements
        return placement.copy(
            enabled = enabled,
            autoArrange = placement.autoArrange || (
                enabled && !placement.enabled && isNewPlacement &&
                    HudDefaultLayout.isAutoArrangeBottomAction(id)
                ),
        )
    }

    private fun updateSelected(
        id: HudElementId,
        transform: (HudPlacement) -> HudPlacement,
        recordHistory: Boolean = true,
    ) {
        val before = snapshot()
        val originalProfile = currentProfile()
        if (currentProfile().mode == HudProfileMode.DEFAULT) materializeDefault()
        val current = placement(id)
        val requested = preview.clampEditorPlacement(id, transform(current))
        val next = if (!requested.enabled || requested.autoArrange) {
            currentProfile().copy(placements = currentProfile().placements + (id to requested))
        } else {
            preview.placeEditorControl(id, preview.dockAtBaseline(id, requested))
                ?: preview.repairEditorPlacement(id, requested)?.let { preview.placeEditorControl(id, it) }
                ?: if (!current.enabled) {
                    preview.collisionFreeEditorPlacement(id, requested)?.let { preview.placeEditorControl(id, it) }
                } else null
        }
        if (next == null) {
            if (originalProfile.mode == HudProfileMode.DEFAULT) setProfile(originalProfile)
            guideOverlay.setCollision(id, preview.editorCollisionIds(id, requested))
            guideOverlay.showDropFeedback("No room at this size")
            updateSelectedPanel()
            updateElementList()
            return
        }
        setProfile(next)
        guideOverlay.clearCollision()
        if (recordHistory) commitAction(before)
        updateSelectedPanel()
        updateElementList()
    }

    private fun updateWorkingPlacement(id: HudElementId, value: HudPlacement) {
        if (currentProfile().mode == HudProfileMode.DEFAULT) materializeDefault()
        val next = currentProfile().copy(
            mode = HudProfileMode.CUSTOM,
            placements = currentProfile().placements + (id to value),
        )
        workingConfig = workingConfig.withProfile(orientation, playback, next)
    }

    private fun alignSelected(
        horizontal: HudEditorHorizontalAlignment? = null,
        vertical: HudEditorVerticalAlignment? = null,
    ) {
        val id = selected ?: return
        val requested = preview.editorPlacementAlignedToCanvas(id, horizontal, vertical) ?: return
        updateSelected(id, transform = { requested })
    }

    private fun showAlignmentDialog() {
        val id = selected ?: return
        val targetIds = preview.resolvedElements()
            .map { it.id }
            .filter { it != id }
        val actions = buildList<Pair<String, () -> Unit>> {
            add("Left edge" to { alignSelected(horizontal = HudEditorHorizontalAlignment.LEFT) })
            add("Center X" to { alignSelected(horizontal = HudEditorHorizontalAlignment.CENTER) })
            add("Right edge" to { alignSelected(horizontal = HudEditorHorizontalAlignment.RIGHT) })
            add("Top edge" to { alignSelected(vertical = HudEditorVerticalAlignment.TOP) })
            add("Center Y" to { alignSelected(vertical = HudEditorVerticalAlignment.CENTER) })
            add("Bottom edge" to { alignSelected(vertical = HudEditorVerticalAlignment.BOTTOM) })
            targetIds.forEach { targetId ->
                add("Center with ${displayName(targetId)}" to {
                    preview.editorPlacementAlignedTo(id, targetId)?.let { requested ->
                        updateSelected(id, transform = { requested })
                    }
                })
            }
        }
        MaterialAlertDialogBuilder(editorContext)
            .setTitle("Align ${displayName(id)}")
            .setItems(actions.map { it.first }.toTypedArray()) { _, which -> actions[which].second() }
            .setNegativeButton(android.R.string.cancel, null)
            .show().also(::trackDialog)
    }

    private fun showSwapDialog() {
        val first = selected ?: return
        val firstSpec = HudElementRegistry.get(first)
        if (!placement(first).enabled || !firstSpec.isInteractive || firstSpec.pivot != HudPivot.CENTER) return
        val candidates = playback.controls.filter { id ->
            id != first &&
                HudElementRegistry.get(id).isInteractive &&
                HudElementRegistry.get(id).pivot == HudPivot.CENTER &&
                placement(id).enabled
        }
        if (candidates.isEmpty()) return
        MaterialAlertDialogBuilder(editorContext)
            .setTitle("Swap ${displayName(first)} with")
            .setItems(candidates.map(::displayName).toTypedArray()) { _, which ->
                swapElements(first, candidates[which])
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show().also(::trackDialog)
    }

    private fun swapElements(first: HudElementId, second: HudElementId) {
        if (!placement(first).enabled || !placement(second).enabled) return
        if (!HudElementRegistry.get(first).isInteractive ||
            !HudElementRegistry.get(second).isInteractive ||
            HudElementRegistry.get(first).pivot != HudPivot.CENTER ||
            HudElementRegistry.get(second).pivot != HudPivot.CENTER
        ) return
        val before = snapshot()
        if (currentProfile().mode == HudProfileMode.DEFAULT) materializeDefault()
        val profile = currentProfile()
        val firstPlacement = placement(first)
        val secondPlacement = placement(second)
        val swapped = profile.copy(
            mode = HudProfileMode.CUSTOM,
            // A swap changes only semantic position. Enabled state and scale
            // belong to the element and must travel with its visual control.
            placements = profile.placements +
                (first to firstPlacement.copy(x = secondPlacement.x, y = secondPlacement.y)) +
                (second to secondPlacement.copy(x = firstPlacement.x, y = firstPlacement.y)),
        )
        if (preview.editorProfileHasCollision(swapped)) {
            applySnapshot(before)
            guideOverlay.setCollision(first, setOf(second))
            guideOverlay.showDropFeedback("Swap would overlap another control")
            guideOverlay.invalidate()
            return
        }
        setProfile(
            swapped,
        )
        commitAction(before)
        selectElement(first)
    }

    private fun resetElement(id: HudElementId) {
        val before = snapshot()
        if (currentProfile().mode == HudProfileMode.DEFAULT) materializeDefault()
        setProfile(currentProfile().copy(
            placements = currentProfile().placements - id,
            placementOrder = currentProfile().placementOrder - id,
        ))
        commitAction(before)
        selectElement(id)
    }

    private fun updateElementList() {
        if (!::elementList.isInitialized) return
        elementSwitches.forEach { (id, toggle) ->
            val value = placement(id)
            suppressPanelCallbacks = true
            toggle.isChecked = value.enabled
            suppressPanelCallbacks = false
            elementRows[id]?.background = roundedBackground(
                if (id == selected) 0xFF463A5A.toInt() else 0x0029242F,
            )
        }
    }

    private fun copySetup() {
        val clipboard = requireContext().getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(
            ClipData.newPlainText(
                getString(R.string.settings_hud_setup_clip_label),
                HudConfigShareCodec.encode(workingConfig),
            ),
        )
        Toast.makeText(requireContext(), R.string.settings_hud_setup_copied, Toast.LENGTH_SHORT).show()
    }

    private fun useCurrentSetupForBoth() {
        val before = snapshot()
        val current = currentProfile()
        workingConfig = workingConfig
            .withProfile(HudOrientation.PORTRAIT, playback, current)
            .withProfile(HudOrientation.LANDSCAPE, playback, current)
        preview.setHudOrientationAndProfile(orientation, current)
        guideOverlay.clearCollision()
        guideOverlay.setDragging(false)
        guideOverlay.selected = selected
        updateSelectedPanel()
        updateElementList()
        guideOverlay.invalidate()
        commitAction(before)
        Toast.makeText(requireContext(), R.string.settings_hud_setup_copied_to_both, Toast.LENGTH_SHORT).show()
    }

    private fun pasteSetup() {
        val raw = runCatching {
            requireContext().getSystemService(ClipboardManager::class.java)
                ?.primaryClip
                ?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)
                ?.coerceToText(requireContext())
                ?.toString()
                ?.trim()
        }.getOrNull().orEmpty()
        val imported = HudConfigShareCodec.decode(raw)?.let(HudConfigMigration::apply)
        if (imported == null) {
            MaterialAlertDialogBuilder(editorContext)
                .setTitle(R.string.settings_hud_setup_invalid_title)
                .setMessage(R.string.settings_hud_setup_invalid_message)
                .setPositiveButton(android.R.string.ok, null)
                .show().also(::trackDialog)
            return
        }

        MaterialAlertDialogBuilder(editorContext)
            .setTitle(R.string.settings_hud_paste_setup_title)
            .setMessage(R.string.settings_hud_paste_setup_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.settings_hud_paste_setup) { _, _ -> applySharedSetup(imported) }
            .show().also(::trackDialog)
    }

    private fun applySharedSetup(config: PlayerHudConfig) {
        val before = snapshot()
        workingConfig = config
        preview.setHudOrientationAndProfile(orientation, currentProfile())
        guideOverlay.clearCollision()
        guideOverlay.setDragging(false)
        guideOverlay.selected = selected
        updateSelectedPanel()
        updateElementList()
        guideOverlay.invalidate()
        commitAction(before)
    }

    private fun displayName(id: HudElementId): String = when (id) {
        HudElementId.STREAM_INFO -> "Stream information"
        HudElementId.TIME_STATUS -> "Playback time"
        HudElementId.PLAY_PAUSE -> "Play / pause"
        HudElementId.SEEK_BACK -> "Seek backward"
        HudElementId.SEEK_FORWARD -> "Seek forward"
        HudElementId.MORE -> "More options"
        HudElementId.INTERACTION_LOCK -> "Lock controls"
        HudElementId.QUALITY -> "Video quality"
        HudElementId.CAST -> getString(R.string.player_cast_to_device)
        else -> id.name.replace('_', ' ').lowercase().replaceFirstChar(Char::uppercase)
    }

    private fun bindSlider(slider: Slider, minimum: Int, maximum: Int, value: Int) {
        val min = minimum.coerceAtMost(maximum)
        val max = maximum.coerceAtLeast(min + 1)
        // Material Slider validates stepped values against exact float
        // endpoints. Bind the editor in integer percentages, even though the
        // persisted layout model remains a Float.
        if (slider.valueFrom != min.toFloat() || slider.valueTo != max.toFloat()) {
            slider.stepSize = 0f
            slider.valueFrom = min.toFloat()
            slider.valueTo = max.toFloat()
            slider.stepSize = 1f
        }
        val target = value.coerceIn(min, max).toFloat()
        if (slider.value != target) slider.value = target
    }

    private fun roundedBackground(color: Int) = android.graphics.drawable.GradientDrawable().apply {
        shape = android.graphics.drawable.GradientDrawable.RECTANGLE
        cornerRadius = dp(20).toFloat()
        setColor(color)
    }

    private fun dp(value: Int): Int = (value * density).roundToInt()

    private class PreviewAspectFrameLayout(context: Context) : FrameLayout(context) {
        var previewOrientation = HudOrientation.PORTRAIT
            set(value) {
                if (field == value) return
                field = value
                requestLayout()
            }

        private val aspectRatio = 16f / 9f
        private val maxPreviewWidth = (720f * resources.displayMetrics.density).roundToInt()

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val availableWidth = when (MeasureSpec.getMode(widthMeasureSpec)) {
                MeasureSpec.UNSPECIFIED -> maxPreviewWidth
                else -> MeasureSpec.getSize(widthMeasureSpec)
            }
            val heightMode = MeasureSpec.getMode(heightMeasureSpec)
            val availableHeight = MeasureSpec.getSize(heightMeasureSpec)
            val heightLimitedWidth = if (heightMode != MeasureSpec.UNSPECIFIED) {
                (availableHeight * aspectRatio).roundToInt()
            } else maxPreviewWidth
            val width = availableWidth.coerceAtMost(maxPreviewWidth).coerceAtMost(heightLimitedWidth).coerceAtLeast(0)
            val height = (width / aspectRatio).roundToInt()
            setMeasuredDimension(resolveSize(width, widthMeasureSpec), resolveSize(height, heightMeasureSpec))
            // The inspector can leave far less room than playback. Measure the
            // production HUD and guides in player coordinates, then scale both
            // together. Android applies the inverse transform to touch events.
            val config = resources.configuration
            val density = resources.displayMetrics.density
            // When rotating to portrait, the current status/navigation bars
            // consume height, not the width of the future portrait player.
            val rotatedPortrait = previewOrientation == HudOrientation.PORTRAIT &&
                config.screenWidthDp > config.screenHeightDp && rootView.height > 0
            val playerWidth = hudPreviewWidth(
                (config.screenWidthDp * density).roundToInt(),
                if (rotatedPortrait) rootView.height else (config.screenHeightDp * density).roundToInt(),
                previewOrientation,
            ).coerceAtLeast(1)
            val playerHeight = (playerWidth / aspectRatio).roundToInt().coerceAtLeast(1)
            for (index in 0 until childCount) {
                val child = getChildAt(index)
                val video = child is PlayerView
                if (video && child.measuredWidth == measuredWidth &&
                    child.measuredHeight == measuredHeight && !child.isLayoutRequested
                ) continue
                if (!video) {
                    child.pivotX = 0f
                    child.pivotY = 0f
                    child.scaleX = measuredWidth.toFloat() / playerWidth
                    child.scaleY = measuredHeight.toFloat() / playerHeight
                }
                child.measure(
                    MeasureSpec.makeMeasureSpec(if (video) measuredWidth else playerWidth, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(if (video) measuredHeight else playerHeight, MeasureSpec.EXACTLY),
                )
            }
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            for (index in 0 until childCount) {
                val child = getChildAt(index)
                if (child is PlayerView && !child.isLayoutRequested && child.left == 0 &&
                    child.top == 0 && child.right == width && child.bottom == height
                ) continue
                child.layout(0, 0, child.measuredWidth, child.measuredHeight)
            }
        }
    }

    private class HudGuideOverlayView(
        context: Context,
        private val preview: PlayerHudLayout,
    ) : View(context) {
        private val paint = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1f }
        private val dashedOutline = DashPathEffect(floatArrayOf(5f, 4f), 0f)
        var selected: HudElementId? = null
        var collision: HudElementId? = null
        private var collisionIds: Set<HudElementId> = emptySet()
        private var dragging = false
        private var prospectiveGuides: List<com.github.andreyasadchy.xtra.ui.player.hud.HudEditorGuide> = emptyList()
        private var releaseGuides: List<com.github.andreyasadchy.xtra.ui.player.hud.HudEditorGuide> = emptyList()
        private var feedbackText: String? = null
        private var feedbackUntil = 0L

        fun setDragging(value: Boolean) {
            dragging = value
            if (!value) prospectiveGuides = emptyList()
            invalidate()
        }

        fun setProspectiveGuides(value: List<com.github.andreyasadchy.xtra.ui.player.hud.HudEditorGuide>) {
            prospectiveGuides = value
        }

        fun setCollision(selectedId: HudElementId, blockers: Set<HudElementId>) {
            selected = selectedId
            collision = selectedId.takeIf { blockers.isNotEmpty() }
            collisionIds = if (collision == null) blockers else blockers + selectedId
        }

        fun clearCollision() {
            collision = null
            collisionIds = emptySet()
            feedbackText = null
            feedbackUntil = 0L
            prospectiveGuides = emptyList()
            releaseGuides = emptyList()
        }

        fun showDropResult(result: com.github.andreyasadchy.xtra.ui.player.hud.HudEditorDropResult) {
            releaseGuides = result.guides
            feedbackText = result.explanation
            feedbackUntil = android.os.SystemClock.uptimeMillis() + 1100L
            postDelayed({ invalidate() }, 1150L)
        }

        fun showDropFeedback(text: String?) {
            releaseGuides = emptyList()
            feedbackText = text
            feedbackUntil = android.os.SystemClock.uptimeMillis() + 1600L
            postDelayed({ invalidate() }, 1650L)
        }

        override fun onDraw(canvas: Canvas) {
            val safe = preview.safeHudRect()
            val showGuides = dragging || collision != null || android.os.SystemClock.uptimeMillis() < feedbackUntil
            if (showGuides && preview.hudProfile().snapToGuides) {
                val guides = prospectiveGuides + releaseGuides
                guides.forEach { guide ->
                    paint.style = Paint.Style.FILL
                    paint.color = when (guide.kind) {
                        com.github.andreyasadchy.xtra.ui.player.hud.HudEditorGuideKind.SAFE_CENTER -> 0xFFB388FF.toInt()
                        com.github.andreyasadchy.xtra.ui.player.hud.HudEditorGuideKind.CONTROL_BASELINE -> 0xFFE0B7FF.toInt()
                        else -> 0xCC8FD3FF.toInt()
                    }
                    if (guide.axis == com.github.andreyasadchy.xtra.ui.player.hud.HudEditorGuideAxis.VERTICAL) {
                        canvas.drawRect(guide.coordinate - 0.75f, safe.top, guide.coordinate + 0.75f, safe.bottom, paint)
                    } else {
                        canvas.drawRect(safe.left, guide.coordinate - 0.75f, safe.right, guide.coordinate + 0.75f, paint)
                    }
                }
            }
            preview.resolvedElements().forEach { element ->
                if (element.id != selected && element.id !in collisionIds) return@forEach
                val isSelected = element.id == selected
                val isCollision = element.id in collisionIds
                if (isSelected) {
                    // The visual bounds are the editor bounds. Runtime touch
                    // geometry follows the same rectangle, so the selection
                    // outline never advertises invisible padding.
                    paint.color = if (isCollision) 0xFFFF6B6B.toInt() else 0xFFB388FF.toInt()
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = 2f
                    paint.pathEffect = null
                    canvas.drawRect(
                        element.visualRect.left,
                        element.visualRect.top,
                        element.visualRect.right,
                        element.visualRect.bottom,
                        paint,
                    )
                    if (element.hitRect != element.visualRect && (dragging || isCollision)) {
                        paint.color = if (isCollision) 0x99FF6B6B.toInt() else 0x669B8CFF
                        paint.strokeWidth = 1f
                        paint.pathEffect = dashedOutline
                        canvas.drawRect(
                            element.hitRect.left,
                            element.hitRect.top,
                            element.hitRect.right,
                            element.hitRect.bottom,
                            paint,
                        )
                        paint.pathEffect = null
                    }
                } else if (isCollision) {
                    // Collision feedback is about competing touch targets,
                    // therefore the blocker outline remains its hit rect.
                    paint.color = 0xFFFF6B6B.toInt()
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = 1f
                    paint.pathEffect = null
                    canvas.drawRect(
                        element.hitRect.left,
                        element.hitRect.top,
                        element.hitRect.right,
                        element.hitRect.bottom,
                        paint,
                    )
                }
            }
            val label = feedbackText ?: collision?.let { selectedId ->
                val blockers = collisionIds
                    .filter { it != selectedId }
                    .joinToString { it.name.replace('_', ' ').lowercase() }
                "Overlaps $blockers"
            }
            if (showGuides && label != null) {
                val density = resources.displayMetrics.density
                paint.textSize = 12f * density
                val fittedLabel = TextUtils.ellipsize(label, paint, (safe.width - 32f * density).coerceAtLeast(0f), TextUtils.TruncateAt.END).toString()
                val textWidth = paint.measureText(fittedLabel) + 24f * density
                val labelHeight = 28f * density
                val labelTop = (safe.bottom - labelHeight - 4f * density)
                    .coerceAtLeast(safe.top + 4f * density)
                paint.style = Paint.Style.FILL
                paint.color = 0xDD2A1D2F.toInt()
                canvas.drawRoundRect(
                    safe.centerX - textWidth / 2f,
                    labelTop,
                    safe.centerX + textWidth / 2f,
                    labelTop + labelHeight,
                    14f * density,
                    14f * density,
                    paint,
                )
                paint.color = Color.WHITE
                paint.textAlign = Paint.Align.CENTER
                canvas.drawText(fittedLabel, safe.centerX, labelTop + 18f * density, paint)
                paint.textAlign = Paint.Align.LEFT
            }
        }
    }
}
