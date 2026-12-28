package com.github.andreyasadchy.xtra.ui.player

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.Icon
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.util.Log
import android.util.Rational
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.RoundedCorner
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewPropertyAnimator
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.trackPipAnimationHintView
import androidx.annotation.OptIn
import androidx.annotation.StringRes
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.doOnLayout
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.fragment.app.viewModels
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.withResumed
import androidx.media3.session.MediaController
import androidx.media3.common.C as Media3C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.TimeBar
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.RecyclerView
import com.github.andreyasadchy.xtra.BuildConfig
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsCategory
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsField
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsFieldKey
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsPhase
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsSeverity
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsTransport
import com.github.andreyasadchy.xtra.databinding.FragmentPlayerBinding
import com.github.andreyasadchy.xtra.model.VideoQuality
import com.github.andreyasadchy.xtra.repository.preload.StreamPreloadPolicy
import com.github.andreyasadchy.xtra.model.ui.Clip
import com.github.andreyasadchy.xtra.model.ui.OfflineVideo
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.model.ui.Video
import com.github.andreyasadchy.xtra.ui.channel.ChannelPagerFragmentDirections
import com.github.andreyasadchy.xtra.ui.chat.ChatFragment
import com.github.andreyasadchy.xtra.ui.chat.ReplayMoments
import com.github.andreyasadchy.xtra.ui.common.BaseNetworkFragment
import com.github.andreyasadchy.xtra.ui.common.RadioButtonDialogFragment
import com.github.andreyasadchy.xtra.ui.common.formatStreamUptime
import com.github.andreyasadchy.xtra.ui.common.parseStreamStartedAtMs
import com.github.andreyasadchy.xtra.ui.common.diagnosticToken
import com.github.andreyasadchy.xtra.ui.download.DownloadDialog
import com.github.andreyasadchy.xtra.ui.game.GamePagerFragmentDirections
import com.github.andreyasadchy.xtra.ui.main.MainActivity
import com.github.andreyasadchy.xtra.ui.player.captions.engine.SystemSpeechAvailability
import com.github.andreyasadchy.xtra.ui.player.captions.liveCaptionUsesSystemEngine
import com.google.mlkit.genai.common.FeatureStatus
import com.github.andreyasadchy.xtra.ui.player.captions.MoonshineModelState
import com.github.andreyasadchy.xtra.ui.tv.TvFocusHelper
import com.github.andreyasadchy.xtra.ui.tv.TvChatMode
import com.github.andreyasadchy.xtra.ui.tv.applyTvChatPresentation as applyTvChatPresentationLayout
import com.github.andreyasadchy.xtra.ui.tv.tvChatMode
import com.github.andreyasadchy.xtra.ui.tv.tvChatOverlayConfig
import com.github.andreyasadchy.xtra.ui.tv.TvPlayerCommand
import com.github.andreyasadchy.xtra.ui.tv.TvRemoteKeyHandler
import com.github.andreyasadchy.xtra.ui.tv.tvPlayerCommand
import com.github.andreyasadchy.xtra.util.applyAppOrientation
import com.github.andreyasadchy.xtra.util.isTelevision
import com.github.andreyasadchy.xtra.repository.preload.StreamPreloadCoordinator
import com.github.andreyasadchy.xtra.ui.player.Media3PlayerViewModel.Companion.Media3PlayerViewModelFactory
import com.github.andreyasadchy.xtra.ui.settings.EXTRA_SETTINGS_SCREEN
import com.github.andreyasadchy.xtra.ui.settings.EXTRA_SETTINGS_HIGHLIGHT_PREFERENCE
import com.github.andreyasadchy.xtra.ui.settings.SETTINGS_SCREEN_LIVE_CAPTIONS
import com.github.andreyasadchy.xtra.ui.settings.SETTINGS_SCREEN_PLAYER
import com.github.andreyasadchy.xtra.ui.settings.SettingsActivity
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.getAlertDialogBuilder
import com.github.andreyasadchy.xtra.util.httpProxyHost
import com.github.andreyasadchy.xtra.util.httpProxyPort
import com.github.andreyasadchy.xtra.util.isChatEnabled
import com.github.andreyasadchy.xtra.ui.player.hud.HudElementId
import com.github.andreyasadchy.xtra.ui.player.hud.HudOrientation
import com.github.andreyasadchy.xtra.ui.player.hud.PlayerHudVisibilityController
import com.github.andreyasadchy.xtra.util.prefs
import com.github.andreyasadchy.xtra.util.isVaftEnabled
import com.github.andreyasadchy.xtra.util.tokenPrefs
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.color.MaterialColors
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.timepicker.MaterialTimePicker
import com.google.android.material.timepicker.TimeFormat
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.request.target
import coil3.request.transformations
import coil3.transform.CircleCropTransformation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

/**
 * Shared player UI, gestures and controller wiring. [Media3Fragment] is the only concrete
 * subclass and adds the screen-specific behaviour (video info, clip editing).
 */
@OptIn(UnstableApi::class)
abstract class Media3PlayerFragment : BaseNetworkFragment(), VodMomentsHost, RadioButtonDialogFragment.OnSortOptionChanged, RadioButtonDialogFragment.HeaderProvider, RadioButtonDialogFragment.OnRetryOptions, TvRemoteKeyHandler {

    private enum class ChatRulesLoadState { IDLE, LOADING, LOADED, FAILED }

    private var _binding: FragmentPlayerBinding? = null
    private var qualityLabelSingleLine: Boolean? = null
    private var qualityLabelCatalog: List<VideoQuality>? = null
    private var qualityLabelLocales: String? = null
    private var qualityLabels: List<Pair<String, VideoQuality>>? = null
    internal val networkQualityRequest = NetworkQualityRequest()
    protected val binding get() = _binding!!
    protected val viewModel: Media3PlayerViewModel by viewModels { Media3PlayerViewModelFactory }
    internal var pendingStreamUrl: StreamPreloadCoordinator.SelectedUrl? = null
    protected var chatFragment: ChatFragment? = null

    protected var videoType: String? = null
    protected var pendingStreamStartReason: String? = null
    protected var restoredPlaybackController: MediaController? = null
        private set
    protected val xtraModule
        get() = (requireContext().applicationContext as XtraApp).xtraModule
    private var isPortrait = false
    var isMaximized = true
        set(value) {
            val expanding = value && !field
            field = value
            if (expanding) onPlayerExpanded()
        }

    protected open fun onPlayerExpanded() {}
    private var isChatOpen = true
    private var pipChat = PipChat.UNAVAILABLE
        set(value) {
            if (field != value) pipActions = null
            field = value
        }
    private var pipChatSourceRectHint: Rect? = null
    private var pipAspectRatio: Rational? = null
    private var pipSourceRectHint: Rect? = null
    private var pipChatPreferenceListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var channelChatRules: List<String> = emptyList()
    private var chatRulesLoadState = ChatRulesLoadState.IDLE
    private var chatRulesLoadJob: Job? = null
    private var chatRulesChannelKey: String? = null
    private var autoShowChatRulesForChannel = false
    private var autoChatRulesDialogQueued = false
    private var isKeyboardShown = false
    private var resizeMode = 0
    private var videoAspectRatio = 16f / 9f
    private var chatWidthLandscape = 0
    private var phoneChatOverlayGesture: PhoneChatOverlayGestureController? = null
    private val swipeBrightnessViewModel: PlayerSwipeBrightnessViewModel by activityViewModels()
    private var swipeGestureController: PlayerSwipeGestureController? = null

    private var activePointerId = -1
    private var lastX = 0f
    private var lastY = 0f
    private var velocityTracker: VelocityTracker? = null
    private var isTap = false
    private var tapEventTime = 0L
    private var startTranslationX = 0f
    private var startTranslationY = 0f
    private var statusBarSwipe = false
    private var chatStatusBarSwipe = false
    private var isAnimating = false
    private var moveAnimation: ViewPropertyAnimator? = null
    protected var useController = true
    private val hudVisibility = PlayerHudVisibilityController(
        rootProvider = { _binding?.playerControls?.root },
        televisionProvider = { _binding?.root?.context?.isTelevision() == true },
        onVisibilityChanged = ::onHudVisibilityChanged,
    )
    protected var controllerAutoHide: Boolean
        get() = hudVisibility.autoHideEnabled
        set(value) { hudVisibility.autoHideEnabled = value }
    private var controllerHideOnTouch: Boolean
        get() = hudVisibility.hideOnTouch
        set(value) { hudVisibility.hideOnTouch = value }
    private var isInteractionLocked = false
    private var interactionLockBackCallback: OnBackPressedCallback? = null
    private val controllerHideAction = hudVisibility.hideRunnable()
    private val controllerIsAnimating: Boolean get() = hudVisibility.isAnimating
    private var backgroundColor: Int? = null
    private var backgroundVisible = false
    private var pipPlaying = false
    private var pipActions: List<RemoteAction>? = null
    private var loadedChannelAvatarUrl: String? = null
    private var streamRestartAttempt = 0
    private var liveRewindVod: LiveRewindVod? = null
    private var liveRewindStreamId: String? = null
    private var liveRewindStreamCreatedAt: String? = null
    private var livePlaybackMode: LivePlaybackMode = LivePlaybackMode.Live
    private var liveRewindStateSyncPending = false
    private var liveRewindScrubPositionMs: Long? = null
    private var liveRewindTransitionPositionMs: Long? = null
    private var liveRewindDiscoveryJob: Job? = null
    private var liveRewindTickerJob: Job? = null
    private var streamUptimeTickerJob: Job? = null
    private var parsedStreamStart: String? = null
    private var parsedStreamStartMs: Long? = null
    private var liveRewindSwitchJob: Job? = null
    internal val rewindQualityValidation = RewindQualityValidation()
    private var liveCaptionModelVerificationJob: Job? = null
    private var liveRewindSessionGeneration = 0L
    private var liveRewindSwitchGeneration = 0L
    private var liveRewindFrozenEdgeMs: Long? = null
    private var pausedLivePositionMs: Long? = null
    private var liveRewindStreamWasLive = false
    private var streamUptimeWasLive = false
    private var liveRewindStreamOffline = false
    private var pendingLiveSession: LiveRewindSession? = null
    private var liveRewindSwitching = false
    private var liveRewindReturningLive = false
    private var liveRewindPendingVodId: String? = null
    private var liveRewindPendingTargetMs: Long? = null
    private val liveTapSeekAccumulator = LiveTapSeekAccumulator()
    private val liveTapSeekCommitAction = Runnable { commitLiveTapSeek() }
    private val liveTapSeekFeedbackHideAction = Runnable { hideLiveTapSeekFeedback() }
    private val liveTapSeekDoubleTapState = LiveTapSeekDoubleTapState()
    private var renderedLiveRewindState: LiveRewindRenderState? = null
    // Keep deferred clicks separate from rendering and retries. Fragment lint
    // recursively follows the return-to-live path back into progress updates.
    private val returnToLiveClickListener = View.OnClickListener {
        showController(force = true)
        goLive()
    }
    private val retryGoLiveClickListener = View.OnClickListener { goLive(force = true) }
    private var lastTvFocusedControl: View? = null
    private var pendingTvFocusRequest: Runnable? = null

    private data class LiveRewindRenderState(
        val edgeMs: Long,
        val progressPositionMs: Long?,
        val timeText: String,
        val timeDescription: String,
        val timeActionable: Boolean,
        val liveIndicatorVisible: Boolean,
        val liveIndicatorAtEdge: Boolean,
    )

    private val backPressedCallback = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            if (requireContext().isTelevision()) {
                if (binding.playerControls.root.isVisible) {
                    hideController(force = true)
                    binding.dragView.requestFocus()
                } else {
                    closeCurrentPlayer()
                }
            } else minimize()
        }
    }

    override fun handleTvKeyEvent(event: android.view.KeyEvent): Boolean {
        if (!requireContext().isTelevision()) return false
        if (binding.playerControls.root.isVisible) {
            val isTvFocusRecoveryKey = event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_LEFT ||
                event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_RIGHT ||
                event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_UP ||
                event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_DOWN ||
                event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER ||
                event.keyCode == android.view.KeyEvent.KEYCODE_ENTER ||
                event.keyCode == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER
            if (isTvFocusRecoveryKey && !hasTvFocusInside(binding.playerControls.root)) {
                val preferred = lastTvFocusedControl?.let(::activeTvControl)
                    ?: activeTvControl(binding.playerControls.playPause)
                if (preferred == null) {
                    if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                        binding.dragView.requestFocus()
                    }
                    return true
                }
                if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    preferred.requestFocus()
                    lastTvFocusedControl = preferred
                }
                if (event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_LEFT ||
                    event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_RIGHT ||
                    event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_UP ||
                    event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_DOWN
                ) {
                    configureTvPlayerActionFocus()
                    if (routeTvDirectionalKey(event, preferred)) return true
                }
                return true
            }
            configureTvPlayerActionFocus()
            if (routeTvDirectionalKey(event)) return true
        }
        if (binding.playerControls.root.isVisible && binding.dragView.hasFocus()) {
            val promotesPrimary = event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER ||
                event.keyCode == android.view.KeyEvent.KEYCODE_ENTER ||
                event.keyCode == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER ||
                event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_UP ||
                event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_DOWN
            if (promotesPrimary) {
                if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    activeTvControl(binding.playerControls.playPause)?.requestFocus()
                        ?: binding.dragView.requestFocus()
                }
                return true
            }
        }
        val command = tvPlayerCommand(event.keyCode, binding.playerControls.root.isVisible)
            ?: return false
        if (event.action != android.view.KeyEvent.ACTION_DOWN) return true
        if (event.repeatCount > 0) return true
        when (command) {
            TvPlayerCommand.SeekBack -> { rewind(); showController(force = true); requestTvControlFocus(binding.playerControls.rewind) }
            TvPlayerCommand.SeekForward -> { fastForward(); showController(force = true); requestTvControlFocus(binding.playerControls.fastForward) }
            TvPlayerCommand.ShowControls -> { showController(force = true); requestTvControlFocus(binding.playerControls.playPause) }
        }
        return true
    }

    private fun activeTvControl(control: View): View? = control.takeIf {
        it.isAttachedToWindow && it.isShown && it.isEnabled && binding.playerControls.root.isElementActive(it)
    }

    private fun requestTvControlFocus(control: View) {
        lastTvFocusedControl = control
        // The controller fades in asynchronously. Requesting focus in the same
        // frame as showController() can be rejected while its root is still GONE.
        val root = binding.playerControls.root
        pendingTvFocusRequest?.let(root::removeCallbacks)
        val request = object : Runnable {
            override fun run() {
                if (pendingTvFocusRequest !== this) return
                pendingTvFocusRequest = null
                if (!isAdded || _binding == null || !root.isVisible) return
                // A newer remote navigation decision wins over this delayed
                // controller-visibility workaround.
                if (lastTvFocusedControl !== control) return
                if (root.findFocus() != null && root.findFocus() !== control) return
                if (control.isShown && control.isEnabled && binding.playerControls.root.isElementActive(control)) {
                    configureTvPlayerActionFocus()
                    control.requestFocus()
                }
            }
        }
        pendingTvFocusRequest = request
        root.postDelayed(request, 300L)
    }

    private fun hasTvFocusInside(root: ViewGroup): Boolean {
        var current = requireActivity().currentFocus
        while (current != null) {
            if (current === root) return true
            if (current.parent !is View) return false
            current = current.parent as View
        }
        return false
    }

    private fun routeTvDirectionalKey(event: android.view.KeyEvent, focusOverride: View? = null): Boolean {
        val visible: (View) -> Boolean = { view ->
            if (view.visibility == View.VISIBLE && view.isEnabled && binding.playerControls.root.isElementActive(view)) {
                TvFocusHelper.install(view)
                view.isFocusable = true
                view.isFocusableInTouchMode = false
                true
            } else {
                false
            }
        }
        val liveTimeGroup = binding.playerControls.liveTimeGroup.takeIf {
            it.isClickable && it.isFocusable && it.visibility == View.VISIBLE
        }
        val candidates = (listOf(
            binding.playerControls.rewind,
            binding.playerControls.playPause,
            binding.playerControls.fastForward,
            binding.playerControls.download,
            binding.playerControls.follow,
            binding.playerControls.sleepTimer,
            binding.playerControls.aspectRatio,
            binding.playerControls.speed,
            binding.playerControls.quality,
            binding.playerControls.menu,
            binding.playerControls.restart,
            binding.playerControls.seekLive,
            binding.playerControls.clip,
            binding.playerControls.vodGames,
            binding.playerControls.volume,
            binding.playerControls.audioCompressor,
            binding.playerControls.audioOnly,
            binding.playerControls.liveCaptions,
            binding.playerControls.subtitles,
            binding.playerControls.toggleChatInput,
            binding.playerControls.toggleChat,
            binding.playerControls.fullscreen,
        ) + listOfNotNull(liveTimeGroup)).filter(visible)
        if (candidates.isEmpty()) {
            if (event.action == android.view.KeyEvent.ACTION_DOWN) binding.dragView.requestFocus()
            return true
        }
        return TvFocusHelper.routeDirectionalFocus(
            event,
            binding.playerControls.root,
            candidates,
            focusedOverride = focusOverride ?: requireActivity().currentFocus,
            fallback = lastTvFocusedControl?.let(::activeTvControl)
                ?: candidates.firstOrNull(),
            onMoved = { lastTvFocusedControl = it },
        )
    }

    open fun startStream(url: String?) {}
    open fun startVideo(url: String?, playbackPosition: Long?, multivariantPlaylist: Boolean) {}
    open fun startClip(url: String?) {}
    open suspend fun startLiveRewind(vod: LiveRewindVod, positionMs: Long): Boolean = false
    open suspend fun returnToLivePlayback(): Boolean = false
    protected open suspend fun getLiveRewindVodId(): String? = null
    protected fun isLiveRewindActiveOrSwitching(): Boolean =
        liveRewindStateSyncPending || liveRewindSwitchJob?.isActive == true ||
            isLiveRewindSourceActiveOrSwitching(livePlaybackMode, liveRewindSwitching)

    protected fun isLiveRewindSourceOwned(): Boolean =
        isLiveRewindSourceActiveOrSwitching(livePlaybackMode, liveRewindSwitching)

    protected fun isLiveRewindRecording(): Boolean =
        livePlaybackMode is LivePlaybackMode.Rewound && !liveRewindSwitching

    protected fun isLiveRewindSourceTransitioning(): Boolean =
        liveRewindSwitchJob?.isActive == true || liveRewindSwitching || liveRewindStateSyncPending

    protected open fun onLiveRewindSourceSettled() {}

    protected fun onExplicitQualitySelection() {
        networkQualityRequest.cancel()
        if (!rewindQualityValidation.cancelIfValidating(liveRewindSwitchJob)) return
        liveRewindSwitchGeneration++
        liveRewindSwitchJob = null
        liveRewindSwitching = false
        liveRewindTransitionPositionMs = null
        val pendingSeek = liveRewindPendingTargetMs
            .takeIf { liveRewindPendingVodId == liveRewindVod?.id }
        liveRewindPendingVodId = null
        liveRewindPendingTargetMs = null
        pendingSeek?.let {
            seek(it)
            chatFragment?.updatePosition(it)
        }
        updateLiveRewindUi()
    }

    protected fun retryLiveRewindSource(
        vod: LiveRewindVod,
        positionMs: Long,
        startSource: suspend () -> Boolean,
        onFailure: () -> Unit,
        refreshReplayChat: Boolean = true,
    ) {
        startLiveRewindSwitch(
            vod = vod,
            targetMs = positionMs,
            previousPlaybackMode = livePlaybackMode,
            startSource = startSource,
            onFailure = onFailure,
            refreshReplayChat = refreshReplayChat,
        )
    }

    protected open fun onLiveRewindReturningToLive() {}

    protected fun isLiveRewindStateSyncPending(): Boolean = liveRewindStateSyncPending

    protected fun onLiveRewindPlaybackReady() {
        if (!liveRewindSwitching && livePlaybackMode is LivePlaybackMode.Rewound) {
            liveRewindTransitionPositionMs = null
            updateLiveRewindProgress()
        }
    }

    protected fun updateLiveRewindTransitionPosition(positionMs: Long) {
        liveRewindTransitionPositionMs = positionMs
        updateLiveRewindProgress()
    }

    protected fun beginLiveRewindStateSync() {
        liveRewindStateSyncPending = true
        updateLiveRewindUi()
    }

    /**
     * [markPending] is only for a (re)connect, where the rewind owner is truly
     * unknown and the live chrome must stay hidden. Routine reconciliation must
     * not blank the HUD while playback is in a known state.
     */
    protected fun applyLiveRewindServiceState(
        state: LiveRewindServiceState,
        markPending: Boolean = true,
    ): Boolean {
        val previousMode = livePlaybackMode
        val previousSwitching = liveRewindSwitching
        val previousPending = liveRewindStateSyncPending
        val previousReturning = liveRewindReturningLive
        if (liveRewindSwitchJob?.isActive == true) {
            liveRewindSwitching = true
            if (markPending) liveRewindStateSyncPending = true
            if (previousSwitching != liveRewindSwitching || previousPending != liveRewindStateSyncPending) {
                updateLiveRewindUi()
            }
            return false
        }
        if (state.active && !state.vodId.isNullOrBlank()) {
            livePlaybackMode = LivePlaybackMode.Rewound(state.vodId)
        } else if (!state.active && !state.transitioning) {
            livePlaybackMode = LivePlaybackMode.Live
        }
        liveRewindSwitching = state.transitioning
        if (state.isResolved) {
            liveRewindStateSyncPending = false
            liveRewindReturningLive = false
            if (livePlaybackMode is LivePlaybackMode.Live) pausedLivePositionMs = null
        } else if (markPending) {
            liveRewindStateSyncPending = true
        }
        if (previousMode != livePlaybackMode || previousSwitching != liveRewindSwitching ||
            previousPending != liveRewindStateSyncPending || previousReturning != liveRewindReturningLive
        ) {
            updateLiveRewindUi()
        }
        return state.isResolved
    }

    /**
     * SurfaceView can become measurable one traversal after audio-only
     * playback restores the video output. Re-run the HUD layout after that
     * traversal so fixed chrome stays on the rendered video boundary.
     */
    protected fun refreshPlayerHudLayout() {
        val root = _binding?.playerControls?.root ?: return
        root.requestLayout()
        root.post {
            if (root.isAttachedToWindow) root.requestLayout()
        }
    }

    private fun liveRewindSourceState(): LiveRewindSourceState = LiveRewindSourceState(
        mode = livePlaybackMode,
        vod = liveRewindVod,
        offline = liveRewindStreamOffline,
        frozenEdgeMs = liveRewindFrozenEdgeMs,
        committedSession = LiveRewindSession(liveRewindStreamId, liveRewindStreamCreatedAt),
        pendingSession = pendingLiveSession,
    )

    private fun commitPendingLiveSession(): LiveRewindSession? {
        val result = liveRewindSourceState().completeLiveTransition()
        val session = result.state.committedSession ?: return null
        pendingLiveSession = null
        if (result.shouldDiscoverRecordingVod) {
            liveRewindStreamId = session.id
            liveRewindStreamCreatedAt = session.createdAt
            liveRewindStreamOffline = false
            liveRewindFrozenEdgeMs = null
            liveRewindVod = null
        }
        livePlaybackMode = LivePlaybackMode.Live
        pausedLivePositionMs = null
        return session.takeIf { result.shouldDiscoverRecordingVod }
    }
    protected open fun startLiveRewindChat(positionMs: Long) {
        enterLiveRewindChat(positionMs)
    }
    open fun startOfflineVideo(url: String?, position: Long) {}
    override fun getCurrentPosition(): Long? = null
    open fun getCurrentSpeed(): Float? = null
    open fun getCurrentVolume(): Float? = null
    protected open fun isPlaybackRequested(): Boolean = true
    open fun playPause() {}
    open fun rewind() {}
    open fun fastForward() {}
    override fun seek(position: Long) {}
    open fun seekToLivePosition() {}
    protected open fun seekToLivePosition(origin: String) = seekToLivePosition()
    protected fun clearPausedLivePositionForSourceReplacement(playbackRequested: Boolean) {
        if (playbackRequested) pausedLivePositionMs = null
    }
    open fun setPlaybackSpeed(speed: Float) {}
    open fun changeVolume(volume: Float) {}
    open fun updateProgress() {}
    open fun toggleAudioCompressor() {}
    open fun setSubtitlesButton() {}
    open fun toggleSubtitles(enabled: Boolean) {}

    fun toggleLiveCaptions() {
        if (videoType != STREAM) return
        val preferences = requireContext().prefs()
        if (preferences.getBoolean(C.PLAYER_LIVE_CAPTIONS, false)) {
            preferences.edit { putBoolean(C.PLAYER_LIVE_CAPTIONS, false) }
            xtraModule.liveCaptionManager.setEnabled(false)
            return
        }

        if (preferences.liveCaptionUsesSystemEngine()) {
            // A restored or imported setting can name an engine this phone does not have.
            if (liveCaptionModelVerificationJob?.isActive == true) return
            liveCaptionModelVerificationJob = viewLifecycleOwner.lifecycleScope.launch {
                if (SystemSpeechAvailability.status() == FeatureStatus.AVAILABLE) {
                    enableLiveCaptions()
                } else {
                    openLiveCaptionSettings()
                }
            }
            return
        }

        val modelManager = xtraModule.moonshineModelManager
        when (modelManager.state.value) {
            MoonshineModelState.Ready -> enableLiveCaptions()
            MoonshineModelState.Checking,
            MoonshineModelState.Verifying,
            -> {
                if (liveCaptionModelVerificationJob?.isActive == true) return
                liveCaptionModelVerificationJob = viewLifecycleOwner.lifecycleScope.launch {
                    if (modelManager.awaitVerification() is MoonshineModelState.Ready) {
                        enableLiveCaptions()
                    } else {
                        openLiveCaptionSettings()
                    }
                }
            }
            MoonshineModelState.NotInstalled,
            is MoonshineModelState.Downloading,
            is MoonshineModelState.Error,
            -> openLiveCaptionSettings()
        }
    }

    private fun enableLiveCaptions() {
        if (!isAdded || videoType != STREAM) return
        val preferences = requireContext().prefs()
        if (preferences.getBoolean(C.PLAYER_LIVE_CAPTIONS, false)) return
        preferences.edit { putBoolean(C.PLAYER_LIVE_CAPTIONS, true) }
        xtraModule.liveCaptionManager.setEnabled(true)
    }

    fun openLiveCaptionSettings() {
        if (videoType != STREAM) return
        openCaptionSettings()
    }

    fun openCaptionSettings() {
        val intent = Intent(requireContext(), SettingsActivity::class.java).apply {
            putExtra(EXTRA_SETTINGS_SCREEN, SETTINGS_SCREEN_LIVE_CAPTIONS)
            if (videoType == STREAM) {
                putExtra(EXTRA_SETTINGS_HIGHLIGHT_PREFERENCE, C.PLAYER_LIVE_CAPTION_MODEL)
            }
        }
        (activity as? MainActivity)?.settingsResultLauncher?.launch(intent)
            ?: startActivity(intent)
    }

    protected fun openPlayerSettingsAtPreference(preferenceKey: String) {
        val intent = Intent(requireContext(), SettingsActivity::class.java).apply {
            putExtra(EXTRA_SETTINGS_SCREEN, SETTINGS_SCREEN_PLAYER)
            putExtra(EXTRA_SETTINGS_HIGHLIGHT_PREFERENCE, preferenceKey)
        }
        (activity as? MainActivity)?.settingsResultLauncher?.launch(intent)
            ?: startActivity(intent)
    }
    open fun showPlaylistTags(mediaPlaylist: Boolean) {}
    open fun changeQuality(
        selectedQuality: VideoQuality?,
        persistSavedQuality: Boolean = true,
        persistPlaybackState: Boolean = persistSavedQuality,
    ) {}
    open fun startAudioOnly() {}
    open fun startBackgroundPlayback() {}
    open fun downloadVideo() {}
    protected val clipWindow get() = parentFragment as? ChatClipDialog

    // Match ChatFragment's replay prerequisites without treating a loading timeline as unavailable.
    private val supportsChat: Boolean
        get() = clipWindow == null || with(requireArguments()) {
            !getString(KEY_VIDEO_ID).isNullOrBlank() && getInt(KEY_VIDEO_OFFSET_SECONDS, -1) >= 0
        }

    private fun closeCurrentPlayer() {
        clipWindow?.let { it.dismiss(); return }
        (activity as? MainActivity)?.closePlayer() ?: close()
    }

    open fun close() {}

    override fun onCreate(savedInstanceState: Bundle?) {
        videoType = requireArguments().getString(KEY_TYPE)
        if (videoType == OFFLINE_VIDEO) {
            enableNetworkCheck = false
        }
        super.onCreate(savedInstanceState)
        val early = pendingStreamUrl
        pendingStreamUrl = null
        val login = requireArguments().getString(KEY_CHANNEL_LOGIN)
        if (videoType == STREAM && savedInstanceState == null && login != null &&
            requireArguments().containsKey(KEY_TAP_ELAPSED_MS) && !requireArguments().getBoolean(KEY_RESTORED_PLAYBACK)
        ) {
            viewModel.prepareStreamUrl(login, early)
        } else {
            early?.request?.cancel()
        }
        if (clipWindow == null) xtraModule.liveCaptionManager.setEnabled(
            videoType == STREAM &&
                requireContext().prefs().getBoolean(C.PLAYER_LIVE_CAPTIONS, false),
        )
        if (clipWindow == null) (activity as? MainActivity)?.onPlayerEnteredPlayback(isLive = videoType == STREAM)
        isPortrait = !requireContext().isTelevision() &&
            resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        hudVisibility.bindDialogLifecycle(childFragmentManager)
        requireActivity().onBackPressedDispatcher.addCallback(this, backPressedCallback)
        WindowCompat.getInsetsController(
            requireActivity().window,
            requireActivity().window.decorView
        ).systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentPlayerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onDestroy() {
        hudVisibility.unbindDialogLifecycle()
        super.onDestroy()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        qualityLabelSingleLine = null
        super.onViewCreated(view, savedInstanceState)
        if (videoType == STREAM) viewModel.onPlayerInflated()
        // Settings open over a live player, so a changed switch has to reach the window request now.
        pipChatPreferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            when (key) {
                C.PLAYER_PIP_CHAT -> refreshPipParams()
                C.KEY_CHAT_OPENED_PORTRAIT, C.KEY_CHAT_OPENED_LANDSCAPE ->
                    applyChatOpenPreferenceChange(key)
            }
        }.also { requireContext().prefs().registerOnSharedPreferenceChangeListener(it) }
        binding.portraitShowChat.setOnClickListener {
            showController(force = true)
            showChat()
        }
        if (videoType == STREAM) {
            prepareChannelChatRules()
            viewLifecycleOwner.lifecycleScope.launch {
                repeatOnLifecycle(Lifecycle.State.STARTED) {
                    combine(viewModel.waitingForLiveStream, viewModel.streamOfflineImage) { waiting, image ->
                        waiting to image
                    }.collectLatest { (waiting, image) ->
                        if (waiting) {
                            updateKeepScreenOn()
                            binding.streamOfflineImage.isVisible = true
                            binding.bufferingIndicator.isVisible = false
                            requireContext().imageLoader.enqueue(
                                ImageRequest.Builder(requireContext())
                                    .data(image)
                                    .target(binding.streamOfflineImage)
                                    .build()
                            )
                        }
                    }
                }
            }
            viewLifecycleOwner.lifecycleScope.launch {
                repeatOnLifecycle(Lifecycle.State.STARTED) {
                    viewModel.waitingForLiveStream.collectLatest { waiting ->
                        if (!waiting) return@collectLatest
                        while (true) {
                            // Playback events are the fast path. Reconcile after reconnects,
                            // and when chat or its channel subscriptions are disabled.
                            delay(15_000L)
                            val status = viewModel.refreshLiveStatusNow(
                                requireArguments().getString(KEY_CHANNEL_ID),
                                requireArguments().getString(KEY_CHANNEL_LOGIN),
                                requireContext().prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                                TwitchApiHelper.getHelixHeaders(requireContext()),
                                TwitchApiHelper.getGQLHeaders(requireContext()),
                            )
                            if (status is FreshLiveStatus.Live && viewModel.waitingForLiveStream.value) {
                                onStreamBecameLive(null)
                            } else {
                                viewModel.loadStreamOfflineImage(
                                    requireArguments().getString(KEY_CHANNEL_ID),
                                    requireArguments().getString(KEY_CHANNEL_LOGIN),
                                )
                            }
                        }
                    }
                }
            }
        }
        binding.playerControls.interactionLock.setOnClickListener {
            setInteractionLocked(!isInteractionLocked)
        }
        binding.playerLayout.interactionUnlockView = binding.playerControls.interactionLock
        binding.playerControls.root.interactionUnlockView = binding.playerControls.interactionLock
        binding.chatLayout.boundaryTimeBar = binding.playerControls.progressBar
        binding.playerControls.timelineContent.setOnSkipMutedSegment { range ->
            val position = getCurrentPosition()
            if (position != null && range.contains(position)) seek(range.endMs)
        }
        binding.playerControls.progressBar.setActiveMutedRangeListener(
            binding.playerControls.timelineContent::setMutedSegmentSkipRange,
        )
        setInteractionLocked(isInteractionLocked, force = true)
        if (requireContext().isTelevision()) {
            controllerAutoHide = false
            binding.dragView.isFocusable = true
            binding.dragView.isFocusableInTouchMode = false
            binding.playerControls.minimize.visibility = View.GONE
            binding.playerControls.interactionLock.visibility = View.GONE
            binding.playerControls.rewind.nextFocusRightId = binding.playerControls.playPause.id
            binding.playerControls.playPause.nextFocusLeftId = binding.playerControls.rewind.id
            binding.playerControls.playPause.nextFocusRightId = binding.playerControls.fastForward.id
            binding.playerControls.fastForward.nextFocusLeftId = binding.playerControls.playPause.id
            binding.playerControls.root.post { configureTvPlayerActionFocus() }
            lastTvFocusedControl = binding.playerControls.playPause
            binding.dragView.requestFocus()
        }
        with(binding) {
            phoneChatOverlayGesture = PhoneChatOverlayGestureController(
                context = requireContext(),
                chat = chatLayout,
                parent = slidingLayout,
                dragHandle = phoneChatOverlayHandle,
                dispatchChatTouch = { event -> chatLinearLayout.dispatchTouchEvent(event) },
            )
            val ignoreCutouts = requireContext().prefs().getBoolean(C.UI_DRAW_BEHIND_CUTOUTS, false)
            val cornerPadding = requireContext().prefs().getBoolean(C.PLAYER_ROUNDED_CORNER_PADDING, false)
            ViewCompat.setOnApplyWindowInsetsListener(view) { _, windowInsets ->
                if (clipWindow != null) return@setOnApplyWindowInsetsListener WindowInsetsCompat.CONSUMED
                val keyboardWasShown = isKeyboardShown
                updateKeyboardState(windowInsets)
                val insets = if (!isPortrait && ignoreCutouts) {
                    windowInsets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
                } else {
                    windowInsets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime() or WindowInsetsCompat.Type.displayCutout())
                }
                val landscapeStreamImeBottom = if (
                    videoType == STREAM && !isPortrait && !requireContext().isTelevision() &&
                    windowInsets.isVisible(WindowInsetsCompat.Type.ime())
                ) {
                    windowInsets.getInsets(WindowInsetsCompat.Type.ime()).bottom
                } else {
                    0
                }
                // Shrink the whole landscape player area above the IME; the chat pane must not apply it again.
                if (isPortrait) {
                    slidingLayout.updatePadding(left = 0, top = insets.top, right = 0, bottom = 0)
                } else {
                    // The IME can reveal a side navigation bar over the Send button.
                    val sides = when {
                        landscapeStreamImeBottom > 0 -> insets
                        ignoreCutouts -> androidx.core.graphics.Insets.NONE
                        else -> windowInsets.getInsets(WindowInsetsCompat.Type.displayCutout())
                    }
                    var left = sides.left
                    var right = sides.right
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && cornerPadding) {
                        val rootWindowInsets = view.rootView.rootWindowInsets
                        val topLeft = rootWindowInsets.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)
                        val topRight = rootWindowInsets.getRoundedCorner(RoundedCorner.POSITION_TOP_RIGHT)
                        val bottomLeft = rootWindowInsets.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_LEFT)
                        val bottomRight = rootWindowInsets.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_RIGHT)
                        left = maxOf(left, topLeft?.radius ?: 0, bottomLeft?.radius ?: 0)
                        right = maxOf(right, topRight?.radius ?: 0, bottomRight?.radius ?: 0)
                    }
                    slidingLayout.updatePadding(left = left, top = 0, right = right, bottom = landscapeStreamImeBottom)
                }
                chatLayout.updatePadding(bottom = if (landscapeStreamImeBottom > 0) 0 else insets.bottom)
                if (
                    keyboardWasShown != isKeyboardShown && isMaximized && !isPortrait && isChatOpen &&
                    phoneChatOverlayEnabled(requireContext())
                ) {
                    slidingLayout.doOnLayout {
                        if (isAdded && _binding != null && isMaximized && !isPortrait && isChatOpen) {
                            applyPhoneChatPresentation(true)
                        }
                    }
                }
                WindowInsetsCompat.CONSUMED
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && requireActivity().packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
                viewLifecycleOwner.lifecycleScope.launch {
                    repeatOnLifecycle(Lifecycle.State.STARTED) {
                        requireActivity().trackPipAnimationHintView(playerLayout)
                    }
                }
            }
            if (isMaximized) {
                enableBackground()
            } else {
                disableBackground()
            }
            isChatOpen = shouldChatBeOpenForCurrentOrientation()
            chatWidthLandscape = requireContext().prefs().getInt(C.LANDSCAPE_CHAT_WIDTH, 0)
            resizeMode = requireContext().prefs().getInt(C.ASPECT_RATIO_LANDSCAPE, AspectRatioFrameLayout.RESIZE_MODE_FIT)
            setVideoAspectRatio(videoAspectRatio)
            initLayout()
            changePlayerMode()
            val viewConfiguration = ViewConfiguration.get(requireContext())
            val touchSlop = viewConfiguration.scaledTouchSlop
            val touchSlopRange = -touchSlop.toFloat()..touchSlop.toFloat()
            val longPressTimeout = ViewConfiguration.getLongPressTimeout()
            swipeGestureController?.release(restoreBrightness = true)
            swipeGestureController = PlayerSwipeGestureController(
                context = requireContext(),
                window = requireActivity().window,
                brightness = swipeBrightnessViewModel,
                host = playerLayout,
                getSpeed = { if (videoType == STREAM) null else getCurrentSpeed() },
                setSpeed = { setPlaybackSpeed(it) },
            )
            val moveFreely = requireContext().prefs().getBoolean(C.PLAYER_MOVE_FREELY, false)
            val chatDoubleTapEnabled = supportsChat && requireContext().prefs().getBoolean(C.PLAYER_DOUBLE_TAP, true) &&
                requireContext().prefs().isChatEnabled()
            fun liveTapSeekGestureEnabled() = !requireContext().isTelevision() &&
                isLiveRewindAvailable() &&
                !liveRewindStreamOffline &&
                !liveRewindSwitching &&
                !liveRewindReturningLive
            fun doubleTapGestureEnabled() = liveTapSeekGestureEnabled() || (chatDoubleTapEnabled && !isPortrait)
            var controlTouchActive = false
            var lockedTouchActive = false
            var lockedTouchX = 0f
            var lockedTouchY = 0f
            val controllerTapDetector = GestureDetector(
                requireContext(),
                object : GestureDetector.SimpleOnGestureListener() {
                    override fun onSingleTapUp(e: MotionEvent): Boolean {
                        return if (!doubleTapGestureEnabled()) {
                            toggleController()
                            true
                        } else {
                            false
                        }
                    }

                    override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                        return if (doubleTapGestureEnabled()) {
                            toggleController()
                            true
                        } else {
                            false
                        }
                    }

                    override fun onDoubleTap(e: MotionEvent): Boolean {
                        if (!doubleTapGestureEnabled() || !isMaximized) {
                            liveTapSeekDoubleTapState.clearCandidate()
                            return false
                        }
                        liveTapSeekDoubleTapState.recordFirstTap(liveTapSeekZoneForEvent(e), e.downTime)
                        return true
                    }

                    override fun onDoubleTapEvent(e: MotionEvent): Boolean {
                        if (!doubleTapGestureEnabled() || !isMaximized) {
                            liveTapSeekDoubleTapState.clearCandidate()
                            return false
                        }
                        when (e.actionMasked) {
                            MotionEvent.ACTION_DOWN -> {
                                liveTapSeekDoubleTapState.recordSecondTapDown(
                                    liveTapSeekZoneForEvent(e),
                                    e.downTime,
                                )
                            }
                            MotionEvent.ACTION_UP -> {
                                if (!isTap || controlTouchActive || playerControls.progressBar.isPressed ||
                                    statusBarSwipe || slidingLayout.translationY !in touchSlopRange || activePointerId == -1
                                ) {
                                    liveTapSeekDoubleTapState.rejectSecondTap()
                                } else {
                                    when (liveTapSeekDoubleTapState.acceptSecondTap()) {
                                        LiveTapSeekZone.LEFT -> handleLiveTapSeekDoubleTap(LiveTapSeekDirection.BACKWARD)
                                        LiveTapSeekZone.RIGHT -> handleLiveTapSeekDoubleTap(LiveTapSeekDirection.FORWARD)
                                        LiveTapSeekZone.CENTER -> if (chatDoubleTapEnabled && !isPortrait) {
                                            if (chatLayout.isVisible) {
                                                hideChat()
                                            } else {
                                                showChat()
                                            }
                                        }
                                        null -> Unit
                                    }
                                }
                            }
                            MotionEvent.ACTION_CANCEL -> liveTapSeekDoubleTapState.clearCandidate()
                        }
                        return true
                    }
                }
            )

            fun downAction(event: MotionEvent) {
                moveAnimation?.cancel()
                isTap = true
                tapEventTime = event.eventTime
                if (isMaximized) {
                    if (playerControls.root.isVisible) {
                        controlTouchActive = playerControls.root.dispatchTouchEvent(event)
                        if (!controlTouchActive) {
                            controllerTapDetector.onTouchEvent(event)
                        } else {
                            liveTapSeekDoubleTapState.clearCandidate()
                        }
                    } else {
                        controllerTapDetector.onTouchEvent(event)
                    }
                } else {
                    velocityTracker?.clear()
                    if (velocityTracker == null) {
                        velocityTracker = VelocityTracker.obtain()
                    }
                    velocityTracker?.addMovement(
                        MotionEvent.obtain(
                            event.downTime,
                            event.eventTime,
                            event.action,
                            slidingLayout.translationX,
                            slidingLayout.translationY,
                            event.metaState
                        )
                    )
                    startTranslationX = slidingLayout.translationX
                    startTranslationY = slidingLayout.translationY
                }
            }

            fun upAction(event: MotionEvent) {
                if (isMaximized) {
                    if (controlTouchActive) {
                        playerControls.root.dispatchTouchEvent(event)
                        controlTouchActive = false
                        return
                    }
                    if (playerControls.progressBar.isPressed) {
                        playerControls.root.dispatchTouchEvent(event)
                    } else {
                        if (slidingLayout.translationY in touchSlopRange) {
                            if (playerControls.root.isVisible) {
                                playerControls.root.dispatchTouchEvent(event)
                                controllerTapDetector.onTouchEvent(event)
                            } else {
                                controllerTapDetector.onTouchEvent(event)
                            }
                        }
                        val minimizeThreshold = slidingLayout.height / 5
                        if (slidingLayout.translationY < minimizeThreshold) {
                            moveAnimation = slidingLayout.animate().apply {
                                translationX(0f)
                                translationY(0f)
                                setDuration(250L)
                                setListener(
                                    object : AnimatorListenerAdapter() {
                                        override fun onAnimationEnd(animation: Animator) {
                                            setListener(null)
                                            if (this@Media3PlayerFragment.view != null && slidingLayout.translationY < touchSlop) {
                                                enableBackground()
                                            }
                                        }
                                    }
                                )
                                start()
                            }
                        } else {
                            minimize()
                        }
                    }
                } else {
                    velocityTracker?.computeCurrentVelocity(1000)
                    val xVelocity = velocityTracker?.xVelocity ?: 0f
                    velocityTracker?.recycle()
                    velocityTracker = null
                    when {
                        xVelocity > 1500 -> {
                            isAnimating = true
                            slidingLayout.animate().apply {
                                translationX(slidingLayout.translationX + (slidingLayout.width * slidingLayout.scaleX))
                                setDuration(250L)
                                start()
                            }
                            closeCurrentPlayer()
                        }
                        xVelocity < -1500 -> {
                            isAnimating = true
                            slidingLayout.animate().apply {
                                translationX(slidingLayout.translationX - (slidingLayout.width * slidingLayout.scaleX))
                                setDuration(250L)
                                start()
                            }
                            closeCurrentPlayer()
                        }
                        else -> {
                            if (isTap && (event.eventTime - tapEventTime) < longPressTimeout) {
                                maximize()
                            } else {
                                if (moveFreely) {
                                    val windowInsets = ViewCompat.getRootWindowInsets(requireView())
                                    val insets = windowInsets?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                                    val scaledXDiff = (slidingLayout.width * (1f - slidingLayout.scaleX)) / 2
                                    val scaledYDiff = (slidingLayout.height * (1f - slidingLayout.scaleY)) / 2
                                    val minX = 0f - scaledXDiff - ((insets?.left ?: 0) * slidingLayout.scaleX) + (insets?.left ?: 0)
                                    val minY = 0f - scaledYDiff - ((insets?.top ?: 0) * slidingLayout.scaleY) + (insets?.top ?: 0)
                                    val maxX = 0f - scaledXDiff - ((insets?.left ?: 0) * slidingLayout.scaleX) + slidingLayout.width - (playerLayout.width * slidingLayout.scaleX) - (insets?.right ?: 0)
                                    val maxY = 0f - scaledYDiff - ((insets?.top ?: 0) * slidingLayout.scaleY) + slidingLayout.height - (playerLayout.height * slidingLayout.scaleY) - (insets?.bottom ?: 0)
                                    val newX = when {
                                        slidingLayout.translationX < minX -> minX
                                        slidingLayout.translationX > maxX -> maxX
                                        else -> null
                                    }
                                    val newY = when {
                                        slidingLayout.translationY < minY -> minY
                                        slidingLayout.translationY > maxY -> maxY
                                        else -> null
                                    }
                                    if (newX != null || newY != null) {
                                        moveAnimation = slidingLayout.animate().apply {
                                            newX?.let { translationX(it) }
                                            newY?.let { translationY(it) }
                                            setDuration(250L)
                                            setListener(
                                                object : AnimatorListenerAdapter() {
                                                    override fun onAnimationEnd(animation: Animator) {
                                                        setListener(null)
                                                    }
                                                }
                                            )
                                            start()
                                        }
                                    }
                                } else {
                                    val windowInsets = ViewCompat.getRootWindowInsets(requireView())
                                    val insets = windowInsets?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                                    val keyboardInsets = windowInsets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom?.let { if (it > 0) it - (insets?.bottom ?: 0) else it } ?: 0
                                    val scaledXDiff = (slidingLayout.width * (1f - slidingLayout.scaleX)) / 2
                                    val scaledYDiff = (slidingLayout.height * (1f - slidingLayout.scaleY)) / 2
                                    val navBarHeight = requireView().rootView.findViewById<LinearLayout>(R.id.navBarContainer)?.height?.takeIf { it > 0 }?.let { it - keyboardInsets } ?: (insets?.bottom ?: 0)
                                    val newX = slidingLayout.width - (insets?.right ?: 0) - (playerLayout.width * slidingLayout.scaleX) - (TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 20F, resources.displayMetrics) * slidingLayout.scaleX)
                                    val newY = slidingLayout.height - navBarHeight - (playerLayout.height * slidingLayout.scaleY) - (TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 30F, resources.displayMetrics) * slidingLayout.scaleY)
                                    moveAnimation = slidingLayout.animate().apply {
                                        translationX(0f - scaledXDiff - ((insets?.left ?: 0) * slidingLayout.scaleX) + newX)
                                        translationY(0f - scaledYDiff - ((insets?.top ?: 0) * slidingLayout.scaleY) + newY)
                                        setDuration(250L)
                                        setListener(
                                            object : AnimatorListenerAdapter() {
                                                override fun onAnimationEnd(animation: Animator) {
                                                    setListener(null)
                                                }
                                            }
                                        )
                                        start()
                                    }
                                }
                            }
                        }
                    }
                }
            }

            fun isSwipeInPictureInPicture(): Boolean = when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> requireActivity().isInPictureInPictureMode
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.O -> !useController && isMaximized
                else -> false
            }

            fun cancelTouchForSwipe(event: MotionEvent) {
                liveTapSeekDoubleTapState.clearCandidate()
                isTap = false
                controlTouchActive = false
                val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                playerControls.root.dispatchTouchEvent(cancel)
                controllerTapDetector.onTouchEvent(cancel)
                cancel.recycle()
            }

            fun handleSwipeTouch(event: MotionEvent): Boolean {
                val swipeController = swipeGestureController ?: return false
                when (event.actionMasked) {
                    MotionEvent.ACTION_MOVE -> when (swipeController.onMove(event, touchSlop)) {
                        SwipeMoveResult.PENDING -> return true
                        SwipeMoveResult.STARTED -> {
                            cancelTouchForSwipe(event)
                            lockedTouchActive = false
                            return true
                        }
                        SwipeMoveResult.ACTIVE, SwipeMoveResult.CONSUMED -> return true
                        SwipeMoveResult.NONE, SwipeMoveResult.REJECTED -> Unit
                    }
                    MotionEvent.ACTION_POINTER_DOWN -> if (swipeController.onPointerDown()) {
                        cancelTouchForSwipe(event)
                        lockedTouchActive = false
                        return true
                    }
                    MotionEvent.ACTION_UP -> if (swipeController.onUp(event)) {
                        activePointerId = -1
                        lockedTouchActive = false
                        return true
                    }
                    MotionEvent.ACTION_CANCEL -> if (swipeController.onCancel()) {
                        cancelTouchForSwipe(event)
                        activePointerId = -1
                        lockedTouchActive = false
                        return true
                    }
                }
                if (swipeController.shouldConsumeCurrentSequence) return true
                return false
            }

            dragView.setOnTouchListener { _, event ->
                if (!isAnimating) {
                    if (handleSwipeTouch(event)) {
                        return@setOnTouchListener true
                    }
                    if (isInteractionLocked && !playerControls.root.isVisible) {
                        liveTapSeekDoubleTapState.clearCandidate()
                        when (event.actionMasked) {
                            MotionEvent.ACTION_DOWN -> {
                                lockedTouchActive = true
                                lockedTouchX = event.x
                                lockedTouchY = event.y
                                swipeGestureController?.begin(
                                    event,
                                    canHandle = isMaximized && !requireContext().isTelevision() &&
                                        !isSwipeInPictureInPicture() && (isPortrait || event.y > 100f),
                                    interactionLocked = true,
                                )
                            }
                            MotionEvent.ACTION_MOVE -> {
                                if (abs(event.x - lockedTouchX) > touchSlop ||
                                    abs(event.y - lockedTouchY) > touchSlop
                                ) {
                                    lockedTouchActive = false
                                }
                            }
                            MotionEvent.ACTION_POINTER_DOWN -> lockedTouchActive = false
                            MotionEvent.ACTION_UP -> {
                                if (lockedTouchActive) {
                                    showController()
                                    updateProgress()
                                }
                                lockedTouchActive = false
                            }
                            MotionEvent.ACTION_CANCEL -> lockedTouchActive = false
                        }
                        return@setOnTouchListener true
                    }

                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            activePointerId = event.getPointerId(0)
                            val x = event.x
                            val y = event.y
                            lastX = x * slidingLayout.scaleX
                            lastY = y * slidingLayout.scaleY
                            statusBarSwipe = !isPortrait && y <= 100
                            downAction(event)
                            swipeGestureController?.begin(
                                event,
                                canHandle = isMaximized && !requireContext().isTelevision() &&
                                    !isSwipeInPictureInPicture() && !statusBarSwipe &&
                                    !controlTouchActive && !playerControls.progressBar.isPressed,
                                interactionLocked = isInteractionLocked,
                            )
                        }
                        MotionEvent.ACTION_POINTER_DOWN -> {
                            liveTapSeekDoubleTapState.clearCandidate()
                            if (activePointerId == -1) {
                                val pointerIndex = event.actionIndex
                                val pointerId = event.getPointerId(pointerIndex)
                                val x = event.getX(pointerIndex)
                                val y = event.getY(pointerIndex)
                                if (x in 0f..playerLayout.width.toFloat() && y in 0f..playerLayout.height.toFloat()) {
                                    activePointerId = pointerId
                                    lastX = x * slidingLayout.scaleX
                                    lastY = y * slidingLayout.scaleY
                                    statusBarSwipe = !isPortrait && y <= 100
                                    downAction(event)
                                }
                            }
                        }
                        MotionEvent.ACTION_MOVE -> {
                            if (isMaximized) {
                                playerControls.root.dispatchTouchEvent(event)
                                if (controlTouchActive || playerControls.progressBar.isPressed || statusBarSwipe) {
                                    liveTapSeekDoubleTapState.clearCandidate()
                                }
                                if (!controlTouchActive && !playerControls.progressBar.isPressed && !statusBarSwipe && activePointerId != -1) {
                                    val pointerIndex = event.findPointerIndex(activePointerId)
                                    if (pointerIndex != -1) {
                                        val y = event.getY(pointerIndex)
                                        val translationY = y - lastY
                                        if (slidingLayout.translationY + translationY < 0) {
                                            slidingLayout.translationY = 0f
                                            lastY = y
                                        } else {
                                            slidingLayout.translationY += translationY
                                            lastY = y - translationY
                                        }
                                        if (slidingLayout.translationY < touchSlop) {
                                            if (!backgroundVisible) {
                                                enableBackground()
                                            }
                                        } else {
                                            if (backgroundVisible) {
                                                disableBackground()
                                            }
                                            isTap = false
                                            liveTapSeekDoubleTapState.clearCandidate()
                                        }
                                    }
                                }
                            } else {
                                if (activePointerId != -1) {
                                    val pointerIndex = event.findPointerIndex(activePointerId)
                                    if (pointerIndex != -1) {
                                        val x = event.getX(pointerIndex) * slidingLayout.scaleX
                                        val y = event.getY(pointerIndex) * slidingLayout.scaleY
                                        val translationX = x - lastX
                                        val translationY = y - lastY
                                        slidingLayout.translationX += translationX
                                        if (moveFreely) {
                                            slidingLayout.translationY += translationY
                                        }
                                        lastX = x - translationX
                                        lastY = y - translationY
                                        velocityTracker?.addMovement(
                                            MotionEvent.obtain(
                                                event.downTime,
                                                event.eventTime,
                                                event.action,
                                                slidingLayout.translationX,
                                                slidingLayout.translationY,
                                                event.metaState
                                            )
                                        )
                                        if (isTap && ((startTranslationX - slidingLayout.translationX) !in touchSlopRange || (startTranslationY - slidingLayout.translationY) !in touchSlopRange)) {
                                            isTap = false
                                        }
                                    }
                                }
                            }
                        }
                        MotionEvent.ACTION_POINTER_UP -> {
                            liveTapSeekDoubleTapState.clearCandidate()
                            val pointerIndex = event.actionIndex
                            val pointerId = event.getPointerId(pointerIndex)
                            if (pointerId == activePointerId) {
                                var newId = -1
                                for (i in 0 until event.pointerCount) {
                                    val id = event.getPointerId(i)
                                    if (id != activePointerId) {
                                        val x = event.getX(i)
                                        val y = event.getY(i)
                                        if (x in 0f..playerLayout.width.toFloat() && y in 0f..playerLayout.height.toFloat()) {
                                            newId = id
                                            lastX = x * slidingLayout.scaleX
                                            lastY = y * slidingLayout.scaleY
                                            break
                                        }
                                    }
                                }
                                if (newId == -1) {
                                    upAction(event)
                                }
                                activePointerId = newId
                            }
                        }
                        MotionEvent.ACTION_UP -> upAction(event)
                        MotionEvent.ACTION_CANCEL -> {
                            liveTapSeekDoubleTapState.clearCandidate()
                            upAction(event)
                        }
                    }
                }
                true
            }
            chatTouchView.setOnTouchListener { _, event ->
                if (phoneChatOverlayGesture?.onOverlayTouch(event) == true) {
                    return@setOnTouchListener true
                }
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        chatStatusBarSwipe = !isPortrait && event.y <= 100
                        chatLinearLayout.dispatchTouchEvent(event)
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (chatStatusBarSwipe) {
                            chatLinearLayout.dispatchTouchEvent(
                                MotionEvent.obtain(event).apply {
                                    action = MotionEvent.ACTION_CANCEL
                                }
                            )
                        } else {
                            chatLinearLayout.dispatchTouchEvent(event)
                        }
                    }
                    else -> chatLinearLayout.dispatchTouchEvent(event)
                }
                true
            }
            with(playerControls) {
                if (videoType != OFFLINE_VIDEO) {
                    val controls = playerControls
                    root.post {
                        if (_binding?.playerControls !== controls) return@post
                        val button = controls.root.inflateCastButton()
                        button.isEnabled = false
                        val setup = androidx.media3.cast.MediaRouteButtonFactory.setUpMediaRouteButton(requireContext(), button)
                        setup.addListener({
                            if (_binding?.playerControls === controls) {
                                button.isEnabled = runCatching { setup.get() }.isSuccess
                                button.visibility = if (button.isEnabled) View.VISIBLE else View.GONE
                                controls.root.requestLayout()
                            }
                        }, androidx.core.content.ContextCompat.getMainExecutor(requireContext()))
                    }
                }
                playPause.setOnClickListener {
                    showController(force = true)
                    playPause()
                }
                rewind.text = (requireContext().prefs().getString(C.PLAYER_REWIND, "10")?.toLongOrNull() ?: 10).toString()
                rewind.setOnClickListener {
                    showController(force = true)
                    rewind()
                }
                fastForward.text = (requireContext().prefs().getString(C.PLAYER_FORWARD, "10")?.toLongOrNull() ?: 10).toString()
                fastForward.setOnClickListener {
                    showController(force = true)
                    fastForward()
                }
                progressBar.addListener(
                    object : TimeBar.OnScrubListener {
                        override fun onScrubStart(timeBar: TimeBar, position: Long) {
                            cancelLiveTapSeek()
                            hudVisibility.onScrubStart()
                            binding.playerControls.root.removeCallbacks(controllerHideAction)
                            if (isLiveRewindAvailable()) {
                                liveRewindScrubPositionMs = position
                                showLiveRewindPreview(position)
                                return
                            }
                            binding.playerControls.position.text = DateUtils.formatElapsedTime(position / 1000)
                            binding.playerControls.position.contentDescription = getString(
                                R.string.player_position,
                                binding.playerControls.position.text,
                            )
                            binding.playerControls.root.removeCallbacks(controllerHideAction)
                        }

                        override fun onScrubMove(timeBar: TimeBar, position: Long) {
                            if (isLiveRewindAvailable()) {
                                liveRewindScrubPositionMs = position
                                showLiveRewindPreview(position)
                                return
                            }
                            binding.playerControls.position.text = DateUtils.formatElapsedTime(position / 1000)
                            binding.playerControls.position.contentDescription = getString(
                                R.string.player_position,
                                binding.playerControls.position.text,
                            )
                        }

                        override fun onScrubStop(timeBar: TimeBar, position: Long, canceled: Boolean) {
                            hudVisibility.onScrubStop()
                            if (isLiveRewindAvailable()) {
                                liveRewindScrubPositionMs = null
                                hideLiveRewindPreview()
                                if (!canceled) {
                                    onLiveRewindScrubFinished(position)
                                } else {
                                    updateLiveRewindProgress()
                                }
                                scheduleControllerHideAfterScrub()
                                return
                            }
                            if (!canceled) {
                                seek(position)
                            }
                            scheduleControllerHideAfterScrub()
                        }
                    }
                )
                position.text = DateUtils.formatElapsedTime(0)
                duration.text = DateUtils.formatElapsedTime(0)
                position.contentDescription = getString(R.string.player_position, position.text)
                duration.contentDescription = getString(R.string.player_duration, duration.text)
                subtitleView.setUserDefaultStyle()
                subtitleView.setUserDefaultTextSize()
                val channelLogin = requireArguments().getString(KEY_CHANNEL_LOGIN)
                val channelName = requireArguments().getString(KEY_CHANNEL_NAME)
                val displayName = if (channelLogin != null && !channelLogin.equals(channelName, true)) {
                    when (requireContext().prefs().getString(C.UI_NAME_DISPLAY, "0")) {
                        "0" -> "${channelName}(${channelLogin})"
                        "1" -> channelName
                        else -> channelLogin
                    }
                } else {
                    channelName
                }
                if (requireContext().prefs().getBoolean(C.PLAYER_CHANNEL, true)) {
                    updateChannelAvatar(requireArguments().getString(KEY_CHANNEL_IMAGE))
                    channel.visibility = View.VISIBLE
                    channel.text = displayName
                    channel.isFocusable = true
                    channel.contentDescription = getString(R.string.player_open_channel, displayName.orEmpty())
                    channel.setOnClickListener { openChannel() }
                    channelAvatar.setOnClickListener { openChannel() }
                } else {
                    updateChannelAvatar(null)
                }
                val titleText = requireArguments().getString(KEY_TITLE)
                if (!titleText.isNullOrBlank() && requireContext().prefs().getBoolean(C.PLAYER_TITLE, true)) {
                    title.visibility = View.VISIBLE
                    title.text = titleText
                }
                val gameName = requireArguments().getString(KEY_GAME_NAME)
                if (!gameName.isNullOrBlank() && requireContext().prefs().getBoolean(C.PLAYER_CATEGORY, true)) {
                    playingLabel.visibility = View.VISIBLE
                    category.visibility = View.VISIBLE
                    category.text = gameName
                    category.isFocusable = true
                    category.contentDescription = getString(R.string.player_open_category, gameName)
                    category.setOnClickListener {
                        findNavController().navigate(GamePagerFragmentDirections.actionGlobalGamePagerFragment(
                            gameId = requireArguments().getString(KEY_GAME_ID),
                            gameSlug = requireArguments().getString(KEY_GAME_SLUG),
                            gameName = gameName
                        ))
                        minimize()
                    }
                } else {
                    playingLabel.visibility = View.GONE
                    category.visibility = View.GONE
                    category.text = null
                    category.setOnClickListener(null)
                    category.isFocusable = false
                    category.contentDescription = null
                }
                // Placement controls where an eligible action is shown; it must not
                // prevent the action from being rebound when the editor saves live.
                minimize.visibility = if (requireContext().isTelevision()) View.GONE else View.VISIBLE
                minimize.setOnClickListener { minimize() }
                volume.visibility = View.VISIBLE
                volume.setOnClickListener {
                    showController(force = true)
                    showVolumeDialog()
                }
                quality.visibility = View.VISIBLE
                quality.setOnClickListener {
                    showController(force = true)
                    showQualityDialog()
                }
                audioOnly.visibility = View.VISIBLE
                audioOnly.setOnClickListener {
                    showController(force = true)
                    when (viewModel.quality?.name) {
                        AUDIO_ONLY_QUALITY -> changeQuality(
                            resolveAudioModeRestoreQuality(viewModel.previousQuality, viewModel.qualities),
                        )
                        CHAT_ONLY_QUALITY -> changeQuality(viewModel.previousQuality)
                        else -> changeQuality(viewModel.qualities?.find { it.name == AUDIO_ONLY_QUALITY })
                    }
                    changePlayerMode()
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    audioCompressor.visibility = View.VISIBLE
                    if (requireContext().prefs().getBoolean(C.PLAYER_AUDIO_COMPRESSOR, false)) {
                        audioCompressor.setImageResource(R.drawable.baseline_audio_compressor_on_24dp)
                    } else {
                        audioCompressor.setImageResource(R.drawable.baseline_audio_compressor_off_24dp)
                    }
                    audioCompressor.setOnClickListener {
                        showController(force = true)
                        toggleAudioCompressor()
                    }
                }
                menu.visibility = View.VISIBLE
                menu.setOnClickListener {
                    showController(force = true)
                    PlayerSettingsDialog.newInstance(
                        type = videoType,
                        speedText = getCurrentSpeed()?.let { speed ->
                            requireContext().prefs().getString(C.PLAYER_SPEED_LIST, "0.25\n0.5\n0.75\n1.0\n1.25\n1.5\n1.75\n2.0\n3.0\n4.0\n8.0")
                                ?.split("\n")?.find { it == speed.toString() }
                        },
                        vodGames = !viewModel.gamesList.value.isNullOrEmpty()
                    ).show(childFragmentManager, "closeOnPip")
                }
                viewersLayout.apply {
                    setOnClickListener(null)
                    isClickable = false
                    isFocusable = false
                }
                if (videoType == STREAM) {
                    viewLifecycleOwner.lifecycleScope.launch {
                        repeatOnLifecycle(Lifecycle.State.STARTED) {
                            viewModel.streamResult.collectLatest {
                                if (it != null) {
                                    reportStreamStartupStage(
                                        event = "url_result_consumed",
                                        sourceReason = pendingStreamStartReason ?: if (
                                            requireArguments().getBoolean(KEY_RESTORED_PLAYBACK)
                                        ) "restored_playback" else "card_selection",
                                    )
                                    startStream(it)
                                    viewModel.streamResult.value = null
                                }
                            }
                        }
                    }
                    viewLifecycleOwner.lifecycleScope.launch {
                        repeatOnLifecycle(Lifecycle.State.STARTED) {
                            viewModel.streamUrlResolutionFailure.collectLatest { failure ->
                                if (failure != null) {
                                    if (xtraModule.diagnosticsLogger.isEnabled) {
                                        xtraModule.diagnosticsLogger.event(
                                            category = DiagnosticsCategory.PLAYBACK,
                                            severity = DiagnosticsSeverity.WARN,
                                            transport = DiagnosticsTransport.PLAYER,
                                            operation = "stream_source",
                                            event = "url_resolution_failed",
                                            phase = DiagnosticsPhase.RESULT,
                                            code = failure.kind,
                                            fields = listOf(
                                                DiagnosticsField(DiagnosticsFieldKey.ATTEMPT, failure.attempt.toString()),
                                                DiagnosticsField(
                                                    DiagnosticsFieldKey.SOURCE_REASON,
                                                    pendingStreamStartReason ?: if (
                                                        requireArguments().getBoolean(KEY_RESTORED_PLAYBACK)
                                                    ) "restored_playback" else "card_selection",
                                                ),
                                            ),
                                        )
                                    }
                                    if (viewModel.streamUrlResolutionFailure.value == failure) {
                                        viewModel.streamUrlResolutionFailure.value = null
                                    }
                                }
                            }
                        }
                    }
                    if (!requireContext().tokenPrefs().getString(C.USERNAME, null).isNullOrBlank() &&
                        TwitchApiHelper.hasLoginToken(requireContext())
                    ) {
                        if (requireContext().prefs().isChatEnabled()) {
                            toggleChatInput.visibility = View.VISIBLE
                            toggleChatInput.setOnClickListener {
                                showController(force = true)
                                toggleChatBar()
                            }
                        }
                    }
                    viewLifecycleOwner.lifecycleScope.launch {
                        repeatOnLifecycle(Lifecycle.State.STARTED) {
                            combine(viewModel.stream, viewModel.streamStatusKnown) { stream, known ->
                                stream to known
                            }.collectLatest { (stream, statusKnown) ->
                                if (stream != null) {
                                    startStreamUptimeTicker()
                                    if (requireContext().prefs().getBoolean(C.PLAYER_CHANNEL, true)) {
                                        stream.channelImage?.takeIf { it.isNotBlank() }?.let(::updateChannelAvatar)
                                    }
                                    stream.id?.let { chatFragment?.updateStreamId(it) }
                                    if (!requireContext().prefs().isChatEnabled() ||
                                        false ||
                                        viewersText.text.isNullOrBlank()
                                    ) {
                                        updateViewerCount(stream.viewerCount)
                                    }
                                    // This is also the live analytics metadata
                                    // refresh. It must run even after the UI
                                    // already has a title/category; otherwise
                                    // a category change is never sent to the
                                    // Media3 recorder source.
                                    updateStreamInfo(
                                        title = stream.title,
                                        gameId = stream.gameId,
                                        gameSlug = stream.gameSlug,
                                        gameName = stream.gameName,
                                        thumbnail = stream.thumbnailURL?.let {
                                            TwitchApiHelper.getStreamThumbnail(it, 720, 405)
                                        },
                                        channelName = stream.channelName,
                                        channelImage = stream.channelImage,
                                    )
                                    if (isLiveRewindEnabled() &&
                                        videoType == PlaybackContract.STREAM &&
                                        liveRewindStreamCreatedAt.isNullOrBlank() &&
                                        !stream.createdAt.isNullOrBlank()
                                    ) {
                                        // The player can start before stream metadata is
                                        // loaded. Start the first recording lookup as soon as the
                                        // stream's creation time becomes available.
                                        prepareLiveRewind(stream.id, stream.createdAt)
                                        return@collectLatest
                                    }
                                    if (isLiveRewindEnabled() &&
                                        videoType == PlaybackContract.STREAM &&
                                        hasLiveStreamSessionChanged(
                                            oldId = liveRewindStreamId,
                                            oldCreatedAt = liveRewindStreamCreatedAt,
                                            newId = stream.id,
                                            newCreatedAt = stream.createdAt,
                                        ) && pendingLiveSession != LiveRewindSession(stream.id, stream.createdAt)
                                    ) {
                                        onLiveStreamSessionChanged(stream.id, stream.createdAt)
                                        return@collectLatest
                                    }
                                    if (isLiveRewindAvailable()) {
                                        updateLiveRewindProgress()
                                    }
                                } else if (statusKnown) {
                                    onConfirmedStreamOffline()
                                    if (shouldMarkLiveStreamOffline(
                                        statusKnown,
                                        liveRewindStreamWasLive || streamUptimeWasLive,
                                        false,
                                    )) {
                                        onLiveStreamWentOffline()
                                    }
                                }
                            }
                        }
                    }
                    restart.visibility = View.VISIBLE
                    restart.setOnClickListener {
                        showController(force = true)
                        restartPlayer("hud_restart")
                    }
                    seekLive.visibility = View.VISIBLE
                    seekLive.setOnClickListener {
                        showController(force = true)
                        seekToCurrentLiveEdge()
                    }
                    viewersLayout.apply {
                        isClickable = true
                        isFocusable = true
                        setOnClickListener {
                            showController(force = true)
                            openViewerList()
                        }
                    }
                    root.setLiveHud(true)
                    val showLiveTransport = shouldShowLiveSkipButtons()
                    rewind.visibility = if (showLiveTransport) View.VISIBLE else View.GONE
                    fastForward.visibility = if (showLiveTransport) View.VISIBLE else View.GONE
                    position.visibility = View.GONE
                    progressBar.visibility = View.GONE
                    duration.visibility = View.GONE
                    updateStreamInfo(
                        title = requireArguments().getString(KEY_TITLE),
                        gameId = requireArguments().getString(KEY_GAME_ID),
                        gameSlug = requireArguments().getString(KEY_GAME_SLUG),
                        gameName = requireArguments().getString(KEY_GAME_NAME),
                        thumbnail = requireArguments().getString(KEY_THUMBNAIL),
                        channelName = requireArguments().getString(KEY_CHANNEL_NAME),
                        channelImage = requireArguments().getString(KEY_CHANNEL_IMAGE),
                    )
                    updateViewerCount(requireArguments().getInt(KEY_VIEWER_COUNT).takeIf { it != -1 })
                    startStreamUptimeTicker()
                } else {
                    val showFiniteTimeline = videoType == VIDEO || videoType == CLIP || videoType == OFFLINE_VIDEO
                    progressBar.visibility = if (showFiniteTimeline) View.VISIBLE else View.GONE
                    position.visibility = View.GONE
                    duration.visibility = View.GONE
                    speed.visibility = View.VISIBLE
                    speed.setOnClickListener {
                        showController(force = true)
                        showSpeedDialog()
                    }
                }
                if (videoType == VIDEO) {
                    viewModel.loadMutedSegments(
                        requireArguments().getString(KEY_VIDEO_ID),
                        requireContext().prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                    )
                    viewLifecycleOwner.lifecycleScope.launch {
                        repeatOnLifecycle(Lifecycle.State.STARTED) {
                            viewModel.mutedSegments.collectLatest { segments ->
                                binding.playerControls.progressBar.setMutedSegments(segments.orEmpty())
                            }
                        }
                    }
                    viewLifecycleOwner.lifecycleScope.launch {
                        repeatOnLifecycle(Lifecycle.State.STARTED) {
                            val requests = viewModel.vodRequests
                            requests.result.collectLatest { response ->
                                if (response == null || !requests.result.compareAndSet(response, null)) return@collectLatest
                                val request = response.request
                                if (!requests.accepts(request)) return@collectLatest
                                val position = request.position
                                response.result.onSuccess { (url, qualities) ->
                                    if (requests.usingPreview) {
                                        viewModel.quality = requests.masterStarted(viewModel.quality)
                                        viewModel.qualities = null
                                        viewModel.updateQualities = true
                                    }
                                    viewModel.backupQualities = qualities
                                    viewModel.pendingVodStartupPositionMs = position ?: 0L
                                    viewModel.playbackPosition = position
                                    startVideo(url, position, true)
                                }.onFailure {
                                    val message = if (hasValidatedInternet()) R.string.player_error else R.string.connection_error
                                    showPlayerError(message) {
                                        if (requests.accepts(request)) playVideo(position, requests.retryGuard(request))
                                    }
                                }
                            }
                        }
                    }
                    viewLifecycleOwner.lifecycleScope.launch {
                        repeatOnLifecycle(Lifecycle.State.STARTED) {
                            viewModel.savedPosition.collectLatest {
                                if (it != null) {
                                    playVideo(it)
                                    viewModel.savedPosition.value = null
                                }
                            }
                        }
                    }
                    if (requireContext().prefs().getBoolean(C.PLAYER_MENU_BOOKMARK, true)) {
                        viewLifecycleOwner.lifecycleScope.launch {
                            repeatOnLifecycle(Lifecycle.State.STARTED) {
                                viewModel.isBookmarked.collectLatest {
                                    if (it != null) {
                                        (childFragmentManager.findFragmentByTag("closeOnPip") as? PlayerSettingsDialog?)?.setBookmarkText(it)
                                        viewModel.isBookmarked.value = null
                                    }
                                }
                            }
                        }
                    }
                    if (!requireArguments().getString(KEY_VIDEO_ID).isNullOrBlank() && (requireContext().prefs().getBoolean(C.PLAYER_GAMES_BUTTON, true) || requireContext().prefs().getBoolean(C.PLAYER_MENU_GAMES, false))) {
                        viewLifecycleOwner.lifecycleScope.launch {
                            repeatOnLifecycle(Lifecycle.State.STARTED) {
                                viewModel.gamesList.collectLatest { list ->
                                    if (!list.isNullOrEmpty()) {
                                        if (requireContext().prefs().getBoolean(C.PLAYER_GAMES_BUTTON, true)) {
                                            vodGames.visibility = View.VISIBLE
                                            vodGames.setOnClickListener {
                                                showController(force = true)
                                                showVodGames()
                                            }
                                        } else {
                                            vodGames.setOnClickListener(null)
                                            vodGames.visibility = View.GONE
                                        }
                                        (childFragmentManager.findFragmentByTag("closeOnPip") as? PlayerSettingsDialog?)?.setVodGames()
                                    } else {
                                        vodGames.setOnClickListener(null)
                                        vodGames.visibility = View.GONE
                                    }
                                }
                            }
                        }
                    }
                }
                if (videoType == CLIP) {
                    viewLifecycleOwner.lifecycleScope.launch {
                        repeatOnLifecycle(Lifecycle.State.STARTED) {
                            viewModel.clipUrls.collectLatest { list ->
                                if (list != null) {
                                    val supportedCodecs = requireContext().prefs().getString(C.TOKEN_SUPPORTED_CODECS, "av1,h265,h264")?.split(',') ?: emptyList()
                                    val filtered = list.filterNot {
                                        it.codecs?.substringBefore('.').let { codec ->
                                            (codec == "av01" && !supportedCodecs.contains("av1")) || ((codec == "hev1" || codec == "hvc1") && !supportedCodecs.contains("h265"))
                                        }
                                    }
                                    val qualities = filtered
                                        .sortedByDescending {
                                            it.bitrate
                                        }
                                        .sortedByDescending {
                                            it.name?.substringAfter("p", "")?.takeWhile { it.isDigit() }?.toIntOrNull()
                                        }
                                        .sortedByDescending {
                                            it.name?.substringBefore("p", "")?.takeWhile { it.isDigit() }?.toIntOrNull()
                                        }
                                        .toMutableList().apply {
                                            add(VideoQuality(AUDIO_ONLY_QUALITY))
                                        }
                                    viewModel.qualities = qualities
                                    viewModel.updateQualities = false
                                    val restoredQuality = restorePlaybackQuality(qualities)
                                    val currentPlayer = restoredPlaybackController
                                    val attachingExistingPlayback = requireArguments()
                                        .getBoolean(KEY_RESTORED_PLAYBACK) &&
                                        currentPlayer?.currentMediaItem != null
                                    if (attachingExistingPlayback) {
                                        val isAudioOnly = androidx.media3.common.C.TRACK_TYPE_VIDEO in
                                            currentPlayer.trackSelectionParameters.disabledTrackTypes
                                        val currentUri = currentPlayer.currentMediaItem
                                            ?.localConfiguration?.uri?.toString()
                                        viewModel.quality = if (isAudioOnly) {
                                            qualities.find { it.name == AUDIO_ONLY_QUALITY }
                                        } else {
                                            currentUri?.let { uri -> qualities.find { it.url == uri } }
                                                ?: restoredQuality
                                        } ?: qualities.firstOrNull()
                                        viewModel.restoredQualityBootstrapConsumed = true
                                    } else {
                                        setDefaultQuality()
                                    }
                                    changePlayerMode()
                                    val url = viewModel.quality?.url ?: viewModel.qualities?.firstOrNull()?.url
                                    if (url != null && !attachingExistingPlayback) {
                                        startClip(url)
                                    }
                                    setQualityText()
                                    viewModel.clipUrls.value = null
                                }
                            }
                        }
                    }
                    val videoId = requireArguments().getString(KEY_VIDEO_ID)
                    if (!videoId.isNullOrBlank()) {
                        binding.watchVideo.visibility = View.VISIBLE
                        clipWindow?.bindVideoAction(binding.watchVideo, isPortrait && supportsChat)
                        binding.watchVideo.setOnClickListener {
                            viewLifecycleOwner.lifecycleScope.launch {
                                val offset = requireArguments().getInt(KEY_VIDEO_OFFSET_SECONDS).takeIf { it != -1 }?.let {
                                    (it * 1000) + (getCurrentPosition() ?: 0)
                                } ?: 0
                                if (requireContext().prefs().getBoolean(C.PLAYER_USE_VIDEO_POSITIONS, true)) {
                                    videoId.toLongOrNull()?.let { id ->
                                        viewModel.savePosition(id, offset)
                                    }
                                }
                                (requireActivity() as MainActivity).startVideo(
                                    Video(
                                        id = videoId,
                                        channelId = requireArguments().getString(KEY_CHANNEL_ID),
                                        channelLogin = requireArguments().getString(KEY_CHANNEL_LOGIN),
                                        channelName = requireArguments().getString(KEY_CHANNEL_NAME),
                                        channelImageURL = requireArguments().getString(KEY_PROFILE_IMAGE_URL),
                                        createdAt = requireArguments().getString(KEY_VIDEO_CREATED_AT),
                                        animatedPreviewURL = requireArguments().getString(KEY_VIDEO_ANIMATED_PREVIEW),
                                    ),
                                    offset,
                                    true
                                )
                            }
                        }
                    }
                } else {
                    sleepTimer.visibility = View.VISIBLE
                    sleepTimer.setOnClickListener {
                        showController(force = true)
                        showSleepTimerDialog()
                    }
                }
                if (videoType == OFFLINE_VIDEO) {
                    viewLifecycleOwner.lifecycleScope.launch {
                        repeatOnLifecycle(Lifecycle.State.STARTED) {
                            viewModel.savedOfflineVideoPosition.collectLatest {
                                if (it != null) {
                                    val url = requireArguments().getString(KEY_URL)
                                    viewModel.qualities = listOf(
                                        VideoQuality(SOURCE_QUALITY, url = url),
                                        VideoQuality(AUDIO_ONLY_QUALITY),
                                    )
                                    setDefaultQuality()
                                    changePlayerMode()
                                    startOfflineVideo(url, it)
                                    viewModel.savedOfflineVideoPosition.value = null
                                }
                            }
                        }
                    }
                } else {
                    quality.isEnabled = false
                    setQualityButtonColor(Color.GRAY)
                    download.isEnabled = false
                    download.setColorFilter(Color.GRAY)
                    audioOnly.isEnabled = false
                    audioOnly.setColorFilter(Color.GRAY)
                    viewLifecycleOwner.lifecycleScope.launch {
                        repeatOnLifecycle(Lifecycle.State.STARTED) {
                            viewModel.loaded.collectLatest {
                                if (it) {
                                    quality.isEnabled = true
                                    setQualityButtonColor(Color.WHITE)
                                    download.isEnabled = true
                                    download.setColorFilter(Color.WHITE)
                                    audioOnly.isEnabled = true
                                    audioOnly.setColorFilter(Color.WHITE)
                                    setQualityText()
                                }
                            }
                        }
                    }
                    download.visibility = View.VISIBLE
                    download.setOnClickListener {
                        showController(force = true)
                        showDownloadDialog()
                    }
                    val setting = requireContext().prefs().getString(C.UI_FOLLOW_BUTTON, "0")?.toIntOrNull() ?: 0
                    if (setting == 0 || setting == 1) {
                        follow.visibility = View.VISIBLE
                        follow.setOnClickListener {
                            showController(force = true)
                            viewModel.isFollowing.value?.let {
                                if (it) {
                                    requireContext().getAlertDialogBuilder()
                                        .setMessage(getString(R.string.unfollow_channel, displayName))
                                        .setNegativeButton(getString(R.string.no), null)
                                        .setPositiveButton(getString(R.string.yes)) { _, _ ->
                                            viewModel.deleteFollowChannel(
                                                requireContext().tokenPrefs().getString(C.USER_ID, null),
                                                requireArguments().getString(KEY_CHANNEL_ID),
                                                setting,
                                                requireContext().prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                                                TwitchApiHelper.getGQLHeaders(requireContext(), true),
                                            )
                                        }
                                        .show()
                                } else {
                                    viewModel.saveFollowChannel(
                                        requireContext().tokenPrefs().getString(C.USER_ID, null),
                                        requireArguments().getString(KEY_CHANNEL_ID),
                                        requireArguments().getString(KEY_CHANNEL_LOGIN),
                                        requireArguments().getString(KEY_CHANNEL_NAME),
                                        setting,
                                        requireContext().prefs().getBoolean(C.LIVE_NOTIFICATIONS_ENABLED, false),
                                        !requireContext().prefs().getBoolean(C.UI_ACTIVATE_NOTIFICATIONS_WHEN_FOLLOWING, true),
                                        requireArguments().getString(KEY_STARTED_AT),
                                        requireContext().prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                                        TwitchApiHelper.getGQLHeaders(requireContext(), true),
                                    )
                                }
                            }
                        }
                        viewLifecycleOwner.lifecycleScope.launch {
                            repeatOnLifecycle(Lifecycle.State.STARTED) {
                                viewModel.authenticationRequired.collect {
                                    requestTwitchReauthorization()
                                }
                            }
                        }
                        viewLifecycleOwner.lifecycleScope.launch {
                            repeatOnLifecycle(Lifecycle.State.STARTED) {
                                viewModel.isFollowing.collectLatest {
                                    if (it != null) {
                                        if (it) {
                                            follow.setImageResource(R.drawable.baseline_favorite_black_24)
                                            follow.contentDescription = getString(R.string.player_unfollow)
                                        } else {
                                            follow.setImageResource(R.drawable.baseline_favorite_border_black_24)
                                            follow.contentDescription = getString(R.string.player_follow)
                                        }
                                    }
                                }
                            }
                        }
                        viewLifecycleOwner.lifecycleScope.launch {
                            repeatOnLifecycle(Lifecycle.State.STARTED) {
                                viewModel.follow.collectLatest { pair ->
                                    if (pair != null) {
                                        val following = pair.first
                                        val errorMessage = pair.second
                                        if (!errorMessage.isNullOrBlank()) {
                                            Toast.makeText(requireContext(), errorMessage, Toast.LENGTH_SHORT).show()
                                        } else {
                                            if (following) {
                                                Toast.makeText(requireContext(), getString(R.string.now_following, displayName), Toast.LENGTH_SHORT).show()
                                            } else {
                                                Toast.makeText(requireContext(), getString(R.string.unfollowed, displayName), Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                        viewModel.follow.value = null
                                    }
                                }
                            }
                        }
                    }
                }
            }
            val currentChatFragment = (childFragmentManager.findFragmentById(R.id.chatFragmentContainer) as? ChatFragment)
            if (currentChatFragment != null) {
                chatFragment = currentChatFragment
            } else {
                val fragment = when (videoType) {
                    STREAM -> ChatFragment.newInstance(
                        requireArguments().getString(KEY_CHANNEL_ID),
                        requireArguments().getString(KEY_CHANNEL_LOGIN),
                        requireArguments().getString(KEY_CHANNEL_NAME),
                        requireArguments().getString(KEY_STREAM_ID)
                    )
                    VIDEO -> ChatFragment.newInstance(
                        requireArguments().getString(KEY_CHANNEL_ID),
                        requireArguments().getString(KEY_CHANNEL_LOGIN),
                        requireArguments().getString(KEY_VIDEO_ID),
                        requireArguments().getString(KEY_CREATED_AT),
                        0,
                    )
                    CLIP -> if (!supportsChat) null else ChatFragment.newInstance(
                        requireArguments().getString(KEY_CHANNEL_ID),
                        requireArguments().getString(KEY_CHANNEL_LOGIN),
                        requireArguments().getString(KEY_VIDEO_ID),
                        requireArguments().getString(KEY_VIDEO_CREATED_AT),
                        requireArguments().getInt(KEY_VIDEO_OFFSET_SECONDS).takeIf { it != -1 },
                    )
                    OFFLINE_VIDEO -> ChatFragment.newLocalInstance(
                        requireArguments().getString(KEY_CHANNEL_ID),
                        requireArguments().getString(KEY_CHANNEL_LOGIN),
                        requireArguments().getString(KEY_VIDEO_CREATED_AT) ?: requireArguments().getString(KEY_CREATED_AT)?.takeIf { requireArguments().getString(KEY_CLIP_ID) == null },
                        requireArguments().getString(KEY_CHAT_URL),
                    )
                    else -> null
                }
                if (fragment != null) {
                    if (videoType == STREAM && savedInstanceState == null && !requireArguments().getBoolean(KEY_RESTORED_PLAYBACK)) {
                        fragment.streamTapMs = arguments?.getLong(KEY_TAP_ELAPSED_MS, -1L) ?: -1L
                    }
                    childFragmentManager.beginTransaction().replace(R.id.chatFragmentContainer, fragment).commit()
                }
                chatFragment = fragment
            }
            applyChatOverlayBackgroundOpacity(isChatOpen)
            refreshPlayerControls()
            updatePortraitShowChatButton()
            hideTvSecondaryActions()
            refreshHudLayout()
            dismissPlayer.setOnClickListener {
                closeCurrentPlayer()
            }
        }
    }

    private fun refreshPlayerControls() {
        if (!viewModel.gamesList.value.isNullOrEmpty()) {
            binding.playerControls.vodGames.setOnClickListener {
                showController(force = true)
                showVodGames()
            }
        } else {
            binding.playerControls.vodGames.setOnClickListener(null)
            binding.playerControls.vodGames.visibility = View.GONE
        }
        binding.playerControls.root.refreshAvailability()
    }

    private fun initLayout() {
        syncDismissButton()
        with(binding) {
            if (isPortrait) {
                requireActivity().window.decorView.setOnSystemUiVisibilityChangeListener(null)
                showStatusBar()
                phoneChatOverlayGesture?.setActive(false)
                resetPhoneChatOverlayPresentation(chatLayout, phoneChatOverlayHandle)
                resetPhoneChatOverlayLayout(
                    chatLayout,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Gravity.BOTTOM,
                )
                playerLayout.isPortrait = true
                chatLayout.isPortrait = true
                playerLayout.updateLayoutParams<FrameLayout.LayoutParams> {
                    width = ViewGroup.LayoutParams.MATCH_PARENT
                    height = ViewGroup.LayoutParams.MATCH_PARENT
                    marginEnd = 0
                }
                if (isMaximized) {
                    setChatLayoutVisibility(if (isChatOpen) View.VISIBLE else View.GONE)
                } else {
                    setChatLayoutVisibility(View.GONE)
                    val (minimizedScaleX, minimizedScaleY) = getScaleValues()
                    slidingLayout.scaleX = minimizedScaleX
                    slidingLayout.scaleY = minimizedScaleY
                    slidingLayout.doOnPreDraw {
                        val (minimizedScaleX, minimizedScaleY) = getScaleValues()
                        val windowInsets = ViewCompat.getRootWindowInsets(requireView())
                        val insets = windowInsets?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                        val keyboardInsets = windowInsets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom?.let { if (it > 0) it - (insets?.bottom ?: 0) else it } ?: 0
                        val playerHeight = (slidingLayout.width / (16f / 9f)).toInt()
                        val scaledXDiff = (slidingLayout.width * (1f - minimizedScaleX)) / 2
                        val scaledYDiff = (slidingLayout.height * (1f - minimizedScaleY)) / 2
                        val navBarHeight = requireView().rootView.findViewById<LinearLayout>(R.id.navBarContainer)?.height?.takeIf { it > 0 }?.let { it - keyboardInsets } ?: (insets?.bottom ?: 0)
                        val newX = slidingLayout.width - (insets?.right ?: 0) - (slidingLayout.width * minimizedScaleX) - (TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 20F, resources.displayMetrics) * minimizedScaleX)
                        val newY = slidingLayout.height - navBarHeight - (playerHeight * minimizedScaleY) - (TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 30F, resources.displayMetrics) * minimizedScaleY)
                        slidingLayout.translationX = 0f - scaledXDiff - ((insets?.left ?: 0) * minimizedScaleX) + newX
                        slidingLayout.translationY = 0f - scaledYDiff - ((insets?.top ?: 0) * minimizedScaleY) + newY
                        applyMinimizedDismissButtonTransform()
                    }
                }
                aspectRatioFrameLayout.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                with(playerControls) {
                    if (requireContext().prefs().getBoolean(C.PLAYER_FULLSCREEN, true)) {
                        fullscreen.visibility = View.VISIBLE
                        fullscreen.setImageResource(R.drawable.ic_hud_fullscreen)
                        fullscreen.contentDescription = getString(R.string.player_enter_fullscreen)
                        fullscreen.setOnClickListener {
                            showController(force = true)
                            requireActivity().requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                        }
                    } else {
                        fullscreen.setOnClickListener(null)
                        fullscreen.visibility = View.GONE
                    }
                    aspectRatio.visibility = View.GONE
                    aspectRatio.setOnClickListener(null)
                    if (supportsChat && requireContext().prefs().getBoolean(C.PLAYER_CHAT_TOGGLE, true) &&
                        requireContext().prefs().isChatEnabled()
                    ) {
                        toggleChat.visibility = View.VISIBLE
                        if (isChatOpen) {
                            toggleChat.setImageResource(R.drawable.ic_hud_chat_off)
                            toggleChat.contentDescription = getString(R.string.player_hide_chat)
                            toggleChat.setOnClickListener {
                                showController(force = true)
                                hideChat()
                            }
                        } else {
                            toggleChat.setImageResource(R.drawable.ic_hud_chat)
                            toggleChat.contentDescription = getString(R.string.player_show_chat)
                            toggleChat.setOnClickListener {
                                showController(force = true)
                                showChat()
                            }
                        }
                    } else {
                        toggleChat.setOnClickListener(null)
                        toggleChat.visibility = View.GONE
                    }
                }
            } else {
                requireActivity().window.decorView.setOnSystemUiVisibilityChangeListener {
                    if (!isKeyboardShown && isMaximized && activity != null) {
                        hideStatusBar()
                    }
                }
                if (isMaximized) {
                    hideStatusBar()
                    val phoneOverlay = phoneChatOverlayEnabled(requireContext())
                    val chatWidth = if (isChatOpen && !phoneOverlay) landscapeChatWidthForCurrentState() else 0
                    playerLayout.updateLayoutParams<FrameLayout.LayoutParams> {
                        width = ViewGroup.LayoutParams.MATCH_PARENT
                        height = ViewGroup.LayoutParams.MATCH_PARENT
                        marginEnd = if (phoneOverlay) 0 else chatWidth
                    }
                    chatLayout.updateLayoutParams<FrameLayout.LayoutParams> {
                        width = if (phoneOverlay) ViewGroup.LayoutParams.MATCH_PARENT else chatWidth
                        height = ViewGroup.LayoutParams.MATCH_PARENT
                        gravity = if (phoneOverlay) Gravity.TOP or Gravity.START else Gravity.END
                        leftMargin = 0
                        topMargin = 0
                        rightMargin = 0
                        bottomMargin = 0
                    }
                    if (!phoneOverlay) {
                        slidingLayout.doOnLayout {
                            if (!phoneChatOverlayEnabled(requireContext()) && !isPortrait && isMaximized && isChatOpen) {
                                val effectiveChatWidth = landscapeChatWidthForCurrentState()
                                playerLayout.updateLayoutParams<FrameLayout.LayoutParams> {
                                    marginEnd = effectiveChatWidth
                                }
                                chatLayout.updateLayoutParams<FrameLayout.LayoutParams> {
                                    width = effectiveChatWidth
                                    leftMargin = 0
                                    topMargin = 0
                                    rightMargin = 0
                                    bottomMargin = 0
                                }
                            }
                        }
                    }
                    if (isChatOpen) {
                        setChatLayoutVisibility(View.VISIBLE)
                        if (requireView().findViewById<Button>(R.id.btnDown)?.isVisible == false) {
                            requireView().findViewById<RecyclerView>(R.id.recyclerView)?.let { recyclerView ->
                                recyclerView.adapter?.itemCount?.let { recyclerView.scrollToPosition(it - 1) }
                            }
                        }
                    } else {
                        setChatLayoutVisibility(View.GONE)
                    }
                } else {
                    showStatusBar()
                    playerLayout.updateLayoutParams<FrameLayout.LayoutParams> {
                        width = ViewGroup.LayoutParams.MATCH_PARENT
                        height = ViewGroup.LayoutParams.MATCH_PARENT
                        marginEnd = 0
                    }
                    chatLayout.updateLayoutParams<FrameLayout.LayoutParams> {
                        width = chatWidthLandscape
                        height = ViewGroup.LayoutParams.MATCH_PARENT
                        gravity = Gravity.END
                        leftMargin = 0
                        topMargin = 0
                        rightMargin = 0
                        bottomMargin = 0
                    }
                    setChatLayoutVisibility(View.GONE)
                    val (minimizedScaleX, minimizedScaleY) = getScaleValues()
                    slidingLayout.scaleX = minimizedScaleX
                    slidingLayout.scaleY = minimizedScaleY
                    slidingLayout.doOnPreDraw {
                        val (minimizedScaleX, minimizedScaleY) = getScaleValues()
                        val windowInsets = ViewCompat.getRootWindowInsets(requireView())
                        val insets = windowInsets?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                        val keyboardInsets = windowInsets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom?.let { if (it > 0) it - (insets?.bottom ?: 0) else it } ?: 0
                        val playerWidth = slidingLayout.width - getHorizontalInsets(windowInsets)
                        val scaledXDiff = (slidingLayout.width * (1f - minimizedScaleX)) / 2
                        val scaledYDiff = (slidingLayout.height * (1f - minimizedScaleY)) / 2
                        val navBarHeight = requireView().rootView.findViewById<LinearLayout>(R.id.navBarContainer)?.height?.takeIf { it > 0 }?.let { it - keyboardInsets } ?: (insets?.bottom ?: 0)
                        val newX = slidingLayout.width - (insets?.right ?: 0) - (playerWidth * minimizedScaleX) - (TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 20F, resources.displayMetrics) * minimizedScaleX)
                        val newY = slidingLayout.height - navBarHeight - (slidingLayout.height * minimizedScaleY) - (TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 30F, resources.displayMetrics) * minimizedScaleY)
                        slidingLayout.translationX = 0f - scaledXDiff - ((insets?.left ?: 0) * minimizedScaleX) + newX
                        slidingLayout.translationY = 0f - scaledYDiff - ((insets?.top ?: 0) * minimizedScaleY) + newY
                        applyMinimizedDismissButtonTransform()
                    }
                }
                aspectRatioFrameLayout.resizeMode = resizeMode
                playerLayout.isPortrait = false
                chatLayout.isPortrait = false
                with(playerControls) {
                    if (requireContext().prefs().getBoolean(C.PLAYER_FULLSCREEN, true)) {
                        fullscreen.visibility = View.VISIBLE
                        fullscreen.setImageResource(R.drawable.ic_hud_fullscreen_exit)
                        fullscreen.contentDescription = getString(R.string.player_exit_fullscreen)
                        fullscreen.setOnClickListener {
                            showController(force = true)
                            requireActivity().requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                            requireActivity().applyAppOrientation()
                        }
                    } else {
                        fullscreen.setOnClickListener(null)
                        fullscreen.visibility = View.GONE
                    }
                    if (requireContext().prefs().getBoolean(C.PLAYER_ASPECT, true)) {
                        aspectRatio.visibility = View.VISIBLE
                        aspectRatio.setOnClickListener {
                            showController(force = true)
                            setResizeMode()
                        }
                    } else {
                        aspectRatio.setOnClickListener(null)
                        aspectRatio.visibility = View.GONE
                    }
                    if (supportsChat && requireContext().prefs().getBoolean(C.PLAYER_CHAT_TOGGLE, true) && requireContext().prefs().isChatEnabled()) {
                        toggleChat.visibility = View.VISIBLE
                        if (isChatOpen) {
                            toggleChat.setImageResource(R.drawable.ic_hud_chat_off)
                            toggleChat.contentDescription = getString(R.string.player_hide_chat)
                            toggleChat.setOnClickListener {
                                showController(force = true)
                                hideChat()
                            }
                        } else {
                            toggleChat.setImageResource(R.drawable.ic_hud_chat)
                            toggleChat.contentDescription = getString(R.string.player_show_chat)
                            toggleChat.setOnClickListener {
                                showController(force = true)
                                showChat()
                            }
                        }
                    } else {
                        toggleChat.setOnClickListener(null)
                        toggleChat.visibility = View.GONE
                    }
                }
            }
            if (requireContext().isTelevision() && !isPortrait) {
                applyTvChatPresentationForCurrentState(isChatOpen)
            } else if (!isPortrait) {
                applyPhoneChatPresentation(isChatOpen)
            }
        }
    }

    private fun configureTvPlayerActionFocus() {
        hideTvSecondaryActions()
        val visible: (View) -> Boolean = { view ->
            if (view.visibility == View.VISIBLE && view.isEnabled && binding.playerControls.root.isElementActive(view)) {
                TvFocusHelper.install(view)
                view.isFocusable = true
                view.isFocusableInTouchMode = false
                true
            } else {
                false
            }
        }
        val liveTimeGroup = binding.playerControls.liveTimeGroup.takeIf {
            it.isClickable && it.isFocusable && it.visibility == View.VISIBLE
        }
        val candidates = (listOf(
            binding.playerControls.rewind,
            binding.playerControls.playPause,
            binding.playerControls.fastForward,
            binding.playerControls.download,
            binding.playerControls.follow,
            binding.playerControls.sleepTimer,
            binding.playerControls.aspectRatio,
            binding.playerControls.speed,
            binding.playerControls.quality,
            binding.playerControls.menu,
            binding.playerControls.restart,
            binding.playerControls.seekLive,
            binding.playerControls.clip,
            binding.playerControls.vodGames,
            binding.playerControls.volume,
            binding.playerControls.audioCompressor,
            binding.playerControls.audioOnly,
            binding.playerControls.liveCaptions,
            binding.playerControls.subtitles,
            binding.playerControls.toggleChatInput,
            binding.playerControls.toggleChat,
            binding.playerControls.fullscreen,
        ) + listOfNotNull(liveTimeGroup)).filter(visible)
        TvFocusHelper.linkVisualFocus(binding.playerControls.root, candidates)
    }

    private fun refreshHudLayout() {
        val hud = binding.playerControls.root
        val orientation = if (isPortrait) HudOrientation.PORTRAIT else HudOrientation.LANDSCAPE
        // Re-applying the same orientation reloads the stored profile and forces
        // a full HUD relayout, which flickers when called per rewind transition.
        if (hud.hudOrientation() != orientation) {
            hud.setHudOrientation(orientation)
            hud.refreshAvailability()
        } else {
            hud.refreshAvailabilityIfChanged()
        }
    }

    fun canShowHudActionInOverflow(id: HudElementId): Boolean =
        binding.playerControls.root.canShowInOverflow(id)

    fun hudActionContentDescription(id: HudElementId): CharSequence? =
        binding.playerControls.root.actionContentDescription(id)

    fun isHudActionEnabled(id: HudElementId): Boolean =
        binding.playerControls.root.isActionEnabled(id)

    fun performHudAction(id: HudElementId): Boolean =
        binding.playerControls.root.performAction(id)

    fun reloadHudLayoutFromSettings() {
        if (!isAdded || view == null) return
        binding.playerControls.root.reloadProfile()
        binding.playerControls.root.refreshAvailability()
        binding.playerControls.root.requestLayout()
    }

    private fun hideTvSecondaryActions() {
        binding.playerControls.root.refreshAvailability()
    }

    fun setResizeMode() {
        val viewport = binding.aspectRatioFrameLayout
        val viewportAspectRatio = if (viewport.width > 0 && viewport.height > 0) {
            viewport.width.toFloat() / viewport.height
        } else {
            videoAspectRatio
        }
        // Legacy fixed-width/height preferences can render exactly like Fit or Zoom.
        val currentVisibleMode = when (resizeMode) {
            AspectRatioFrameLayout.RESIZE_MODE_FIXED_WIDTH ->
                if (viewportAspectRatio > videoAspectRatio) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
            AspectRatioFrameLayout.RESIZE_MODE_FIXED_HEIGHT ->
                if (viewportAspectRatio < videoAspectRatio) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
            else -> resizeMode
        }
        resizeMode = when (currentVisibleMode) {
            AspectRatioFrameLayout.RESIZE_MODE_FIT -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_FILL
            else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        }
        binding.aspectRatioFrameLayout.resizeMode = resizeMode
        if (!isPortrait && isMaximized && isChatOpen) {
            val phoneOverlay = phoneChatOverlayEnabled(requireContext())
            val chatWidth = if (phoneOverlay) 0 else landscapeChatWidthForCurrentState()
            binding.playerLayout.updateLayoutParams<FrameLayout.LayoutParams> {
                marginEnd = if (phoneOverlay) 0 else chatWidth
            }
            binding.chatLayout.updateLayoutParams<FrameLayout.LayoutParams> {
                width = if (phoneOverlay) ViewGroup.LayoutParams.MATCH_PARENT else chatWidth
                gravity = if (phoneOverlay) Gravity.TOP or Gravity.START else Gravity.END
                leftMargin = 0
                topMargin = 0
                rightMargin = 0
                bottomMargin = 0
            }
            if (phoneOverlay) applyPhoneChatPresentation(true)
        }
        requireContext().prefs().edit { putInt(C.ASPECT_RATIO_LANDSCAPE, resizeMode) }
    }

    fun setVideoAspectRatio(aspectRatio: Float) {
        if (!aspectRatio.isFinite() || aspectRatio <= 0f) return
        videoAspectRatio = aspectRatio
        binding.aspectRatioFrameLayout.setAspectRatio(aspectRatio)
    }

    fun showSleepTimerDialog() {
        SleepTimerDialog.newInstance((activity as? MainActivity)?.getSleepTimerTimeLeft() ?: 0).show(childFragmentManager, null)
    }

    fun findVideoUrl() {
        val stream = viewModel.stream.value ?: return
        (activity as? MainActivity)?.findVideoUrl(
            streamId = stream.id,
            channelLogin = requireArguments().getString(KEY_CHANNEL_LOGIN),
            streamCreatedAt = stream.createdAt,
        )
    }

    protected open fun isQualityCatalogCurrent(): Boolean = true

    protected open fun clearQualityCatalog() {
        viewModel.qualities = null
        viewModel.streamQualityCatalogIdentity = null
    }

    protected open fun bindQualityCatalogToCurrentSource(sourceUri: String?) = Unit

    fun getQualities(): List<Pair<String, VideoQuality>>? {
        if (!isQualityCatalogCurrent()) return null
        val qualities = viewModel.qualities
        return if (!qualities.isNullOrEmpty()) {
            val locales = resources.configuration.locales.toLanguageTags()
            if (qualityLabelCatalog == qualities && qualityLabelLocales == locales) return qualityLabels
            val labels = videoQualityDisplayNames(qualities) { name ->
                when (name) {
                    AUTO_QUALITY -> getString(R.string.auto)
                    SOURCE_QUALITY -> getString(R.string.source)
                    AUDIO_ONLY_QUALITY -> getString(R.string.audio_only)
                    CHAT_ONLY_QUALITY -> getString(R.string.chat_only)
                    else -> null
                }
            }
            qualityLabelCatalog = qualities.toList()
            qualityLabelLocales = locales
            qualityLabels = labels
            labels
        } else null
    }

    private var vodPickerJob: Job? = null
    protected open fun vodPickerController(): MediaController? = null

    open fun showQualityDialog() {
        if (!isAdded || childFragmentManager.isStateSaved) return
        val requests = viewModel.vodRequests
        val preview = requests.pickerRequest()?.takeIf { videoType == VIDEO && viewModel.playlistUrl == null }
        val qualities = if (preview != null) emptyList() else getQualities().orEmpty()
        val selectedIndex = qualityPickerSelectedIndex(qualities)
        val existing = childFragmentManager.findFragmentByTag("closeOnPip") as? RadioButtonDialogFragment
        val dialog = existing?.takeIf {
            it.updateOptions(REQUEST_CODE_QUALITY, qualities.map { it.first },
                qualities.map { it.second.name.toString() }.toTypedArray(),
                qualities.map { it.second.url.toString() }.toTypedArray(),
                selectedIndex)
        } ?: RadioButtonDialogFragment.newInstance(
            REQUEST_CODE_QUALITY,
            qualities.map { it.first },
            qualities.map { it.second.name.toString() }.toTypedArray(),
            qualities.map { it.second.url.toString() }.toTypedArray(),
            selectedIndex
        ).also { it.show(childFragmentManager, "closeOnPip") }
        if (qualities.isEmpty()) {
            dialog.showOptionsLoading(REQUEST_CODE_QUALITY)
            if (preview != null) {
                if (vodPickerJob?.isActive == true) return
                val id = requireArguments().getString(KEY_VIDEO_ID) ?: return
                val controller = vodPickerController()
                val item = controller?.currentMediaItem
                vodPickerJob = viewLifecycleOwner.lifecycleScope.launch {
                    val catalog = try {
                        viewModel.loadVodPickerCatalog(id)
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        null
                    }
                    if (requests.pickerRequest() !== preview) return@launch
                    if (controller !== vodPickerController() || item != controller?.currentMediaItem) {
                        refreshOpenQualityDialog()
                        return@launch
                    }
                    if (catalog != null) {
                        viewModel.playlistUrl = catalog.first
                        viewModel.qualities = catalog.second
                    }
                    // Keep the playable direct options if the master is unavailable.
                    refreshOpenQualityDialog()
                }
                return
            }
            ensureQualities {
                // Update this sheet without reopening it if the user dismissed it
                // while the current source's quality catalog was being fetched.
                refreshQualityDialog(dialog)
            }
        }
    }

    final override fun onRetryOptions(requestCode: Int) {
        if (requestCode == REQUEST_CODE_QUALITY) showQualityDialog()
    }

    final override suspend fun optionHeader(requestCode: Int): RadioButtonDialogFragment.Header? =
        if (requestCode == REQUEST_CODE_QUALITY) qualityMenuHeader() else null

    protected open suspend fun qualityMenuHeader(): RadioButtonDialogFragment.Header? = null

    protected data class QualityPickerCandidate(val quality: VideoQuality)

    private data class QualityPickerSelection(val index: Int, val label: String)

    private fun resolveQualityPickerSelection(
        qualities: List<Pair<String, VideoQuality>>,
    ): QualityPickerSelection? {
        val candidates = qualityPickerSelectionCandidates()
        for (candidate in candidates) {
            val selected = candidate.quality
            val name = selected.name?.takeIf { it.isNotBlank() } ?: continue
            val identity = SourceSwitchQualityIdentity(name, selected.codecs, selected.bitrate)
            val identityMatches = qualities.withIndex().filter { (_, entry) ->
                identity.matchesExact(entry.second)
            }
            val urlMatch = selected.url?.let { selectedUrl ->
                identityMatches.singleOrNull { (_, entry) -> entry.second.url == selectedUrl }
            }
            val uniqueNameMatch = qualities.withIndex().singleOrNull { (_, entry) ->
                entry.second.name.equals(name, ignoreCase = true)
            }
            // Prefer codec and bitrate identity, but still match a unique quality name if
            // playback metadata changed across source switches. Leave duplicate rungs unchecked.
            val exactMatch = identityMatches.singleOrNull { (_, entry) ->
                entry.second.codecs == selected.codecs && entry.second.bitrate == selected.bitrate
            }
            val match = urlMatch ?: exactMatch ?: identityMatches.singleOrNull() ?: uniqueNameMatch
                ?: uniqueFrameRateRow(selected, qualities) ?: continue
            return QualityPickerSelection(match.index, qualities[match.index].first)
        }
        return null
    }

    private fun qualityPickerSelectedIndex(qualities: List<Pair<String, VideoQuality>>): Int =
        resolveQualityPickerSelection(qualities)?.index ?: -1

    private fun qualityPickerSelectedLabel(): String? {
        val options = getQualities()
        resolveQualityPickerSelection(options.orEmpty())?.let { return it.label }
        return qualityPickerSelectionCandidates().firstOrNull()?.quality?.let(::qualityLabel)
            ?: qualityLabel(viewModel.quality)
    }

    protected open fun qualityPickerSelectionCandidates(): List<QualityPickerCandidate> =
        viewModel.quality?.let { listOf(QualityPickerCandidate(it)) } ?: emptyList()

    protected open fun ensureQualities(onReady: () -> Unit) {
        onReady()
    }

    fun showSpeedDialog() {
        val speed = getCurrentSpeed()
        if (speed != null) {
            val speedList = requireContext().prefs().getString(C.PLAYER_SPEED_LIST, "0.25\n0.5\n0.75\n1.0\n1.25\n1.5\n1.75\n2.0\n3.0\n4.0\n8.0")?.split("\n")
            if (speedList != null) {
                RadioButtonDialogFragment.newInstance(
                    REQUEST_CODE_SPEED,
                    speedList,
                    checkedIndex = speedList.indexOf(speed.toString())
                ).show(childFragmentManager, "closeOnPip")
            }
        }
    }

    fun showVolumeDialog() {
        PlayerVolumeDialog.newInstance(getCurrentVolume()).show(childFragmentManager, "closeOnPip")
    }

    fun getTranslateAllMessages(): Boolean? {
        return if (!requireArguments().getString(KEY_CHANNEL_ID).isNullOrBlank()) {
            chatFragment?.getTranslateAllMessages()
        } else null
    }

    fun saveTranslatedChannel() {
        requireArguments().getString(KEY_CHANNEL_ID)?.let {
            chatFragment?.saveTranslatedChannel(it)
        }
    }

    fun deleteTranslatedChannel() {
        requireArguments().getString(KEY_CHANNEL_ID)?.let {
            chatFragment?.deleteTranslatedChannel(it)
        }
    }

    fun toggleChatBar() {
        with(binding) {
            requireView().findViewById<LinearLayout>(R.id.messageView)?.let {
                if (it.isVisible) {
                    (requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(chatLayout.windowToken, 0)
                    chatLayout.clearFocus()
                    if (videoType == STREAM && chatFragment?.emoteMenuIsVisible() == true) {
                        chatFragment?.toggleEmoteMenu(false)
                    }
                    it.visibility = View.GONE
                    requireContext().prefs().edit { putBoolean(C.KEY_CHAT_BAR_VISIBLE, false) }
                } else {
                    it.visibility = View.VISIBLE
                    requireContext().prefs().edit { putBoolean(C.KEY_CHAT_BAR_VISIBLE, true) }
                }
                chatFragment?.refreshBackPressedCallback()
            }
        }
    }

    fun hideChat() {
        isChatOpen = false
        hideChatLayout()
        if (supportsChat && requireContext().prefs().getBoolean(C.PLAYER_CHAT_TOGGLE, true)) {
            binding.playerControls.toggleChat.apply {
                visibility = View.VISIBLE
                setImageResource(R.drawable.ic_hud_chat)
                contentDescription = getString(R.string.player_show_chat)
                setOnClickListener {
                    showController(force = true)
                    showChat()
                }
            }
        }
        saveChatOpenPreferenceForCurrentOrientation(false)
        refreshPipParams()
    }

    fun showChat() {
        if (!supportsChat) return
        isChatOpen = true
        showChatLayout()
        if (supportsChat && requireContext().prefs().getBoolean(C.PLAYER_CHAT_TOGGLE, true)) {
            binding.playerControls.toggleChat.apply {
                visibility = View.VISIBLE
                setImageResource(R.drawable.ic_hud_chat_off)
                contentDescription = getString(R.string.player_hide_chat)
                setOnClickListener {
                    showController(force = true)
                    hideChat()
                }
            }
        }
        saveChatOpenPreferenceForCurrentOrientation(true)
        refreshPipParams()
        if (requireView().findViewById<Button>(R.id.btnDown)?.isVisible == false) {
            requireView().findViewById<RecyclerView>(R.id.recyclerView)?.let { recyclerView ->
                recyclerView.adapter?.itemCount?.let { recyclerView.scrollToPosition(it - 1) }
            }
        }
    }

    fun isChatVisibleInCurrentOrientation(): Boolean = isChatOpen

    private fun isChatOpenPreferenceForCurrentOrientation(): Boolean {
        return ChatVisibilityPreferences.isOpen(requireContext().prefs(), isPortrait)
    }

    private fun saveChatOpenPreferenceForCurrentOrientation(isOpen: Boolean) {
        if (clipWindow != null) return
        ChatVisibilityPreferences.setOpen(requireContext().prefs(), isPortrait, isOpen)
    }

    private fun shouldChatBeOpenForCurrentOrientation(): Boolean {
        val currentContext = requireContext()
        return supportsChat && isChatOpenPreferenceForCurrentOrientation() &&
            currentContext.prefs().isChatEnabled() &&
            (!currentContext.isTelevision() || tvChatMode(currentContext) != com.github.andreyasadchy.xtra.ui.tv.TvChatMode.HIDDEN)
    }

    private fun applyChatOpenPreferenceChange(key: String) {
        val currentOrientationKey = if (isPortrait) C.KEY_CHAT_OPENED_PORTRAIT else C.KEY_CHAT_OPENED_LANDSCAPE
        if (key != currentOrientationKey) return

        val nextIsChatOpen = shouldChatBeOpenForCurrentOrientation()
        if (isChatOpen == nextIsChatOpen) return
        isChatOpen = nextIsChatOpen
        initLayout()
        refreshPlayerHudLayout()
        refreshPipParams()
    }

    private fun hideChatLayout() {
        with(binding) {
            playerLayout.updateLayoutParams<FrameLayout.LayoutParams> {
                width = ViewGroup.LayoutParams.MATCH_PARENT
                height = ViewGroup.LayoutParams.MATCH_PARENT
                marginEnd = 0
            }
            (requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(chatLayout.windowToken, 0)
            chatLayout.clearFocus()
            setChatLayoutVisibility(View.GONE)
            if (requireContext().isTelevision()) {
                applyTvChatPresentationForCurrentState(false)
            } else if (!isPortrait) {
                applyPhoneChatPresentation(false)
            }
        }
    }

    private fun setChatLayoutVisibility(visibility: Int) {
        clipWindow?.setReplayVisible(visibility == View.VISIBLE, isPortrait)
        binding.chatLayout.visibility = visibility
        chatFragment?.setChatLayoutVisible(visibility == View.VISIBLE)
        updatePortraitShowChatButton()
    }

    private fun updatePortraitShowChatButton() {
        val currentBinding = _binding ?: return
        val currentContext = context ?: return
        currentBinding.portraitShowChat.isVisible =
            chatFragment != null &&
                isPortrait &&
                isMaximized &&
                !isInPictureInPicture() &&
                !currentBinding.chatLayout.isVisible &&
                currentContext.prefs().isChatEnabled()
    }

    private fun showChatLayout() {
        with(binding) {
            val phoneOverlay = !isPortrait && isMaximized && phoneChatOverlayEnabled(requireContext())
            val chatWidth = when {
                phoneOverlay -> 0
                isPortrait -> ViewGroup.LayoutParams.MATCH_PARENT
                else -> landscapeChatWidthForCurrentState()
            }
            val chatGravity = when {
                phoneOverlay -> Gravity.TOP or Gravity.START
                isPortrait -> Gravity.BOTTOM
                else -> Gravity.END
            }
            playerLayout.updateLayoutParams<FrameLayout.LayoutParams> {
                width = ViewGroup.LayoutParams.MATCH_PARENT
                height = ViewGroup.LayoutParams.MATCH_PARENT
                marginEnd = if (phoneOverlay || isPortrait) 0 else chatWidth
            }
            chatLayout.updateLayoutParams<FrameLayout.LayoutParams> {
                width = if (phoneOverlay) ViewGroup.LayoutParams.MATCH_PARENT else chatWidth
                height = ViewGroup.LayoutParams.MATCH_PARENT
                gravity = chatGravity
                leftMargin = 0
                topMargin = 0
                rightMargin = 0
                bottomMargin = 0
            }
            if (!phoneOverlay) {
                resetPhoneChatOverlayPresentation(chatLayout, phoneChatOverlayHandle)
                chatLayout.isPortrait = isPortrait
                phoneChatOverlayGesture?.setActive(false)
            }
            setChatLayoutVisibility(View.VISIBLE)
            if (requireContext().isTelevision()) {
                applyTvChatPresentationForCurrentState(true)
            } else if (!isPortrait) {
                applyPhoneChatPresentation(true)
            }
        }
    }

    private fun applyPhoneChatPresentation(visible: Boolean) {
        applyChatOverlayBackgroundOpacity(visible)
        val overlayMode = !isPortrait && isMaximized && phoneChatOverlayEnabled(requireContext())
        if (!overlayMode) {
            phoneChatOverlayGesture?.setActive(false)
            resetPhoneChatOverlayPresentation(binding.chatLayout, binding.phoneChatOverlayHandle)
            if (visible && isMaximized && !isPortrait) {
                val chatWidth = landscapeChatWidthForCurrentState()
                binding.playerLayout.updateLayoutParams<FrameLayout.LayoutParams> {
                    marginEnd = chatWidth
                }
                binding.chatLayout.updateLayoutParams<FrameLayout.LayoutParams> {
                    width = chatWidth
                    height = ViewGroup.LayoutParams.MATCH_PARENT
                    gravity = Gravity.END
                    leftMargin = 0
                    topMargin = 0
                    rightMargin = 0
                    bottomMargin = 0
                }
            }
            return
        }
        val applied = applyPhoneChatOverlayPresentation(
            chat = binding.chatLayout,
            player = binding.playerLayout,
            parent = binding.slidingLayout,
            dragHandle = binding.phoneChatOverlayHandle,
            visible = visible,
            isCurrent = {
                isAdded && view != null && !isPortrait && isMaximized &&
                    phoneChatOverlayEnabled(requireContext()) && isChatOpen == visible
            },
        )
        phoneChatOverlayGesture?.setActive(applied && visible && overlayMode)
    }

    private fun applyTvChatPresentationForCurrentState(visible: Boolean) {
        applyChatOverlayBackgroundOpacity(visible)
        applyTvChatPresentationLayout(
            binding.chatLayout,
            binding.playerLayout,
            binding.slidingLayout,
            visible,
        )
    }

    private fun applyChatOverlayBackgroundOpacity(visible: Boolean) {
        val context = context ?: return
        val overlayOpacity = when {
            !visible -> null
            context.isTelevision() && !isPortrait && tvChatMode(context) == TvChatMode.OVERLAY ->
                tvChatOverlayConfig(context).safeOpacityPercent
            !context.isTelevision() && !isPortrait && isMaximized && phoneChatOverlayEnabled(context) ->
                phoneChatOverlayConfig(context).safeOpacityPercent
            else -> null
        }
        chatFragment?.setOverlayBackgroundOpacityPercent(overlayOpacity)
    }

    internal fun refreshWindowReplayWidth() {
        if (_binding != null && isChatOpen && !isPortrait && !requireContext().isTelevision()) {
            applyPhoneChatPresentation(true)
        }
    }

    private fun effectiveLandscapeChatWidth(): Int {
        clipWindow?.let { return it.replayWidth }
        if (chatWidthLandscape <= 0) return 0
        val availableWidth = binding.slidingLayout.width - binding.slidingLayout.paddingLeft - binding.slidingLayout.paddingRight
        if (availableWidth <= 0) return chatWidthLandscape
        val percentage = requireContext().prefs().getInt(C.CHAT_WIDTH_PERCENT, 30)
        return landscapeChatWidthForAvailableWidth(availableWidth, percentage)
    }

    private fun keyboardLandscapeChatWidth(): Int {
        val availableWidth = binding.slidingLayout.width - binding.slidingLayout.paddingLeft - binding.slidingLayout.paddingRight
        if (availableWidth <= 0) return chatWidthLandscape
        return (availableWidth / 1.8f).toInt()
    }

    private fun landscapeChatWidthForCurrentState(): Int =
        if (isKeyboardShown) keyboardLandscapeChatWidth() else effectiveLandscapeChatWidth()

    private fun updateKeyboardState(windowInsets: WindowInsetsCompat) {
        val currentBinding = _binding ?: return
        val currentContext = context ?: return
        val chatImeVisible = videoType == STREAM && windowInsets.isVisible(WindowInsetsCompat.Type.ime())
        val visibilityChanged = isKeyboardShown != chatImeVisible
        isKeyboardShown = chatImeVisible

        if (!chatImeVisible && visibilityChanged) {
            currentBinding.chatLayout.clearFocus()
        }
        val canResizeChat = videoType == STREAM && !isPortrait && !currentContext.isTelevision() &&
            !phoneChatOverlayEnabled(currentContext) && (chatImeVisible || visibilityChanged)
        if (!canResizeChat) return

        val layoutWidth = currentBinding.slidingLayout.width
        if (layoutWidth > 0) {
            val chatWidth = if (chatImeVisible) keyboardLandscapeChatWidth() else effectiveLandscapeChatWidth()
            currentBinding.playerLayout.updateLayoutParams<FrameLayout.LayoutParams> {
                marginEnd = chatWidth
            }
            if (currentBinding.chatLayout.layoutParams.width != chatWidth) {
                currentBinding.chatLayout.updateLayoutParams { width = chatWidth }
            }
        }

        if (chatImeVisible && !windowInsets.isVisible(WindowInsetsCompat.Type.statusBars())) {
            showStatusBar()
        } else if (!chatImeVisible && visibilityChanged && isMaximized) {
            hideStatusBar()
        }
    }

    protected fun setQualityButtonColor(color: Int) {
        binding.playerControls.quality.apply {
            setTextColor(color)
            iconTint = ColorStateList.valueOf(color)
        }
    }

    private fun compactQualityLabel(label: String?): String {
        val compact = label
            ?.substringBefore(" · ")
            ?.removeSuffix(" H.264")
            ?.removeSuffix(" H.265")
            ?.removeSuffix(" AV1")
            ?.takeIf { it.isNotBlank() }
            ?: return getString(R.string.auto)
        // Keep the resolution/fps visible in the fixed-width HUD pill. The
        // full codec/source label remains available in contentDescription and
        // in the quality dialog.
        return if (compact.firstOrNull()?.isDigit() == true && 'p' in compact) {
            compact.substringBefore(' ')
        } else {
            compact
        }
    }

    private fun isVaftActive(): Boolean {
        return videoType == STREAM && requireContext().prefs().isVaftEnabled() &&
                (viewModel.vaftRequired || viewModel.usingAlternateStream || viewModel.controlledVaftActive || viewModel.hidden)
    }

    private fun qualityLabel(quality: VideoQuality?): String? {
        quality ?: return null
        return getQualities()
            ?.firstOrNull { (_, candidate) ->
                candidate.name == quality.name && candidate.url == quality.url
            }
            ?.first
            ?: when (quality.name) {
                AUTO_QUALITY -> getString(R.string.auto)
                SOURCE_QUALITY -> getString(R.string.source)
                AUDIO_ONLY_QUALITY -> getString(R.string.audio_only)
                CHAT_ONLY_QUALITY -> getString(R.string.chat_only)
                else -> quality.name
            }
    }

    fun setQualityText() {
        val selectedQuality = viewModel.quality ?: qualityPickerSelectionCandidates().firstOrNull()?.quality
        val confirmedQuality = confirmedVideoQualityForCurrentSource()
        val activeQuality = selectedQuality?.takeIf {
            it.name == AUDIO_ONLY_QUALITY || it.name == CHAT_ONLY_QUALITY
        } ?: confirmedQuality?.takeUnless {
            shouldUseSelectedQualityLabel(selectedQuality, it)
        } ?: selectedQuality
        val label = qualityLabel(activeQuality)
        if (view != null) {
            val vaftActive = isVaftActive()
            binding.playerControls.quality.apply {
                val nextMaxLines = if (vaftActive && confirmedQuality != null) 2 else 1
                // The TextView getter is public only from API 29. Remember the mode
                // we applied instead, so unchanged labels avoid layout on every API.
                val nextSingleLine = !vaftActive
                if (qualityLabelSingleLine != nextSingleLine) {
                    setSingleLine(nextSingleLine)
                    qualityLabelSingleLine = nextSingleLine
                }
                if (maxLines != nextMaxLines) maxLines = nextMaxLines
                val nextText = if (vaftActive) {
                    getString(R.string.avoid_twitch_ads).substringBefore(' ') +
                        (confirmedQuality?.let { "\n${compactQualityLabel(qualityLabel(it))}" } ?: "")
                } else {
                    compactQualityLabel(label)
                }
                if (text.toString() != nextText) text = nextText
                val nextDescription = if (vaftActive) {
                    getString(R.string.waiting_vaft) + (label?.let { ": $it" } ?: "")
                } else {
                    label ?: getString(R.string.player_quality)
                }
                if (contentDescription?.toString() != nextDescription) contentDescription = nextDescription
            }
        }
        (childFragmentManager.findFragmentByTag("closeOnPip") as? PlayerSettingsDialog)?.setQuality(qualityPickerSelectedLabel())
    }

    protected open fun confirmedVideoQualityForCurrentSource(): VideoQuality? = viewModel.confirmedVideoQuality

    fun updateViewerCount(viewerCount: Int?) {
        with(binding.playerControls) {
            if (viewerCount != null) {
                val formattedCount = TwitchApiHelper.formatCount(viewerCount, compact = false)
                viewersText.text = getString(R.string.player_viewers_suffix, formattedCount)
                viewersLayout.visibility = View.VISIBLE
                titleAndViewersLayout.visibility = View.VISIBLE
                viewersLayout.contentDescription = getString(R.string.player_viewers, viewersText.text)
            } else {
                viewersText.text = null
                viewersLayout.visibility = View.GONE
                viewersLayout.contentDescription = null
                titleAndViewersLayout.visibility = if (
                    title.visibility == View.VISIBLE ||
                        category.visibility == View.VISIBLE
                ) View.VISIBLE else View.GONE
            }
        }
        binding.playerControls.root.refreshAvailabilityIfChanged()
    }

    private fun updateChannelAvatar(url: String?) {
        val normalized = url?.takeIf { it.isNotBlank() }
        if (normalized == null) {
            loadedChannelAvatarUrl = null
            binding.playerControls.channelAvatar.setImageDrawable(null)
            binding.playerControls.channelAvatar.visibility = View.GONE
            binding.playerControls.root.refreshAvailabilityIfChanged()
            return
        }

        binding.playerControls.channelAvatar.visibility = View.VISIBLE
        binding.playerControls.root.refreshAvailabilityIfChanged()
        if (loadedChannelAvatarUrl == normalized) return

        loadedChannelAvatarUrl = normalized
        requireContext().imageLoader.enqueue(
            ImageRequest.Builder(requireContext())
                .data(normalized)
                .crossfade(true)
                .transformations(CircleCropTransformation())
                .listener(
                    onError = { _, _ ->
                        if (loadedChannelAvatarUrl == normalized) {
                            loadedChannelAvatarUrl = null
                        }
                    }
                )
                .target(binding.playerControls.channelAvatar)
                .build()
        )
    }

    fun updateLiveStatus(
        live: Boolean,
        serverTime: Long?,
        channelLogin: String?,
        eventSequence: Long? = null,
    ) {
        if (channelLogin == requireArguments().getString(KEY_CHANNEL_LOGIN)) {
            if (live) {
                if (isLiveRewindEnabled() && videoType == PlaybackContract.STREAM) {
                    viewModel.loadStreamInfo(
                        channelId = requireArguments().getString(KEY_CHANNEL_ID),
                        channelLogin = requireArguments().getString(KEY_CHANNEL_LOGIN),
                        viewerCount = null,
                        loop = false,
                        networkLibrary = requireContext().prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                        helixHeaders = TwitchApiHelper.getHelixHeaders(requireContext()),
                        gqlHeaders = TwitchApiHelper.getGQLHeaders(requireContext()),
                    )
                }
                if (videoType == PlaybackContract.STREAM) startStreamUptimeTicker()
                onStreamBecameLive(eventSequence)
            } else {
                onStreamBecameOffline(eventSequence)
            }
        }
    }

    protected open fun refreshOpenQualityDialog(loading: Boolean = false) {
        if (!isAdded) return
        val dialog = childFragmentManager.findFragmentByTag("closeOnPip") as? RadioButtonDialogFragment ?: return
        refreshQualityDialog(dialog, loading)
    }

    private fun refreshQualityDialog(dialog: RadioButtonDialogFragment, loading: Boolean = false) {
        val qualities = if (loading) null else getQualities()
        if (qualities.isNullOrEmpty()) {
            dialog.showOptionsRefreshing(REQUEST_CODE_QUALITY)
        } else {
            val selectedIndex = qualityPickerSelectedIndex(qualities)
            dialog.updateOptions(REQUEST_CODE_QUALITY, qualities.map { it.first },
                qualities.map { it.second.name.toString() }.toTypedArray(),
                qualities.map { it.second.url.toString() }.toTypedArray(),
                selectedIndex)
        }
    }

    protected fun showQualityCatalogError() {
        if (!isAdded) return
        (childFragmentManager.findFragmentByTag("closeOnPip") as? RadioButtonDialogFragment)
            ?.showOptionsError(REQUEST_CODE_QUALITY, getString(R.string.player_qualities_load_failed))
    }

    protected open fun onStreamBecameLive(eventSequence: Long?) {
        restartPlayer("stream_became_live")
    }

    protected open fun onStreamBecameOffline(eventSequence: Long?) {
        onLiveStreamWentOffline()
    }

    protected open fun onConfirmedStreamOffline() = Unit

    fun updateStreamInfo(
        title: String?,
        gameId: String?,
        gameSlug: String?,
        gameName: String?,
        thumbnail: String? = null,
        channelName: String? = null,
        channelImage: String? = null,
    ) {
        onViewingMetadataChanged(title, gameId, gameName, thumbnail, channelName, channelImage)
        binding.playerControls.title.apply {
            if (!title.isNullOrBlank() && requireContext().prefs().getBoolean(C.PLAYER_TITLE, true)) {
                text = title.trim()
                visibility = View.VISIBLE
            } else {
                text = null
                visibility = View.GONE
            }
        }
        binding.playerControls.category.apply {
            val showCategory = !gameName.isNullOrBlank() && requireContext().prefs().getBoolean(C.PLAYER_CATEGORY, true)
            if (showCategory) {
                text = gameName
                visibility = View.VISIBLE
                isFocusable = true
                contentDescription = getString(R.string.player_open_category, gameName)
                setOnClickListener {
                    findNavController().navigate(GamePagerFragmentDirections.actionGlobalGamePagerFragment(
                        gameId = gameId,
                        gameSlug = gameSlug,
                        gameName = gameName
                    ))
                    minimize()
                }
            } else {
                text = null
                visibility = View.GONE
                isFocusable = false
                setOnClickListener(null)
                contentDescription = null
            }
            binding.playerControls.playingLabel.visibility = if (showCategory) View.VISIBLE else View.GONE
        }
        binding.playerControls.titleAndViewersLayout.visibility = if (
            binding.playerControls.title.visibility == View.VISIBLE ||
                binding.playerControls.category.visibility == View.VISIBLE ||
            binding.playerControls.viewersLayout.visibility == View.VISIBLE
        ) View.VISIBLE else View.GONE
        binding.playerControls.root.refreshAvailability()
    }

    protected open fun onViewingMetadataChanged(
        title: String?,
        gameId: String?,
        gameName: String?,
        thumbnail: String?,
        channelName: String?,
        channelImage: String?,
    ) = Unit

    fun restartPlayer(reason: String = "player_restart") {
        if (videoType == STREAM && isLiveRewindActiveOrSwitching()) return
        if (viewModel.quality?.name != CHAT_ONLY_QUALITY) {
            if (videoType == STREAM) {
                val attempt = ++streamRestartAttempt
                val elapsedNow = SystemClock.elapsedRealtime()
                arguments?.putLong(KEY_TAP_ELAPSED_MS, elapsedNow)
                viewModel.invalidateStreamUrlLoad()
                if (xtraModule.diagnosticsLogger.isEnabled) {
                    xtraModule.diagnosticsLogger.event(
                        category = DiagnosticsCategory.PLAYBACK,
                        severity = DiagnosticsSeverity.INFO,
                        transport = DiagnosticsTransport.PLAYER,
                        operation = "stream_source",
                        event = "restart_requested",
                        phase = DiagnosticsPhase.REQUEST,
                        code = reason,
                        fields = listOf(
                            DiagnosticsField(DiagnosticsFieldKey.ATTEMPT, attempt.toString()),
                            DiagnosticsField(DiagnosticsFieldKey.SOURCE_REASON, reason),
                        ),
                    )
                }
                pendingStreamStartReason = reason
                onStreamQualityReset()
                clearQualityCatalog()
                viewModel.updateQualities = true
                viewModel.playlistUrl = null
                setQualityText()
            }
            loadStream()
        }
    }

    protected fun reportStreamStartupStage(
        event: String,
        sourceReason: String,
        phase: DiagnosticsPhase = DiagnosticsPhase.EVENT,
    ) {
        if (videoType != STREAM || !xtraModule.diagnosticsLogger.isEnabled) return
        val now = SystemClock.elapsedRealtime()
        val urlReadyAtMs = viewModel.streamUrlAvailableElapsedMs
        val queueWaitMs = urlReadyAtMs?.let { (now - it).takeIf { elapsed -> elapsed >= 0L } }
        xtraModule.diagnosticsLogger.event(
            category = DiagnosticsCategory.PLAYBACK,
            severity = if (queueWaitMs != null && queueWaitMs >= 5_000L) {
                DiagnosticsSeverity.WARN
            } else {
                DiagnosticsSeverity.INFO
            },
            transport = DiagnosticsTransport.PLAYER,
            operation = "stream_startup",
            event = event,
            phase = phase,
            code = sourceReason,
            elapsedMs = queueWaitMs,
            fields = buildList {
                add(DiagnosticsField(DiagnosticsFieldKey.SOURCE_REASON, sourceReason))
                add(DiagnosticsField(DiagnosticsFieldKey.URL_WARM, viewModel.streamUrlWarm.value.toString()))
                queueWaitMs?.let { add(DiagnosticsField(DiagnosticsFieldKey.QUEUE_WAIT_MS, it.toString())) }
                add(DiagnosticsField(
                    DiagnosticsFieldKey.STATE,
                    viewLifecycleOwner.lifecycle.currentState.name.lowercase(),
                ))
            },
        )
    }

    protected open fun onStreamQualityReset() = Unit

    fun openViewerList() {
        requireArguments().getString(KEY_CHANNEL_LOGIN)?.let { login ->
            PlayerViewerListDialog.newInstance(login).show(childFragmentManager, "closeOnPip")
        }
    }

    fun showChatRules() {
        if (!isAdded || childFragmentManager.isStateSaved) return
        val existing = childFragmentManager.findFragmentByTag(CHAT_RULES_DIALOG_TAG)
            as? PlayerChatRulesDialogFragment
        if (existing == null) {
            newChatRulesDialog().show(
                childFragmentManager,
                CHAT_RULES_DIALOG_TAG,
            )
        }
        if (channelChatRules.isNotEmpty()) markChatRulesSeen()
        renderChatRulesDialog()
        when (chatRulesLoadState) {
            ChatRulesLoadState.IDLE -> loadChannelChatRules(force = false)
            ChatRulesLoadState.FAILED -> loadChannelChatRules(force = true)
            ChatRulesLoadState.LOADING, ChatRulesLoadState.LOADED -> Unit
        }
    }

    fun retryChatRules() {
        if (chatRulesLoadState != ChatRulesLoadState.LOADING) {
            loadChannelChatRules(force = true)
        }
    }

    internal fun shouldShowChatRulesMenu(): Boolean {
        val hasChannelLogin = !requireArguments().getString(KEY_CHANNEL_LOGIN).isNullOrBlank()
        return hasChannelLogin &&
            (chatRulesLoadState != ChatRulesLoadState.LOADED || channelChatRules.isNotEmpty())
    }

    internal fun renderChatRulesDialog() {
        updateChatRulesMenu()
        val dialog = childFragmentManager.findFragmentByTag(CHAT_RULES_DIALOG_TAG)
            as? PlayerChatRulesDialogFragment ?: return
        dialog.render(
            rules = channelChatRules,
            isLoading = chatRulesLoadState == ChatRulesLoadState.LOADING || chatRulesLoadState == ChatRulesLoadState.IDLE,
            hasError = chatRulesLoadState == ChatRulesLoadState.FAILED,
            isLoaded = chatRulesLoadState == ChatRulesLoadState.LOADED,
        )
    }

    private fun updateChatRulesMenu() {
        (childFragmentManager.findFragmentByTag("closeOnPip") as? PlayerSettingsDialog)
            ?.setChatRulesMenuVisible(shouldShowChatRulesMenu())
    }

    private fun newChatRulesDialog() = PlayerChatRulesDialogFragment.newInstance(
        channelLogin = requireArguments().getString(KEY_CHANNEL_LOGIN).orEmpty(),
        channelImage = requireArguments().getString(KEY_CHANNEL_IMAGE),
    )

    private fun prepareChannelChatRules() {
        val login = requireArguments().getString(KEY_CHANNEL_LOGIN)?.trim()?.takeIf(String::isNotEmpty)
            ?: return
        val channelId = requireArguments().getString(KEY_CHANNEL_ID)?.trim()?.takeIf(String::isNotEmpty)
        val key = channelId?.let { "id:$it" } ?: "login:${login.lowercase(Locale.ROOT)}"
        if (chatRulesChannelKey != key) {
            chatRulesLoadJob?.cancel()
            channelChatRules = emptyList()
            chatRulesLoadState = ChatRulesLoadState.IDLE
            autoChatRulesDialogQueued = false
            chatRulesChannelKey = key
        }
        autoShowChatRulesForChannel = requireContext().prefs().getBoolean(
            C.PLAYER_CHAT_RULES_AUTO_SHOW,
            false,
        ) && !hasSeenChatRules()
        when (chatRulesLoadState) {
            ChatRulesLoadState.IDLE -> {
                if (autoShowChatRulesForChannel) {
                    loadChannelChatRules(force = false)
                } else {
                    updateChatRulesMenu()
                }
            }
            ChatRulesLoadState.LOADED -> maybeShowAutoChatRules()
            ChatRulesLoadState.FAILED -> {
                if (autoShowChatRulesForChannel) loadChannelChatRules(force = true)
            }
            ChatRulesLoadState.LOADING -> Unit
        }
    }

    private fun loadChannelChatRules(force: Boolean) {
        if (chatRulesLoadJob?.isActive == true) return
        if (!force && chatRulesLoadState == ChatRulesLoadState.LOADED) {
            maybeShowAutoChatRules()
            return
        }
        val login = requireArguments().getString(KEY_CHANNEL_LOGIN)?.trim()?.takeIf(String::isNotEmpty)
            ?: return
        chatRulesLoadState = ChatRulesLoadState.LOADING
        renderChatRulesDialog()
        chatRulesLoadJob = lifecycleScope.launch {
            try {
                val response = xtraModule.graphQLRepository.loadQueryUserChatRules(
                    networkLibrary = requireContext().prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                    headers = TwitchApiHelper.getGQLHeaders(requireContext(), includeToken = false),
                    login = login,
                )
                if (!response.errors.isNullOrEmpty()) {
                    throw IllegalStateException("Twitch returned a GraphQL error")
                }
                val user = response.data?.user
                    ?: throw IllegalStateException("Twitch returned no channel data")
                channelChatRules = user.chatSettings?.rules.orEmpty()
                    .mapNotNull { it?.trim()?.takeIf(String::isNotEmpty) }
                chatRulesLoadState = ChatRulesLoadState.LOADED
                renderChatRulesDialog()
                if (channelChatRules.isNotEmpty()) {
                    if (childFragmentManager.findFragmentByTag(CHAT_RULES_DIALOG_TAG) != null) {
                        markChatRulesSeen()
                    } else {
                        maybeShowAutoChatRules()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                chatRulesLoadState = ChatRulesLoadState.FAILED
                renderChatRulesDialog()
                Log.w("PlayerChatRules", "Could not load channel chat rules", error)
            }
        }
    }

    private fun maybeShowAutoChatRules() {
        if (!autoShowChatRulesForChannel || channelChatRules.isEmpty() || autoChatRulesDialogQueued) return
        if (hasSeenChatRules()) {
            autoShowChatRulesForChannel = false
            return
        }
        if (childFragmentManager.findFragmentByTag(CHAT_RULES_DIALOG_TAG) != null) {
            markChatRulesSeen()
            renderChatRulesDialog()
            return
        }
        autoChatRulesDialogQueued = true
        lifecycleScope.launch {
            try {
                lifecycle.withResumed {
                    if (!isAdded || childFragmentManager.isStateSaved || channelChatRules.isEmpty()) return@withResumed
                    if (childFragmentManager.findFragmentByTag(CHAT_RULES_DIALOG_TAG) == null) {
                        (childFragmentManager.findFragmentByTag("closeOnPip") as? PlayerSettingsDialog)
                            ?.dismiss()
                        newChatRulesDialog().show(
                            childFragmentManager,
                            CHAT_RULES_DIALOG_TAG,
                        )
                    }
                    markChatRulesSeen()
                    renderChatRulesDialog()
                }
            } finally {
                autoChatRulesDialogQueued = false
            }
        }
    }

    private fun hasSeenChatRules(): Boolean {
        val key = chatRulesChannelKey ?: return true
        return key in requireContext().prefs()
            .getStringSet(C.PLAYER_CHAT_RULES_SEEN, emptySet()).orEmpty()
    }

    private fun markChatRulesSeen() {
        val key = chatRulesChannelKey ?: return
        val preferences = requireContext().prefs()
        val seen = preferences.getStringSet(C.PLAYER_CHAT_RULES_SEEN, emptySet()).orEmpty().toMutableSet()
        if (seen.add(key)) {
            preferences.edit { putStringSet(C.PLAYER_CHAT_RULES_SEEN, seen) }
        }
        autoShowChatRulesForChannel = false
    }

    private fun openChannel() {
        findNavController().navigate(
            ChannelPagerFragmentDirections.actionGlobalChannelPagerFragment(
                channelId = requireArguments().getString(KEY_CHANNEL_ID),
                channelLogin = requireArguments().getString(KEY_CHANNEL_LOGIN),
                channelName = requireArguments().getString(KEY_CHANNEL_NAME),
            )
        )
        minimize()
    }

    override fun momentDuration() = requireArguments().getInt(KEY_DURATION_SECONDS) * 1000L

    override fun momentPreview(row: ReplayMoments.Row, timestamp: String) =
        chatFragment?.takeIf { it.isAdded }?.replayPreview(row, timestamp)

    override fun momentSnapshot() = chatFragment?.takeIf { it.isAdded }?.replaySnapshot()

    override fun momentKey(): String? {
        val args = requireArguments()
        return when (videoType) {
            VIDEO -> args.getString(KEY_VIDEO_ID)?.takeIf { it.isNotBlank() }?.let { "vod:$it" }
            OFFLINE_VIDEO -> args.getInt(KEY_OFFLINE_VIDEO_ID).takeIf { it > 0 && args.getString(KEY_CLIP_ID).isNullOrBlank() }
                ?.let { "download:$it" }
            else -> null
        }
    }

    fun showVodGames() {
        viewModel.gamesList.value?.let {
            PlayerGamesDialog.newInstance(it).show(childFragmentManager, "closeOnPip")
        }
    }

    fun checkBookmark() {
        requireArguments().getString(KEY_VIDEO_ID)?.let { viewModel.checkBookmark(it) }
    }

    fun saveBookmark() {
        viewModel.saveBookmark(
            filesDir = requireContext().filesDir.path,
            networkLibrary = requireContext().prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
            helixHeaders = TwitchApiHelper.getHelixHeaders(requireContext()),
            gqlHeaders = TwitchApiHelper.getGQLHeaders(requireContext()),
            videoId = requireArguments().getString(KEY_VIDEO_ID),
            title = requireArguments().getString(KEY_TITLE),
            uploadDate = requireArguments().getString(KEY_CREATED_AT),
            durationSeconds = requireArguments().getInt(KEY_DURATION_SECONDS),
            type = requireArguments().getString(KEY_VIDEO_TYPE),
            animatedPreviewUrl = requireArguments().getString(KEY_VIDEO_ANIMATED_PREVIEW),
            channelId = requireArguments().getString(KEY_CHANNEL_ID),
            channelLogin = requireArguments().getString(KEY_CHANNEL_LOGIN),
            channelName = requireArguments().getString(KEY_CHANNEL_NAME),
            channelImage = requireArguments().getString(KEY_CHANNEL_IMAGE),
            thumbnail = requireArguments().getString(KEY_THUMBNAIL),
            gameId = requireArguments().getString(KEY_GAME_ID),
            gameSlug = requireArguments().getString(KEY_GAME_SLUG),
            gameName = requireArguments().getString(KEY_GAME_NAME),
        )
    }

    fun share() {
        when (videoType) {
            STREAM -> {
                requireArguments().getString(KEY_CHANNEL_LOGIN)?.let { channelLogin ->
                    startActivity(Intent.createChooser(Intent().apply {
                        action = Intent.ACTION_SEND
                        putExtra(Intent.EXTRA_TEXT, "https://twitch.tv/${channelLogin}")
                        requireArguments().getString(KEY_CHANNEL_NAME)?.let {
                            putExtra(Intent.EXTRA_TITLE, it)
                        }
                        type = "text/plain"
                    }, null))
                }
            }
            VIDEO -> {
                requireArguments().getString(KEY_VIDEO_ID)?.let { videoId ->
                    val position = getCurrentPosition()?.let { position ->
                        val totalSeconds = position / 1000
                        val hours = (totalSeconds / 3600).let { if (it < 10) "0$it" else "$it" }
                        val minutes = ((totalSeconds % 3600) / 60).let { if (it < 10) "0$it" else "$it" }
                        val seconds = (totalSeconds % 60).let { if (it < 10) "0$it" else "$it" }
                        "?t=${hours}h${minutes}m${seconds}s"
                    } ?: ""
                    startActivity(Intent.createChooser(Intent().apply {
                        action = Intent.ACTION_SEND
                        putExtra(Intent.EXTRA_TEXT, "https://twitch.tv/videos/${videoId}${position}")
                        requireArguments().getString(KEY_TITLE)?.let {
                            putExtra(Intent.EXTRA_TITLE, it)
                        }
                        type = "text/plain"
                    }, null))
                }
            }
            CLIP -> {
                requireArguments().getString(KEY_CLIP_ID)?.let { clipId ->
                    requireArguments().getString(KEY_CHANNEL_LOGIN)?.let { channelLogin ->
                        startActivity(Intent.createChooser(Intent().apply {
                            action = Intent.ACTION_SEND
                            putExtra(Intent.EXTRA_TEXT, "https://twitch.tv/${channelLogin}/clip/${clipId}")
                            requireArguments().getString(KEY_TITLE)?.let {
                                putExtra(Intent.EXTRA_TITLE, it)
                            }
                            type = "text/plain"
                        }, null))
                    }
                }
            }
            OFFLINE_VIDEO -> {
                viewModel.quality?.url?.let { videoUrl ->
                    val uri = if (videoUrl.endsWith(".m3u8")) {
                        videoUrl.substringBefore("%2F").toUri()
                    } else {
                        videoUrl.toUri()
                    }
                    startActivity(Intent.createChooser(Intent().apply {
                        action = Intent.ACTION_SEND
                        setDataAndType(uri, requireContext().contentResolver.getType(uri))
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                        requireArguments().getString(KEY_TITLE)?.let {
                            putExtra(Intent.EXTRA_TITLE, it)
                        }
                    }, null))
                }
            }
        }
    }

    protected fun setDefaultQuality() {
        viewModel.qualities?.let { qualities ->
            restorePlaybackQuality(qualities)?.let { restoredQuality ->
                viewModel.quality = restoredQuality
                viewModel.restoredQualityBootstrapConsumed = true
                return
            }
        }
        val connectivityManager = requireContext().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val networkCapabilities = connectivityManager.getNetworkCapabilities(connectivityManager.activeNetwork)
        val profile = PlayerQualityNetworkProfile.from(networkCapabilities)
        viewModel.quality = resolveDefaultQualityForNetwork(profile)
        viewModel.restoredQualityBootstrapConsumed = true
    }

    protected fun restorePlaybackQuality(qualities: List<VideoQuality>): VideoQuality? {
        if (viewModel.restoredQualityBootstrapConsumed) {
            return viewModel.quality?.let { resolvePlaybackQuality(qualities, it) ?: it }
        }
        if (!requireArguments().getBoolean(KEY_RESTORED_PLAYBACK)) return null
        val savedQualities = decodePlaybackQualities(
            xtraModule.json,
            requireArguments().getString(KEY_RESTORED_QUALITIES),
        )
        val restoredQuality = decodePlaybackQuality(
            xtraModule.json,
            requireArguments().getString(KEY_RESTORED_QUALITY),
        )
        val restoredPreviousQuality = decodePlaybackQuality(
            xtraModule.json,
            requireArguments().getString(KEY_RESTORED_PREVIOUS_QUALITY),
        )
        viewModel.previousQuality = resolvePlaybackQuality(qualities, restoredPreviousQuality)
        viewModel.restoreQuality = requireArguments().getBoolean(KEY_RESTORED_QUALITY_RESTORE) &&
            viewModel.previousQuality != null
        val savedSelection = restoredQuality?.takeIf { candidate ->
            savedQualities == null || savedQualities.any {
                it.name == candidate.name && it.url == candidate.url
            }
        }
        return resolvePlaybackQuality(qualities, savedSelection)?.also {
            viewModel.restoredQualityBootstrapConsumed = true
        }
    }

    protected fun startupQualityName(): String {
        val connectivityManager = requireContext().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val profile = PlayerQualityNetworkProfile.from(connectivityManager.getNetworkCapabilities(connectivityManager.activeNetwork))
        val prefs = requireContext().prefs()
        return preferredStartupQuality(profile.qualityPreference(prefs), prefs.getString(C.PLAYER_QUALITY, "720p60"))
    }

    private fun resolveDefaultQualityForNetwork(profile: PlayerQualityNetworkProfile): VideoQuality? {
        val defaultQuality = profile.qualityPreference(requireContext().prefs())?.substringBefore(" ")
        return when (defaultQuality) {
            "saved" -> {
                val savedQuality = requireContext().prefs().getString(C.PLAYER_QUALITY, "720p60")?.substringBefore(" ")
                when (savedQuality) {
                    AUTO_QUALITY -> viewModel.qualities?.find { it.name == AUTO_QUALITY }
                    SOURCE_QUALITY -> firstVideoQuality()
                    AUDIO_ONLY_QUALITY -> viewModel.qualities?.find { it.name == AUDIO_ONLY_QUALITY }
                    CHAT_ONLY_QUALITY -> viewModel.qualities?.find { it.name == CHAT_ONLY_QUALITY }
                    else -> findQuality(savedQuality)
                }
            }
            AUTO_QUALITY -> viewModel.qualities?.find { it.name == AUTO_QUALITY }
            "Source" -> firstVideoQuality()
            AUDIO_ONLY_QUALITY -> viewModel.qualities?.find { it.name == AUDIO_ONLY_QUALITY }
            CHAT_ONLY_QUALITY -> viewModel.qualities?.find { it.name == CHAT_ONLY_QUALITY }
            else -> findQuality(defaultQuality)
        } ?: viewModel.qualities?.firstOrNull()
    }

    internal fun reapplyNetworkDefaultQuality(profile: PlayerQualityNetworkProfile) {
        if (videoType != STREAM) {
            return
        }

        networkQualityRequest.request(profile)
        reapplyPendingNetworkDefaultQuality()
    }

    protected fun reapplyPendingNetworkDefaultQuality() {
        if (!networkQualityRequest.hasPending) return
        val catalog = viewModel.streamQualityCatalogIdentity
        if (liveRewindSwitching || catalog == null || viewModel.qualities.isNullOrEmpty() || !isQualityCatalogCurrent()) {
            if (BuildConfig.DEBUG) {
                Log.d(
                    "XtraQuality",
                    "event=network_default_quality action=deferred " +
                        "reason=quality_catalog_unavailable",
                )
            }
            return
        }

        val profile = networkQualityRequest.takeFor(catalog) ?: return
        val target = resolveDefaultQualityForNetwork(profile) ?: return

        if (viewModel.quality?.name == target.name &&
            viewModel.quality?.url == target.url
        ) {
            if (BuildConfig.DEBUG) {
                Log.d(
                    "XtraQuality",
                    "event=network_default_quality action=unchanged profile=${profile.name.lowercase()} " +
                        "quality=${target.name}",
                )
            }
            return
        }

        if (BuildConfig.DEBUG) {
            Log.d(
                "XtraQuality",
                "event=network_default_quality action=apply profile=${profile.name.lowercase()} " +
                    "quality=${target.name}",
            )
        }
        changeQuality(target, persistSavedQuality = false, persistPlaybackState = true)
        setQualityText()
        refreshOpenQualityDialog()
    }

    private fun firstVideoQuality(): VideoQuality? = viewModel.qualities?.firstOrNull {
        it.name != AUTO_QUALITY && it.name != CHAT_ONLY_QUALITY &&
            it.name?.startsWith("audio", ignoreCase = true) != true
    }

    private fun findQuality(targetQualityString: String?) = viewModel.qualities?.networkVideoQuality(targetQualityString)

    fun changePlayerMode() {
        with(binding) {
            if (canEnterPictureInPicture()) {
                val resumeAutoHide = !controllerHideOnTouch && !controllerIsAnimating && controllerAutoHide && !binding.playerControls.progressBar.isPressed
                controllerHideOnTouch = true
                if (resumeAutoHide) hudVisibility.scheduleHide()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    requireActivity().packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) &&
                    requireContext().prefs().getBoolean(C.PLAYER_PICTURE_IN_PICTURE, true)
                ) {
                    setPipActions(pipPlaying, autoEnterEnabled = true)
                }
            } else {
                controllerHideOnTouch = false
                showController(force = true)
                updateProgress()
                requireView().keepScreenOn = true
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    requireActivity().packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
                ) {
                    setPipActions(pipPlaying, autoEnterEnabled = false)
                }
            }
        }
    }

    protected fun showOfflineStream() {
        if (videoType != STREAM || isLiveRewindActiveOrSwitching()) return
        clearPlayerError()
        viewModel.waitingForLiveStream.value = true
        updateKeepScreenOn()
        binding.streamOfflineImage.isVisible = true
        binding.bufferingIndicator.isVisible = false
        viewModel.loadStreamOfflineImage(
            requireArguments().getString(KEY_CHANNEL_ID),
            requireArguments().getString(KEY_CHANNEL_LOGIN),
        )
    }

    protected fun clearOfflineStream() {
        viewModel.waitingForLiveStream.value = false
        updateKeepScreenOn()
        binding.streamOfflineImage.isVisible = false
    }

    protected open fun isPlayerPlaying(): Boolean = false

    protected fun updateKeepScreenOn(isPlaying: Boolean = isPlayerPlaying()) {
        if (!isAdded || view == null) return
        requireView().keepScreenOn = (isPlaying && canEnterPictureInPicture()) ||
            (videoType == STREAM && viewModel.waitingForLiveStream.value)
    }

    protected fun showPlayerError(@StringRes message: Int, retry: (() -> Unit)? = null) {
        clearOfflineStream()
        binding.playerErrorText.setText(message)
        binding.playerErrorRetry.isVisible = retry != null
        binding.playerErrorRetry.setOnClickListener {
            clearPlayerError()
            retry?.invoke()
        }
        binding.playerErrorContainer.isVisible = true
        binding.playerErrorContainer.isFocusable = retry == null
        if (retry != null) {
            binding.playerErrorRetry.requestFocus()
        } else {
            binding.playerErrorContainer.requestFocus()
        }
    }

    protected fun clearPlayerError() {
        binding.playerErrorContainer.isVisible = false
        binding.playerErrorRetry.setOnClickListener(null)
    }

    private fun setInteractionLocked(
        locked: Boolean,
        force: Boolean = false,
    ) {
        if (!force && isInteractionLocked == locked) return

        isInteractionLocked = locked
        hudVisibility.setInteractionActive(locked)
        with(binding) {
            playerLayout.interactionUnlockView = playerControls.interactionLock
            playerControls.root.interactionUnlockView = playerControls.interactionLock
            playerControls.root.interactionLocked = locked
            playerLayout.interactionLocked = locked
            playerControls.interactionLock.setImageResource(
                if (locked) R.drawable.ic_hud_unlock
                else R.drawable.ic_hud_lock,
            )
            playerControls.interactionLock.contentDescription = getString(
                if (locked) R.string.player_unlock_controls
                else R.string.player_lock_controls,
            )
            playerControls.interactionLock.isEnabled = true
            playerControls.interactionLock.visibility = if (requireContext().isTelevision()) View.GONE else View.VISIBLE
            playerControls.root.removeCallbacks(controllerHideAction)

            if (locked) {
                (requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                    .hideSoftInputFromWindow(chatLayout.windowToken, 0)
                chatLayout.clearFocus()
                chatLayout.findViewById<RecyclerView>(R.id.recyclerView)?.stopScroll()
                showController(force = true)
            } else if (controllerAutoHide && controllerHideOnTouch && !playerControls.progressBar.isPressed) {
                hudVisibility.scheduleHide()
            }
            playerControls.root.refreshAvailability()
        }
        updateInteractionLockBackCallback()
    }

    private fun updateInteractionLockBackCallback() {
        interactionLockBackCallback?.remove()
        interactionLockBackCallback = null
        if (!isInteractionLocked || _binding == null) return

        interactionLockBackCallback = object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // Keep Back from accidentally dismissing the player while the
                // user has deliberately locked its controls.
            }
        }.also { callback ->
            requireActivity().onBackPressedDispatcher.addCallback(
                viewLifecycleOwner,
                callback,
            )
        }
    }

    private fun toggleController() {
        if (BuildConfig.DEBUG && !requireContext().isTelevision()) {
            if (hudVisibility.toggle()) {
                updateProgress()
            } else {
                hideController()
            }
            return
        }
        if (requireContext().isTelevision() || !controllerHideOnTouch) {
            hudVisibility.show(force = true)
            showController(force = true)
            updateProgress()
        } else if (hudVisibility.toggle()) {
            showController()
            updateProgress()
        } else {
            hideController()
        }
    }

    protected open fun onHudVisibilityChanged(visible: Boolean) {
        if (!visible) {
            stopLiveRewindTicker()
            stopStreamUptimeTicker()
            return
        }
        if (liveRewindVod != null && isLiveRewindEnabled()) {
            startLiveRewindTicker()
        }
        if (streamUptimeWasLive) startStreamUptimeTicker()
    }

    private fun scheduleControllerHide() {
        hudVisibility.scheduleHide()
    }

    private fun scheduleControllerHideAfterScrub() {
        binding.playerControls.root.post {
            if (view != null) {
                scheduleControllerHide()
            }
        }
    }

    protected fun showController(show: Boolean = true, force: Boolean = false) {
        if (!useController) return

        if (!show) {
            scheduleControllerHide()
            return
        }
        hudVisibility.show(force)
    }

    private fun hideController(force: Boolean = false) {
        if (requireContext().isTelevision() && !force) return

        hudVisibility.hide(force)
    }

    private fun showStatusBar() {
        WindowCompat.getInsetsController(
            requireActivity().window,
            requireActivity().window.decorView
        ).show(WindowInsetsCompat.Type.systemBars())
    }

    private fun hideStatusBar() {
        WindowCompat.getInsetsController(
            requireActivity().window,
            requireActivity().window.decorView
        ).hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun enableBackground() {
        backgroundVisible = true
        binding.playerBackground.setBackgroundColor(
            if (isPortrait) {
                backgroundColor ?: MaterialColors.getColor(binding.playerBackground, com.google.android.material.R.attr.colorSurface).also { backgroundColor = it }
            } else {
                Color.BLACK
            }
        )
        binding.playerBackground.isClickable = true
    }

    private fun disableBackground() {
        backgroundVisible = false
        binding.playerBackground.setBackgroundColor(Color.TRANSPARENT)
        binding.playerBackground.isClickable = false
    }

    private fun getHorizontalInsets(windowInsets: WindowInsetsCompat?): Int {
        return if (windowInsets != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && requireContext().prefs().getBoolean(C.PLAYER_ROUNDED_CORNER_PADDING, false)) {
                val rootWindowInsets = requireView().rootWindowInsets
                val topLeft = rootWindowInsets.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)
                val topRight = rootWindowInsets.getRoundedCorner(RoundedCorner.POSITION_TOP_RIGHT)
                val bottomLeft = rootWindowInsets.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_LEFT)
                val bottomRight = rootWindowInsets.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_RIGHT)
                val leftRadius = max(topLeft?.radius ?: 0, bottomLeft?.radius ?: 0)
                val rightRadius = max(topRight?.radius ?: 0, bottomRight?.radius ?: 0)
                if (requireContext().prefs().getBoolean(C.UI_DRAW_BEHIND_CUTOUTS, false)) {
                    leftRadius + rightRadius
                } else {
                    val cutoutInsets = windowInsets.getInsets(WindowInsetsCompat.Type.displayCutout())
                    max(cutoutInsets.left, leftRadius) + max(cutoutInsets.right, rightRadius)
                }
            } else {
                if (requireContext().prefs().getBoolean(C.UI_DRAW_BEHIND_CUTOUTS, false)) {
                    0
                } else {
                    val cutoutInsets = windowInsets.getInsets(WindowInsetsCompat.Type.displayCutout())
                    cutoutInsets.left + cutoutInsets.right
                }
            }
        } else 0
    }

    private fun getScaleValues(): Pair<Float, Float> {
        return if (isPortrait) {
            0.5f to 0.5f
        } else {
            0.3f to 0.325f
        }
    }

    /**
     * The close button is counter-scaled so it stays readable on the shrunken player.
     * That transform must only exist while minimized, so every state change funnels
     * through here instead of each caller resetting the pieces on its own.
     */
    private fun syncDismissButton() {
        val binding = _binding ?: return
        with(binding.dismissPlayer) {
            if (isMaximized) {
                visibility = View.GONE
                scaleX = 1f
                scaleY = 1f
                translationX = 0f
                translationY = 0f
            } else {
                visibility = View.VISIBLE
                applyMinimizedDismissButtonTransform()
            }
        }
    }

    private fun applyMinimizedDismissButtonTransform() {
        if (isMaximized) {
            return
        }

        val (minimizedScaleX, minimizedScaleY) = getScaleValues()
        binding.dismissPlayer.scaleX = 1f / minimizedScaleX
        binding.dismissPlayer.scaleY = 1f / minimizedScaleY

        val layoutParams = binding.dismissPlayer.layoutParams as? FrameLayout.LayoutParams ?: return
        if (binding.dismissPlayer.width == 0 || binding.dismissPlayer.height == 0) {
            return
        }

        val rightOverflow = (binding.dismissPlayer.width * (binding.dismissPlayer.scaleX - 1f) / 2f - layoutParams.marginEnd).coerceAtLeast(0f)
        val topOverflow = (binding.dismissPlayer.height * (binding.dismissPlayer.scaleY - 1f) / 2f - layoutParams.topMargin).coerceAtLeast(0f)
        binding.dismissPlayer.translationX = -rightOverflow
        binding.dismissPlayer.translationY = topOverflow
    }

    fun getIsPortrait() = isPortrait

    fun reloadEmotes() = chatFragment?.reloadEmotes()

    fun isActive() = chatFragment?.isActive()

    fun disconnect() = chatFragment?.disconnect()

    /** Explicit playback end, distinct from the Fragment/view becoming hidden. */
    protected fun releaseV2ChatSession() {
        chatFragment?.disconnect()
    }

    fun reconnect() = chatFragment?.reconnect()

    fun secondViewIsHidden() = !binding.chatLayout.isVisible && isMaximized

    fun canEnterPictureInPicture(): Boolean {
        val quality = if (viewModel.restoreQuality) {
            viewModel.previousQuality
        } else {
            viewModel.quality
        }
        return quality?.name != AUDIO_ONLY_QUALITY && quality?.name != CHAT_ONLY_QUALITY
    }

    private fun isInPictureInPicture(): Boolean = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> requireActivity().isInPictureInPictureMode
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O -> !useController && isMaximized
        else -> false
    }

    private fun pipChatEnabled(): Boolean =
        chatFragment?.supportsPipMode() == true &&
            !requireContext().isTelevision() &&
            requireContext().prefs().let { it.getBoolean(C.PLAYER_PIP_CHAT, true) && it.isChatEnabled() }

    fun showsReplayChatInPip(): Boolean = videoType == VIDEO && pipChat == PipChat.VISIBLE

    fun togglePipChat() {
        if (!isAdded || _binding == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            !requireActivity().isInPictureInPictureMode || pipChat == PipChat.UNAVAILABLE
        ) return
        pipChat = if (pipChatEnabled()) pipChat.toggled() else PipChat.UNAVAILABLE
        applyPictureInPictureChat()
        setPipActions(pipPlaying)
    }

    private fun refreshPipParams() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isAdded && _binding != null && !isInPictureInPicture()) {
            setPipActions(pipPlaying)
        }
    }

    /** Switches an already shrunk window between the chat layout and the video-only one. */
    private fun applyPictureInPictureChat() {
        if (pipChat == PipChat.VISIBLE) {
            setChatLayoutVisibility(View.VISIBLE)
            chatFragment?.setPipMode(true)
        } else if (pipChat == PipChat.HIDDEN || isPortrait) {
            setChatLayoutVisibility(View.GONE)
        } else {
            hideChatLayout()
        }
    }

    private fun buildPipActions(playing: Boolean): List<RemoteAction> {
        val context = requireContext()
        fun action(icon: Int, label: Int, requestCode: Int, intentAction: String): RemoteAction {
            val text = context.getString(label)
            return RemoteAction(
                Icon.createWithResource(context, icon), text, text,
                PendingIntent.getBroadcast(
                    context, requestCode, Intent(intentAction).setPackage(context.packageName),
                    PendingIntent.FLAG_IMMUTABLE,
                ),
            )
        }
        return listOfNotNull(
            action(
                R.drawable.baseline_audiotrack_black_24, R.string.audio_only,
                REQUEST_CODE_AUDIO_ONLY, MainActivity.INTENT_START_AUDIO_ONLY,
            ),
            action(
                if (playing) R.drawable.baseline_pause_black_48 else R.drawable.baseline_play_arrow_black_48,
                if (playing) R.string.pause else R.string.resume,
                REQUEST_CODE_PLAY_PAUSE, MainActivity.INTENT_PLAY_PAUSE_PLAYER,
            ),
            if (pipChat == PipChat.UNAVAILABLE) null else action(
                if (pipChat == PipChat.VISIBLE) R.drawable.ic_pip_chat_off else R.drawable.ic_settings_chat,
                if (pipChat == PipChat.VISIBLE) R.string.player_hide_chat else R.string.player_show_chat,
                REQUEST_CODE_TOGGLE_CHAT, MainActivity.INTENT_TOGGLE_PIP_CHAT,
            ),
        )
    }

    protected fun setPipActions(playing: Boolean, autoEnterEnabled: Boolean? = null) {
        if (clipWindow != null) return
        if (playing != pipPlaying) pipActions = null
        pipPlaying = playing
        // PiP resizing changes the reported orientation. Keep the entry policy until expansion.
        val isInPip = isInPictureInPicture()
        if (!isInPip) pipChat = initialPipChat(videoType, isPortrait, isMaximized, isChatOpen, pipChatEnabled())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            requireActivity().packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) &&
            requireContext().prefs().getBoolean(C.PLAYER_PICTURE_IN_PICTURE, true)
        ) {
            val builder = PictureInPictureParams.Builder().apply {
                // Buffering, layout and chat changes only need fresh PiP geometry and auto-entry.
                setActions(pipActions ?: buildPipActions(playing).also { pipActions = it })
                // Capture both source bounds before shrinking. The toggle must not measure the PiP window.
                if (!isInPip && binding.playerLayout.width > 0 && binding.playerLayout.height > 0) {
                    val video = binding.playerLayout
                    pipAspectRatio = Rational(video.width, video.height).takeIf { it.toFloat() in 0.42f..2.39f }
                    pipSourceRectHint = Rect().takeIf { video.getGlobalVisibleRect(it) && !it.isEmpty }
                    pipChatSourceRectHint = if (pipChat == PipChat.UNAVAILABLE) null else {
                        Rect().takeIf { binding.slidingLayout.getGlobalVisibleRect(it) && !it.isEmpty }?.apply {
                            bottom = minOf(bottom, top + width())
                        }
                    }
                }
                if (pipChat == PipChat.VISIBLE) {
                    setAspectRatio(PIP_CHAT_ASPECT_RATIO)
                    pipChatSourceRectHint?.let(::setSourceRectHint)
                } else {
                    pipAspectRatio?.let(::setAspectRatio)
                    pipSourceRectHint?.let(::setSourceRectHint)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setAutoEnterEnabled(autoEnterEnabled ?: (playing && canEnterPictureInPicture()))
                }
            }
            requireActivity().setPictureInPictureParams(builder.build())
        }
    }

    override fun onResume() {
        super.onResume()
        binding.playerControls.root.reloadProfile()
        if (videoType == PlaybackContract.STREAM) updateLiveRewindUi()
        if (requireContext().isTelevision() && !isPortrait) {
            applyTvChatPresentationForCurrentState(isChatOpen)
        } else if (!isPortrait) {
            applyPhoneChatPresentation(isChatOpen)
        }
        val isInPIPMode = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> requireActivity().isInPictureInPictureMode
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O -> !useController && isMaximized
            else -> false
        }
        if (isInPIPMode) {
            applyPictureInPictureChat()
            useController = false
        }
        if (streamUptimeWasLive) startStreamUptimeTicker()
    }

    private fun isLiveRewindEnabled(): Boolean =
        requireContext().prefs().getBoolean(C.PLAYER_LIVE_REWIND, true)

    protected fun isLiveRewindAvailable(): Boolean =
        videoType == PlaybackContract.STREAM &&
            isLiveRewindEnabled() &&
            !liveRewindStateSyncPending &&
            liveRewindVod != null

    protected fun prepareLiveRewind(
        requestedStreamId: String? = null,
        requestedStreamCreatedAt: String? = null,
    ) {
        if (!isLiveRewindEnabled() || videoType != PlaybackContract.STREAM) {
            stopLiveRewindTicker()
            liveRewindVod = null
            pausedLivePositionMs = null
            liveRewindStreamId = null
            liveRewindStreamCreatedAt = null
            liveRewindFrozenEdgeMs = null
            liveRewindStreamOffline = false
            pendingLiveSession = null
            updateLiveRewindUi()
            return
        }
        val currentStream = viewModel.stream.value
        val streamCreatedAt = requestedStreamCreatedAt
            ?: currentStream?.createdAt
            ?: requireArguments().getString(KEY_STARTED_AT)
        if (streamCreatedAt.isNullOrBlank()) {
            stopLiveRewindTicker()
            return
        }
        val streamId = requestedStreamId
            ?: currentStream?.id
            ?: requireArguments().getString(KEY_STREAM_ID)
        val generation = ++liveRewindSessionGeneration
        liveRewindStreamId = streamId
        liveRewindStreamCreatedAt = streamCreatedAt
        liveRewindStreamWasLive = true
        liveRewindStreamOffline = false
        liveRewindFrozenEdgeMs = null
        pausedLivePositionMs = null
        updateLiveRewindUi()
        liveRewindDiscoveryJob?.cancel()
        liveRewindDiscoveryJob = viewLifecycleOwner.lifecycleScope.launch {
            val channelId = requireArguments().getString(KEY_CHANNEL_ID)
            val channelLogin = requireArguments().getString(KEY_CHANNEL_LOGIN)
            repeat(2) { attempt ->
                if (attempt > 0) delay(20_000L)
                if (generation != liveRewindSessionGeneration || !isLiveRewindEnabled() || view == null || !isAdded) return@launch
                if (attempt > 0) {
                    val refreshedStream = viewModel.stream.value
                    if (!isSameLiveStreamSession(
                            expectedId = streamId,
                            expectedCreatedAt = streamCreatedAt,
                            actualId = refreshedStream?.id,
                            actualCreatedAt = refreshedStream?.createdAt,
                        )
                    ) return@launch
                }
                val vod = try {
                    viewModel.findCurrentRecordingVod(
                        channelId = channelId,
                        channelLogin = channelLogin,
                        streamCreatedAt = streamCreatedAt,
                        networkLibrary = requireContext().prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                        gqlHeaders = TwitchApiHelper.getGQLHeaders(requireContext(), true),
                    )
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    null
                }
                if (vod != null) {
                    if (generation != liveRewindSessionGeneration) return@launch
                    val ownerVodId = getLiveRewindVodId()
                    if (ownerVodId != null && ownerVodId != vod.id) {
                        goLive(
                            force = true,
                            onSuccess = {
                                if (generation == liveRewindSessionGeneration) applyLiveRewindVod(vod, generation)
                            },
                            onFailure = {
                                if (generation == liveRewindSessionGeneration) updateLiveRewindUi()
                            },
                        )
                    } else {
                        applyLiveRewindVod(vod, generation)
                    }
                    return@launch
                }
            }
            if (generation == liveRewindSessionGeneration) {
                stopLiveRewindTicker()
                updateLiveRewindUi()
            }
        }
    }

    private fun applyLiveRewindVod(vod: LiveRewindVod, generation: Long) {
        if (generation != liveRewindSessionGeneration || view == null || !isAdded) return
        liveRewindVod = vod
        liveRewindStreamOffline = false
        liveRewindSwitching = false
        pausedLivePositionMs = null
        viewLifecycleOwner.lifecycleScope.launch {
            val ownerVodId = getLiveRewindVodId()
            livePlaybackMode = when {
                ownerVodId == vod.id -> LivePlaybackMode.Rewound(vod.id)
                ownerVodId == null && liveRewindStateSyncPending -> livePlaybackMode
                else -> LivePlaybackMode.Live
            }
            updateLiveRewindUi()
            if (livePlaybackMode is LivePlaybackMode.Rewound) {
                startLiveRewindChat(getCurrentPosition() ?: 0L)
            }
            startLiveRewindTicker()
        }
    }

    @SuppressLint("RepeatOnLifecycleWrongUsage")
    private fun startLiveRewindTicker() {
        if (videoType != PlaybackContract.STREAM || !isLiveRewindEnabled() || liveRewindVod == null ||
            _binding?.playerControls?.root?.isVisible != true
        ) {
            stopLiveRewindTicker()
            return
        }
        if (liveRewindTickerJob?.isActive == true) return
        liveRewindTickerJob?.cancel()
        liveRewindTickerJob = viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    updateLiveRewindProgress()
                    delay(500L)
                }
            }
        }
    }

    private fun stopLiveRewindTicker() {
        liveRewindTickerJob?.cancel()
        liveRewindTickerJob = null
    }

    @SuppressLint("RepeatOnLifecycleWrongUsage")
    private fun startStreamUptimeTicker() {
        streamUptimeWasLive = true
        if (isLiveRewindAvailable()) {
            stopStreamUptimeTicker()
            return
        }
        val uptimeEnabled = requireContext().prefs().getBoolean(C.UI_UPTIME, true)
        if (!uptimeEnabled) hideStreamUptime()
        if (!uptimeEnabled || !isMaximized || !useController ||
            _binding?.playerControls?.root?.isVisible != true ||
            hudVisibility.state == PlayerHudVisibilityController.State.HIDDEN
        ) {
            stopStreamUptimeTicker()
            return
        }
        if (streamUptimeTickerJob?.isActive == true) return
        if (BuildConfig.DEBUG) Log.d("XtraUptimeTicker", "event=start")
        streamUptimeTickerJob = viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    updateStreamUptime()
                    delay(1_000L)
                }
            }
        }
    }

    private fun stopStreamUptimeTicker() {
        if (BuildConfig.DEBUG && streamUptimeTickerJob != null) Log.d("XtraUptimeTicker", "event=stop")
        streamUptimeTickerJob?.cancel()
        streamUptimeTickerJob = null
    }

    private fun streamStartedAt(): String? =
        viewModel.stream.value?.createdAt
            ?: requireArguments().getString(KEY_STARTED_AT)

    private fun currentStreamUptime(): String? {
        if (!requireContext().prefs().getBoolean(C.UI_UPTIME, true)) return null
        val start = streamStartedAt()
        if (start != parsedStreamStart) {
            parsedStreamStart = start
            parsedStreamStartMs = parseStreamStartedAtMs(start)
        }
        val startedAtMs = parsedStreamStartMs ?: return null
        return formatStreamUptime(startedAtMs, System.currentTimeMillis())
    }

    private fun hideStreamUptime() {
        val timeView = binding.playerControls.liveTimeGroup
        val wasVisible = timeView.isVisible
        setLiveIndicatorVisible(false)
        timeView.visibility = View.GONE
        timeView.text = null
        timeView.contentDescription = null
        timeView.setOnClickListener(null)
        timeView.isClickable = false
        timeView.isFocusable = false
        if (wasVisible) binding.playerControls.root.refreshAvailabilityIfChanged()
    }

    private fun setLiveIndicatorVisible(visible: Boolean, atLiveEdge: Boolean = true) {
        val timeView: TextView = _binding?.playerControls?.liveTimeGroup ?: return
        val muted = visible && !atLiveEdge
        if ((timeView.compoundDrawablesRelative[0] != null) == visible &&
            (timeView.tag == LIVE_DOT_MUTED_TAG) == muted
        ) return

        val indicator = if (visible) {
            timeView.context.getDrawable(R.drawable.bg_game_viewer_dot)?.mutate()?.also {
                if (muted) it.setTint(0x99FFFFFF.toInt())
            }
        } else {
            null
        }
        timeView.tag = if (muted) LIVE_DOT_MUTED_TAG else null
        timeView.setCompoundDrawablesRelativeWithIntrinsicBounds(indicator, null, null, null)
        timeView.compoundDrawablePadding = if (visible) {
            (4f * timeView.resources.displayMetrics.density).roundToInt()
        } else {
            0
        }
    }

    private fun updateStreamUptime() {
        if (videoType != PlaybackContract.STREAM) return
        if (BuildConfig.DEBUG) {
            Log.d("XtraUptimeTicker", "event=update hudVisible=${binding.playerControls.root.isVisible} enabled=${requireContext().prefs().getBoolean(C.UI_UPTIME, true)}")
        }
        if (isLiveRewindAvailable()) {
            stopStreamUptimeTicker()
            return
        }
        val uptime = currentStreamUptime()
        if (uptime == null) {
            hideStreamUptime()
            return
        }
        val timeView = binding.playerControls.liveTimeGroup
        val wasVisible = timeView.isVisible
        val timeText = getString(R.string.player_live_position, uptime, getString(R.string.player_live))
        setLiveIndicatorVisible(isPlaybackRequested())
        timeView.visibility = View.VISIBLE
        timeView.text = timeText
        timeView.contentDescription = getString(R.string.player_uptime, timeText)
        timeView.setOnClickListener(null)
        timeView.isClickable = false
        timeView.isFocusable = false
        if (!wasVisible) binding.playerControls.root.refreshAvailabilityIfChanged()
    }

    protected fun updateLiveRewindProgress() {
        val vod = liveRewindVod ?: return
        if (!isLiveRewindAvailable() || view == null) {
            pausedLivePositionMs = null
            renderedLiveRewindState = null
            setLiveIndicatorVisible(false)
            binding.playerControls.progressBar.visibility = View.GONE
            binding.playerControls.position.visibility = View.GONE
            binding.playerControls.duration.visibility = View.GONE
            binding.playerControls.liveTimeGroup.visibility = View.GONE
            binding.playerControls.liveTimeGroup.setOnClickListener(null)
            binding.playerControls.liveTimeGroup.isClickable = false
            binding.playerControls.liveTimeGroup.isFocusable = false
            binding.playerControls.duration.setOnClickListener(null)
            binding.playerControls.duration.isClickable = false
            binding.playerControls.duration.isFocusable = false
            return
        }
        // The controller is released while background playback continues.
        // A missing position during reconnect is unknown playback state, not a
        // user pause, so leave the paused-live state untouched until it returns.
        val playerPositionMs = getCurrentPosition() ?: return
        val currentStream = viewModel.stream.value
        val currentStreamId = currentStream?.id
        val currentStreamCreatedAt = currentStream?.createdAt
        if (currentStream != null) {
            liveRewindStreamWasLive = true
            val currentState = liveRewindSourceState()
            val recoveredState = currentState.recoverSession(
                LiveRewindSession(currentStreamId, currentStreamCreatedAt),
            )
            if (recoveredState != currentState) {
                liveRewindStreamOffline = recoveredState.offline
                liveRewindFrozenEdgeMs = recoveredState.frozenEdgeMs
                if (liveRewindTickerJob?.isActive != true) startLiveRewindTicker()
                updateLiveRewindUi()
                return
            }
        } else if (shouldMarkLiveStreamOffline(
                viewModel.streamStatusKnown.value,
                liveRewindStreamWasLive || streamUptimeWasLive,
                false,
            ) && !liveRewindStreamOffline) {
            onLiveStreamWentOffline()
            return
        }
        if (hasLiveStreamSessionChanged(
                oldId = liveRewindStreamId,
                oldCreatedAt = liveRewindStreamCreatedAt,
                newId = currentStreamId,
                newCreatedAt = currentStreamCreatedAt,
            ) && pendingLiveSession != LiveRewindSession(currentStreamId, currentStreamCreatedAt)
        ) {
            onLiveStreamSessionChanged(currentStreamId, currentStreamCreatedAt)
            return
        }
        val edgeMs = freezeLiveEdge(vod.predictedDurationMs(), liveRewindFrozenEdgeMs)
        val playbackRequested = isPlaybackRequested()
        if (shouldSeekToLiveAfterPausedLive(livePlaybackMode, playbackRequested, pausedLivePositionMs)) {
            pausedLivePositionMs = null
            seekToLivePosition(origin = "auto_resume_paused_live")
        }
        pausedLivePositionMs = liveRewindPausedPositionMs(
            mode = livePlaybackMode,
            edgeMs = edgeMs,
            playbackRequested = playbackRequested,
            existingPositionMs = pausedLivePositionMs,
        )
        val previewPositionMs = liveRewindScrubPositionMs ?: liveRewindTransitionPositionMs
        val displayedPositionMs = liveRewindTimelinePositionMs(
            mode = livePlaybackMode,
            edgeMs = edgeMs,
            playerPositionMs = playerPositionMs,
            scrubPositionMs = previewPositionMs,
            playbackRequested = playbackRequested,
            pausedLivePositionMs = pausedLivePositionMs,
        )
        val progressPositionMs = when {
            liveRewindScrubPositionMs != null -> null
            liveRewindTransitionPositionMs != null -> liveRewindTransitionPositionMs
            else -> displayedPositionMs
        }
        val isRewound = livePlaybackMode is LivePlaybackMode.Rewound
        val isLivePaused = livePlaybackMode is LivePlaybackMode.Live &&
            !playbackRequested &&
            previewPositionMs == null
        val isBehindLive = isRewound || isLivePaused || previewPositionMs != null
        val isAtLiveEdge = !isBehindLive &&
            !liveRewindStreamOffline &&
            !liveRewindSwitching &&
            !liveRewindReturningLive
        val liveUptime = if (isAtLiveEdge) currentStreamUptime() else null
        val positionTimeText = if (isBehindLive) {
            DateUtils.formatElapsedTime(displayedPositionMs / 1000L)
        } else {
            getString(R.string.player_live)
        }
        val timeText = if (isBehindLive) {
            getString(
                R.string.player_live_position,
                positionTimeText,
                getString(R.string.player_live),
            )
        } else if (liveUptime != null) {
            getString(R.string.player_live_position, liveUptime, getString(R.string.player_live))
        } else {
            getString(R.string.player_live)
        }
        val timeActionable = isRewound && !liveRewindStreamOffline
        val timeDescription = if (timeActionable) {
            getString(R.string.player_return_to_live)
        } else if (isBehindLive) {
            getString(R.string.player_position, timeText)
        } else if (liveUptime != null) {
            getString(R.string.player_uptime, timeText)
        } else {
            getString(R.string.player_live)
        }
        val next = LiveRewindRenderState(
            edgeMs = edgeMs,
            progressPositionMs = progressPositionMs,
            timeText = timeText,
            timeDescription = timeDescription,
            timeActionable = timeActionable,
            // The dot marks a live stream. It is red at the live edge and
            // muted while paused or behind live.
            liveIndicatorVisible = !liveRewindStreamOffline &&
                !liveRewindSwitching &&
                !liveRewindReturningLive,
            liveIndicatorAtEdge = isAtLiveEdge,
        )
        if (next == renderedLiveRewindState) {
            return
        }
        val previous = renderedLiveRewindState
        renderedLiveRewindState = next
        if (previous?.edgeMs != next.edgeMs) {
            binding.playerControls.progressBar.setDuration(next.edgeMs)
        }
        if (next.progressPositionMs != null && previous?.progressPositionMs != next.progressPositionMs) {
            binding.playerControls.progressBar.setPosition(next.progressPositionMs)
        }
        binding.playerControls.position.visibility = View.GONE
        binding.playerControls.duration.visibility = View.GONE
        binding.playerControls.liveTimeGroup.visibility = View.VISIBLE
        if (previous?.timeText != next.timeText) {
            binding.playerControls.liveTimeGroup.text = next.timeText
        }
        if (previous?.timeDescription != next.timeDescription) {
            binding.playerControls.liveTimeGroup.contentDescription = next.timeDescription
        }
        if (previous?.liveIndicatorVisible != next.liveIndicatorVisible ||
            previous?.liveIndicatorAtEdge != next.liveIndicatorAtEdge
        ) {
            setLiveIndicatorVisible(next.liveIndicatorVisible, next.liveIndicatorAtEdge)
        }
        if (previous?.timeActionable != next.timeActionable) {
            binding.playerControls.liveTimeGroup.setOnClickListener(
                if (next.timeActionable) returnToLiveClickListener else null,
            )
            binding.playerControls.liveTimeGroup.isClickable = next.timeActionable
            binding.playerControls.liveTimeGroup.isFocusable = next.timeActionable
            binding.playerControls.root.requestLayout()
        }
    }

    private fun shouldShowLiveSkipButtons(): Boolean =
        requireContext().prefs().getBoolean(C.PLAYER_LIVE_SKIP_BUTTONS, true) &&
            (requireContext().isTelevision() || isLiveRewindAvailable())

    private fun updateLiveRewindUi() {
        val showLiveTransport = shouldShowLiveSkipButtons()
        binding.playerControls.rewind.visibility = if (showLiveTransport) View.VISIBLE else View.GONE
        binding.playerControls.fastForward.visibility = if (showLiveTransport) View.VISIBLE else View.GONE
        if (!isLiveRewindAvailable()) {
            cancelLiveTapSeek()
            pausedLivePositionMs = null
            renderedLiveRewindState = null
            setLiveRewindTimelineLayout(false)
            binding.playerControls.progressBar.visibility = View.GONE
            binding.playerControls.position.visibility = View.GONE
            binding.playerControls.duration.visibility = View.GONE
            setLiveIndicatorVisible(false)
            binding.playerControls.liveTimeGroup.visibility = View.GONE
            binding.playerControls.liveTimeGroup.setOnClickListener(null)
            binding.playerControls.liveTimeGroup.isClickable = false
            binding.playerControls.liveTimeGroup.isFocusable = false
            binding.playerControls.duration.setOnClickListener(null)
            binding.playerControls.duration.isClickable = false
            binding.playerControls.duration.isFocusable = false
            binding.playerControls.duration.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, null, null)
            refreshHudLayout()
            return
        }
        setLiveRewindTimelineLayout(true)
        binding.playerControls.progressBar.visibility = View.VISIBLE
        binding.playerControls.progressBar.setPlayedColor(
            requireContext().getColor(R.color.channel_points_reward_default),
        )
        binding.playerControls.progressBar.setScrubberColor(
            requireContext().getColor(R.color.channel_points_reward_default),
        )
        updateLiveRewindProgress()
        refreshHudLayout()
    }

    private fun showLiveRewindPreview(positionMs: Long) {
        renderedLiveRewindState = null
        setLiveIndicatorVisible(false)
        val edgeMs = currentLiveEdgeMs()
        val previewPositionMs = positionMs.coerceIn(0L, edgeMs)
        val previewPositionTimeText = if (previewPositionMs >= edgeMs) {
            getString(R.string.player_live)
        } else {
            DateUtils.formatElapsedTime(previewPositionMs / 1000L)
        }
        val timeText = if (previewPositionMs >= edgeMs) {
            getString(R.string.player_live)
        } else {
            getString(
                R.string.player_live_position,
                previewPositionTimeText,
                getString(R.string.player_live),
            )
        }
        binding.playerControls.position.visibility = View.GONE
        binding.playerControls.duration.visibility = View.GONE
        binding.playerControls.liveTimeGroup.visibility = View.VISIBLE
        binding.playerControls.liveTimeGroup.text = timeText
        binding.playerControls.liveTimeGroup.contentDescription = getString(
            R.string.player_position,
            timeText,
        )
        binding.playerControls.timelineContent.setLiveRewindPreview(
            text = timeText,
            fraction = if (edgeMs > 0L) previewPositionMs.toFloat() / edgeMs else 1f,
        )
        binding.playerControls.progressBar.setPosition(previewPositionMs)
    }

    private fun liveTapSeekZoneForEvent(event: MotionEvent): LiveTapSeekZone? {
        if (!isMaximized || requireContext().isTelevision() || (!isPortrait && event.y <= 100f) ||
            binding.playerLayout.width <= 0 || event.x < 0f || event.x >= binding.playerLayout.width
        ) {
            return null
        }
        return liveTapSeekZone(event.x, binding.playerLayout.width)
    }

    private fun handleLiveTapSeekDoubleTap(direction: LiveTapSeekDirection): Boolean {
        if (!isMaximized || requireContext().isTelevision()) {
            return false
        }
        return handleLiveRewindSeek(direction, LIVE_TAP_SEEK_STEP_MS)
    }

    protected fun handleLiveTransportSeek(
        direction: LiveTapSeekDirection,
        stepMs: Long,
    ): Boolean {
        return handleLiveRewindSeek(direction, stepMs)
    }

    protected fun transportSeekIncrementMs(direction: LiveTapSeekDirection): Long {
        val key = if (direction == LiveTapSeekDirection.BACKWARD) C.PLAYER_REWIND else C.PLAYER_FORWARD
        val seconds = requireContext().prefs().getString(key, "10")?.toLongOrNull() ?: 10L
        return seconds.coerceAtLeast(0L).coerceAtMost(Long.MAX_VALUE / 1_000L) * 1_000L
    }

    protected fun handleTransportSeekFallback(
        currentPlayer: Player,
        direction: LiveTapSeekDirection,
        stepMs: Long,
    ): Boolean {
        val commands = currentPlayer.availableCommands
        val nativeCommand = if (direction == LiveTapSeekDirection.BACKWARD) {
            Player.COMMAND_SEEK_BACK
        } else {
            Player.COMMAND_SEEK_FORWARD
        }
        val blockedReason = if (videoType == PlaybackContract.STREAM) {
            when {
                liveRewindStreamOffline -> "offline"
                liveRewindSwitching || liveRewindReturningLive -> "transition"
                else -> null
            }
        } else {
            null
        }
        val durationMs = currentPlayer.duration.takeUnless { it == Media3C.TIME_UNSET || it < 0L }
        val currentPositionMs = currentPlayer.currentPosition.takeIf { it >= 0L }
        val seekInItemAvailable = commands.contains(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
        val decision = transportSeekDecision(
            nativeSeekAvailable = commands.contains(nativeCommand),
            currentItemAvailable = currentPlayer.currentMediaItem != null,
            seekInCurrentMediaItemAvailable = seekInItemAvailable,
            seekable = currentPlayer.isCurrentMediaItemSeekable,
            blockedReason = blockedReason,
            currentPositionMs = currentPositionMs,
            durationMs = durationMs,
            direction = direction,
            stepMs = stepMs,
        )
        if (decision == TransportSeekDecision.UseNativeCommand) return false

        val rejectionReason = (decision as? TransportSeekDecision.Rejected)?.reason
        val targetPositionMs = (decision as? TransportSeekDecision.SeekTo)?.positionMs
        if (targetPositionMs != null && targetPositionMs != currentPositionMs) {
            currentPlayer.seekTo(targetPositionMs)
        }
        if (BuildConfig.DEBUG) {
            Log.d(
                "PlaybackLifecycle",
                "event=transport_seek_fallback_${if (rejectionReason == null) "handled" else "rejected"} " +
                    "direction=${if (direction == LiveTapSeekDirection.BACKWARD) "back" else "forward"} " +
                    "reason=${rejectionReason ?: "same_item_seek"} " +
                    "seekBackAvailable=${commands.contains(Player.COMMAND_SEEK_BACK)} " +
                    "seekForwardAvailable=${commands.contains(Player.COMMAND_SEEK_FORWARD)} " +
                    "seekInItemAvailable=$seekInItemAvailable seekable=${currentPlayer.isCurrentMediaItemSeekable} " +
                    "itemToken=${diagnosticToken(currentPlayer.currentMediaItem?.mediaId)} " +
                    "positionMs=${currentPositionMs ?: -1L} targetMs=${targetPositionMs ?: -1L} " +
                    "durationMs=${durationMs ?: -1L} playWhenReady=${currentPlayer.playWhenReady}",
            )
        }
        return true
    }

    private fun handleLiveRewindSeek(
        direction: LiveTapSeekDirection,
        stepMs: Long,
    ): Boolean {
        if (!isLiveRewindAvailable() || liveRewindStreamOffline || liveRewindSwitching || liveRewindReturningLive) {
            return false
        }
        val edgeMs = currentLiveEdgeMs()
        if (edgeMs <= 0L) return false
        val playbackRequested = isPlaybackRequested()
        pausedLivePositionMs = liveRewindPausedPositionMs(
            mode = livePlaybackMode,
            edgeMs = edgeMs,
            playbackRequested = playbackRequested,
            existingPositionMs = pausedLivePositionMs,
        )
        val playerPositionMs = getCurrentPosition() ?: if (livePlaybackMode is LivePlaybackMode.Live) {
            edgeMs
        } else {
            return false
        }
        val currentPositionMs = liveRewindTimelinePositionMs(
            mode = livePlaybackMode,
            edgeMs = edgeMs,
            playerPositionMs = playerPositionMs,
            scrubPositionMs = liveRewindTransitionPositionMs,
            playbackRequested = playbackRequested,
            pausedLivePositionMs = pausedLivePositionMs,
        )
        val target = liveTapSeekAccumulator.addTap(currentPositionMs, edgeMs, direction, stepMs)
        liveRewindScrubPositionMs = target.positionMs
        showController(force = true)
        showLiveRewindPreview(target.positionMs)
        showLiveTapSeekFeedback(direction, target)
        binding.playerControls.root.removeCallbacks(liveTapSeekCommitAction)
        binding.playerControls.root.postDelayed(liveTapSeekCommitAction, LIVE_TAP_SEEK_DEBOUNCE_MS)
        return true
    }

    private fun commitLiveTapSeek() {
        val requestedTarget = liveTapSeekAccumulator.takePendingTarget() ?: return
        liveRewindScrubPositionMs = null
        hideLiveRewindPreview()
        if (!isLiveRewindAvailable() || liveRewindStreamOffline || liveRewindSwitching || liveRewindReturningLive) {
            updateLiveRewindProgress()
            return
        }
        val edgeMs = currentLiveEdgeMs()
        val vod = liveRewindVod ?: return
        val targetMs = requestedTarget.positionMs.coerceIn(0L, edgeMs)
        if (shouldReturnToLiveAfterLiveTap(requestedTarget, edgeMs)) {
            seekToCurrentLiveEdge()
        } else {
            playRecordingVodAt(vod, targetMs)
        }
        scheduleControllerHideAfterScrub()
    }

    private fun cancelLiveTapSeek() {
        binding.playerControls.root.removeCallbacks(liveTapSeekCommitAction)
        binding.liveTapSeekFeedbackOverlay.removeCallbacks(liveTapSeekFeedbackHideAction)
        liveTapSeekAccumulator.clear()
        liveTapSeekDoubleTapState.reset()
        liveRewindScrubPositionMs = null
        hideLiveTapSeekFeedback()
    }

    private fun showLiveTapSeekFeedback(
        direction: LiveTapSeekDirection,
        target: LiveTapSeekTarget,
    ) {
        val feedbackDirection = liveTapSeekFeedbackDirection(target, direction)
        val feedback = if (feedbackDirection == LiveTapSeekDirection.BACKWARD) {
            binding.liveTapSeekBackwardFeedback
        } else {
            binding.liveTapSeekForwardFeedback
        }
        val otherFeedback = if (feedbackDirection == LiveTapSeekDirection.BACKWARD) {
            binding.liveTapSeekForwardFeedback
        } else {
            binding.liveTapSeekBackwardFeedback
        }
        otherFeedback.animate().cancel()
        otherFeedback.visibility = View.GONE
        feedback.animate().cancel()
        feedback.visibility = View.VISIBLE
        feedback.alpha = 0f
        feedback.scaleX = 0.82f
        feedback.scaleY = 0.82f
        val seconds = (abs(target.effectiveDeltaMs) / 1000L).toInt()
        val label = if (target.atLiveEdge) {
            getString(R.string.player_live_tap_seek_live)
        } else if (feedbackDirection == LiveTapSeekDirection.BACKWARD) {
            getString(R.string.player_live_tap_seek_back, seconds)
        } else {
            getString(R.string.player_live_tap_seek_forward, seconds)
        }
        if (feedbackDirection == LiveTapSeekDirection.BACKWARD) {
            binding.liveTapSeekBackwardLabel.text = label
        } else {
            binding.liveTapSeekForwardLabel.text = label
        }
        feedback.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(150L)
            .start()
        binding.liveTapSeekFeedbackOverlay.removeCallbacks(liveTapSeekFeedbackHideAction)
        binding.liveTapSeekFeedbackOverlay.postDelayed(
            liveTapSeekFeedbackHideAction,
            LIVE_TAP_SEEK_FEEDBACK_HIDE_DELAY_MS,
        )
    }

    private fun hideLiveTapSeekFeedback() {
        binding.liveTapSeekBackwardFeedback.animate().cancel()
        binding.liveTapSeekForwardFeedback.animate().cancel()
        binding.liveTapSeekBackwardFeedback.visibility = View.GONE
        binding.liveTapSeekForwardFeedback.visibility = View.GONE
    }

    private fun onLiveRewindScrubFinished(positionMs: Long) {
        val vod = liveRewindVod ?: return
        val edgeMs = currentLiveEdgeMs()
        val targetMs = positionMs.coerceIn(0L, edgeMs)
        if (shouldReturnToLive(targetMs, edgeMs)) {
            seekToCurrentLiveEdge()
        } else {
            playRecordingVodAt(vod, targetMs)
        }
    }

    private fun seekToCurrentLiveEdge() {
        if (shouldSeekToLiveAfterLiveTarget(livePlaybackMode, true)) {
            pausedLivePositionMs = null
            seekToLivePosition(origin = "user_timeline")
        } else {
            goLive()
        }
    }

    private fun playRecordingVodAt(vod: LiveRewindVod, targetMs: Long) {
        if (!liveRewindSwitching && livePlaybackMode is LivePlaybackMode.Rewound &&
            (livePlaybackMode as LivePlaybackMode.Rewound).vodId == vod.id
        ) {
            if (liveRewindTransitionPositionMs != null) liveRewindTransitionPositionMs = targetMs
            seek(targetMs)
            chatFragment?.updatePosition(targetMs)
            updateLiveRewindProgress()
            return
        }
        if (liveRewindSwitchJob?.isActive == true && !liveRewindReturningLive) {
            liveRewindPendingVodId = vod.id
            liveRewindPendingTargetMs = targetMs
            liveRewindTransitionPositionMs = targetMs
            updateLiveRewindProgress()
            return
        }
        liveRewindPendingVodId = null
        liveRewindPendingTargetMs = null
        liveRewindTransitionPositionMs = targetMs
        updateLiveRewindProgress()
        val previousPlaybackMode = livePlaybackMode
        liveRewindDiscoveryJob?.cancel()
        startLiveRewindSwitch(
            vod = vod,
            targetMs = targetMs,
            previousPlaybackMode = previousPlaybackMode,
            startSource = { startLiveRewind(vod, targetMs) },
        )
    }

    private fun startLiveRewindSwitch(
        vod: LiveRewindVod,
        targetMs: Long,
        previousPlaybackMode: LivePlaybackMode,
        startSource: suspend () -> Boolean,
        onFailure: (() -> Unit)? = null,
        refreshReplayChat: Boolean = true,
    ) {
        val generation = ++liveRewindSwitchGeneration
        liveRewindSwitchJob?.cancel()
        liveRewindReturningLive = false
        liveRewindSwitching = true
        liveRewindTransitionPositionMs = targetMs
        updateLiveRewindProgress()
        liveRewindSwitchJob = viewLifecycleOwner.lifecycleScope.launch {
            val success = try {
                startSource()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (generation != liveRewindSwitchGeneration) return@launch
            liveRewindSwitching = false
            if (!success) {
                liveRewindTransitionPositionMs = null
                livePlaybackMode = previousPlaybackMode
                updateLiveRewindUi()
                onFailure?.invoke()
                reapplyPendingNetworkDefaultQuality()
                return@launch
            }
            val pendingTarget = liveRewindPendingTargetMs
                .takeIf { liveRewindPendingVodId == vod.id }
            liveRewindPendingVodId = null
            liveRewindPendingTargetMs = null
            livePlaybackMode = LivePlaybackMode.Rewound(vod.id)
            onLiveRewindSourceSettled()
            pausedLivePositionMs = null
            if (refreshReplayChat) {
                startLiveRewindChat(targetMs)
            } else {
                chatFragment?.updatePosition(getCurrentPosition() ?: targetMs)
            }
            pendingTarget?.let {
                seek(it)
                chatFragment?.updatePosition(it)
            }
            updateLiveRewindUi()
            // Direct playlists can bind before the switch settles, with no later catalog callback.
            reapplyPendingNetworkDefaultQuality()
        }
    }

    protected fun enterLiveRewindChat(positionMs: Long) {
        liveRewindVod?.let { vod ->
            chatFragment?.enterVideoReplay(vod.id, vod.createdAt, positionMs)
        }
    }

    private fun goLive() {
        goLive(force = false)
    }

    private fun goLive(
        force: Boolean,
        onSuccess: (() -> Unit)? = null,
        onFailure: (() -> Unit)? = null,
    ) {
        if (liveRewindReturningLive || (!force && livePlaybackMode is LivePlaybackMode.Live && !liveRewindSwitching)) return
        onLiveRewindReturningToLive()
        val generation = ++liveRewindSwitchGeneration
        liveRewindSwitchJob?.cancel()
        liveRewindPendingVodId = null
        liveRewindPendingTargetMs = null
        liveRewindReturningLive = true
        liveRewindSwitching = true
        liveRewindSwitchJob = viewLifecycleOwner.lifecycleScope.launch {
            val success = returnToLivePlayback()
            if (generation != liveRewindSwitchGeneration) return@launch
            liveRewindSwitching = false
            liveRewindReturningLive = false
            if (success) {
                liveRewindTransitionPositionMs = null
                livePlaybackMode = LivePlaybackMode.Live
                onLiveRewindSourceSettled()
                pausedLivePositionMs = null
                chatFragment?.returnToLiveChat()
                val newSession = commitPendingLiveSession()
                if (newSession != null) {
                    prepareLiveRewind(newSession.id, newSession.createdAt)
                } else {
                    updateLiveRewindUi()
                    onSuccess?.invoke()
                }
            } else {
                if (onFailure != null) {
                    onFailure()
                } else {
                    updateLiveRewindUi()
                    Snackbar.make(
                        binding.playerBackground,
                        R.string.connection_error,
                        Snackbar.LENGTH_LONG,
                    ).setAction(R.string.retry, retryGoLiveClickListener).show()
                }
            }
            reapplyPendingNetworkDefaultQuality()
        }
    }

    private fun currentLiveEdgeMs(): Long = liveRewindVod?.predictedDurationMs()?.let {
        freezeLiveEdge(it, liveRewindFrozenEdgeMs)
    }
        ?: 0L

    private fun hideLiveRewindPreview() {
        setLiveIndicatorVisible(false)
        binding.playerControls.position.visibility = View.GONE
        binding.playerControls.duration.visibility = View.GONE
        binding.playerControls.liveTimeGroup.visibility = View.GONE
        binding.playerControls.timelineContent.clearLiveRewindPreview()
    }

    protected fun onLiveStreamWentOffline() {
        if (view == null) return
        cancelLiveTapSeek()
        streamUptimeWasLive = false
        stopLiveRewindTicker()
        val liveEdgeMs = liveRewindVod?.predictedDurationMs()
        if (liveEdgeMs == null) {
            stopStreamUptimeTicker()
            hideStreamUptime()
            return
        }
        val state = liveRewindSourceState().streamEnded(
            liveEdgeMs,
        )
        liveRewindStreamOffline = state.offline
        liveRewindFrozenEdgeMs = state.frozenEdgeMs
        stopStreamUptimeTicker()
        updateLiveRewindProgress()
    }

    private fun setLiveRewindTimelineLayout(enabled: Boolean) {
        binding.playerControls.root.setLiveRewindEnabled(enabled)
    }

    private fun onLiveStreamSessionChanged(newStreamId: String?, newCreatedAt: String?) {
        if (!hasLiveStreamSessionChanged(
                oldId = liveRewindStreamId,
                oldCreatedAt = liveRewindStreamCreatedAt,
                newId = newStreamId,
                newCreatedAt = newCreatedAt,
            )
        ) return
        cancelLiveTapSeek()
        ++liveRewindSessionGeneration
        liveRewindDiscoveryJob?.cancel()
        if (livePlaybackMode is LivePlaybackMode.Rewound) {
            val frozenPendingState = liveRewindSourceState().observeNewSessionWhileRewound(
                session = LiveRewindSession(newStreamId, newCreatedAt),
                frozenEdgeMs = currentLiveEdgeMs(),
            )
            pendingLiveSession = frozenPendingState.pendingSession
            liveRewindStreamOffline = frozenPendingState.offline
            liveRewindFrozenEdgeMs = frozenPendingState.frozenEdgeMs
            updateLiveRewindUi()
            goLive(force = true)
        } else {
            val state = liveRewindSourceState().observeSession(
                LiveRewindSession(newStreamId, newCreatedAt),
            )
            val session = state.committedSession ?: return
            pendingLiveSession = null
            liveRewindStreamId = session.id
            liveRewindStreamCreatedAt = session.createdAt
            liveRewindStreamOffline = false
            liveRewindFrozenEdgeMs = null
            liveRewindVod = null
            pausedLivePositionMs = null
            prepareLiveRewind(session.id, session.createdAt)
        }
    }

    protected open fun onLiveRewindPlaybackError(error: PlaybackException? = null): Boolean {
        if (livePlaybackMode is LivePlaybackMode.Rewound) {
            goLive()
            return true
        }
        return false
    }

    protected fun returnToLiveAfterRewindFailure() {
        if (isLiveRewindActiveOrSwitching()) goLive(force = true)
    }

    override fun initialize() {
        if (isMaximized) {
            if (clipWindow == null) (activity as? MainActivity)?.onPlayerEnteredPlayback(isLive = videoType == STREAM)
        }
        if (requireArguments().getString(KEY_TYPE) != OFFLINE_VIDEO) {
            viewModel.isFollowingChannel(
                requireContext().tokenPrefs().getString(C.USER_ID, null),
                requireArguments().getString(KEY_CHANNEL_ID),
                requireArguments().getString(KEY_CHANNEL_LOGIN),
                requireContext().prefs().getString(C.UI_FOLLOW_BUTTON, "0")?.toIntOrNull() ?: 0,
                requireContext().prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                TwitchApiHelper.getGQLHeaders(requireContext(), true),
                TwitchApiHelper.getHelixHeaders(requireContext()),
            )
            if (videoType == VIDEO) {
                val videoId = requireArguments().getString(KEY_VIDEO_ID)
                if (!videoId.isNullOrBlank() && (requireContext().prefs().getBoolean(C.PLAYER_GAMES_BUTTON, true) || requireContext().prefs().getBoolean(C.PLAYER_MENU_GAMES, false))) {
                    viewModel.loadGamesList(
                        videoId,
                        requireContext().prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                        TwitchApiHelper.getGQLHeaders(requireContext()),
                    )
                }
            }
        }
    }

    protected fun startPlayer() {
        viewModel.started = true
        when (videoType) {
            STREAM -> {
                viewModel.useCustomProxy = requireContext().prefs().getBoolean(C.PLAYER_STREAM_PROXY, false)
                viewModel.customStreamProxyIndex = 0
                loadStream()
                viewModel.loadStreamInfo(
                    channelId = requireArguments().getString(KEY_CHANNEL_ID),
                    channelLogin = requireArguments().getString(KEY_CHANNEL_LOGIN),
                    viewerCount = requireArguments().getInt(KEY_VIEWER_COUNT).takeIf { it != -1 },
                    loop = !requireContext().prefs().isChatEnabled() || isLiveRewindEnabled(),
                    networkLibrary = requireContext().prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                    helixHeaders = TwitchApiHelper.getHelixHeaders(requireContext()),
                    gqlHeaders = TwitchApiHelper.getGQLHeaders(requireContext()),
                    refreshForLiveRewind = isLiveRewindEnabled(),
                )
                prepareLiveRewind()
            }
            VIDEO -> {
                val args = requireArguments()
                if (args.getBoolean(KEY_IGNORE_SAVED_POSITION)) {
                    val offset = args.getLong(KEY_OFFSET, -1L)
                        .takeIf { it >= 0L }
                        ?: 0L
                    args.putBoolean(KEY_IGNORE_SAVED_POSITION, false)
                    args.putLong(KEY_OFFSET, -1L)
                    playVideo(offset)
                } else if (requireContext().prefs().getBoolean(C.PLAYER_USE_VIDEO_POSITIONS, true)) {
                    val id = args.getString(KEY_VIDEO_ID)?.toLongOrNull()
                    if (id != null) {
                        val fallbackPosition = args.getLong(KEY_RESTORED_POSITION, -1L)
                            .takeIf { it >= 0L }
                        viewModel.getVideoPosition(id, fallbackPosition)
                    } else {
                        playVideo(0)
                    }
                } else {
                    playVideo(0)
                }
            }
            CLIP -> {
                viewModel.loadClip(
                    networkLibrary = requireContext().prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                    gqlHeaders = TwitchApiHelper.getGQLHeaders(requireContext()),
                    id = requireArguments().getString(KEY_CLIP_ID),
                )
            }
            OFFLINE_VIDEO -> {
                if (requireContext().prefs().getBoolean(C.PLAYER_USE_VIDEO_POSITIONS, true)) {
                    val fallbackPosition = requireArguments().getLong(KEY_RESTORED_POSITION, -1L)
                        .takeIf { it >= 0L }
                    viewModel.getOfflineVideoPosition(
                        requireArguments().getInt(KEY_OFFLINE_VIDEO_ID),
                        fallbackPosition,
                    )
                } else {
                    viewLifecycleOwner.lifecycleScope.launch {
                        viewModel.savedOfflineVideoPosition.value = 0
                    }
                }
            }
        }
    }

    protected fun attachToExistingPlaybackSession(controller: MediaController) {
        restoredPlaybackController = controller
        viewModel.started = true
        when (videoType) {
            STREAM -> {
                viewModel.useCustomProxy = requireContext().prefs().getBoolean(C.PLAYER_STREAM_PROXY, false)
                viewModel.loadStreamInfo(
                    channelId = requireArguments().getString(KEY_CHANNEL_ID),
                    channelLogin = requireArguments().getString(KEY_CHANNEL_LOGIN),
                    viewerCount = requireArguments().getInt(KEY_VIEWER_COUNT).takeIf { it != -1 },
                    loop = !requireContext().prefs().isChatEnabled() || isLiveRewindEnabled(),
                    networkLibrary = requireContext().prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                    helixHeaders = TwitchApiHelper.getHelixHeaders(requireContext()),
                    gqlHeaders = TwitchApiHelper.getGQLHeaders(requireContext()),
                    refreshForLiveRewind = isLiveRewindEnabled(),
                )
                prepareLiveRewind()
            }
            VIDEO -> {
                val videoId = requireArguments().getString(KEY_VIDEO_ID)
                val videoUrl = requireArguments().getString(KEY_URL)
                if (videoId.isNullOrBlank() && !videoUrl.isNullOrBlank()) {
                    val isAudioOnly = androidx.media3.common.C.TRACK_TYPE_VIDEO in
                        controller.trackSelectionParameters.disabledTrackTypes
                    configureDirectVideoQualities(
                        videoUrl = videoUrl,
                        currentUri = controller.currentMediaItem?.localConfiguration?.uri?.toString(),
                        preserveCurrentQuality = true,
                        audioOnly = isAudioOnly,
                    )
                } else if (!videoId.isNullOrBlank() && viewModel.qualities.isNullOrEmpty()) {
                    val source = controller.currentMediaItem?.localConfiguration?.uri?.toString() ?: return
                    val attached = viewModel.vodRequests.attachPreview(
                        requireArguments().getString(KEY_VIDEO_ANIMATED_PREVIEW),
                        requireArguments().getString(KEY_VIDEO_TYPE),
                        source,
                        decodePlaybackQualities(xtraModule.json, requireArguments().getString(KEY_RESTORED_QUALITIES)),
                    ) ?: return
                    viewModel.qualities = attached.first
                    viewModel.quality = attached.second
                    viewModel.updateQualities = false
                    viewModel.restoredQualityBootstrapConsumed = true
                }
            }
            CLIP -> {
                viewModel.loadClip(
                    networkLibrary = requireContext().prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                    gqlHeaders = TwitchApiHelper.getGQLHeaders(requireContext()),
                    id = requireArguments().getString(KEY_CLIP_ID),
                )
            }
            OFFLINE_VIDEO -> {
                val isAudioOnly = androidx.media3.common.C.TRACK_TYPE_VIDEO in
                    controller.trackSelectionParameters.disabledTrackTypes
                val qualities = listOf(
                    VideoQuality(SOURCE_QUALITY, url = requireArguments().getString(KEY_URL)),
                    VideoQuality(AUDIO_ONLY_QUALITY),
                )
                viewModel.qualities = qualities
                viewModel.updateQualities = false
                val restoredQuality = restorePlaybackQuality(qualities)
                viewModel.quality = if (isAudioOnly) qualities.last() else qualities.first()
                if (!isAudioOnly) restoredQuality?.let { viewModel.quality = it }
                changePlayerMode()
                setQualityText()
            }
        }
    }

    private fun loadStream() {
        requireArguments().getString(KEY_CHANNEL_LOGIN)?.let { channelLogin ->
            val proxyUrls = StreamPreloadPolicy.customStreamProxyUrls(
                requireContext().prefs().getString(C.PLAYER_PROXY_URL, ""), channelLogin,
            )
            if (viewModel.useCustomProxy && proxyUrls.isNotEmpty()) {
                startStream(proxyUrls.first())
            } else {
                if (viewModel.useCustomProxy) {
                    viewModel.useCustomProxy = false
                }
                viewModel.loadStreamResult(channelLogin)
            }
        }
    }

    protected fun hasValidatedInternet(): Boolean {
        val context = context ?: return false
        val connectivityManager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val capabilities = connectivityManager.getNetworkCapabilities(connectivityManager.activeNetwork)
        return capabilities != null &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    protected fun playVideo(playbackPosition: Long?, stillFailed: (() -> Boolean)? = null) {
        val request = viewModel.vodRequests.begin(playbackPosition, stillFailed)
        if (stillFailed == null) {
            if (videoType == VIDEO) viewModel.pendingVodStartupPositionMs = playbackPosition ?: 0L
            viewModel.playbackPosition = playbackPosition
        }
        val videoId = requireArguments().getString(KEY_VIDEO_ID)
        val directVideoUrl = requireArguments().getString(KEY_URL)
        if (videoId.isNullOrBlank() && !directVideoUrl.isNullOrBlank()) {
            val url = configureDirectVideoQualities(directVideoUrl)
            startVideo(url ?: directVideoUrl, playbackPosition, multivariantPlaylist = true)
            return
        }
        if (!videoId.isNullOrBlank()) {
            val qualities = viewModel.vodRequests.previewQualities(
                request,
                requireArguments().getString(KEY_VIDEO_ANIMATED_PREVIEW),
                requireArguments().getString(KEY_VIDEO_TYPE),
            )
            if (qualities.isNotEmpty()) {
                val restored = when {
                    viewModel.restoredQualityBootstrapConsumed -> viewModel.quality?.name
                    requireArguments().getBoolean(KEY_RESTORED_PLAYBACK) ->
                        decodePlaybackQuality(xtraModule.json, requireArguments().getString(KEY_RESTORED_QUALITY))?.name ?: AUTO_QUALITY
                    else -> null
                }
                val selected = viewModel.vodRequests.selectPreview(qualities, startupQualityName(), restored)
                if (selected != null) {
                    viewModel.shouldRetry = true
                    viewModel.playlistUrl = null
                    viewModel.qualities = qualities
                    viewModel.updateQualities = false
                    restorePlaybackQuality(qualities)
                    viewModel.quality = selected
                    viewModel.restoredQualityBootstrapConsumed = true
                    startVideo(selected.url, playbackPosition, multivariantPlaylist = false)
                    return
                }
            }
        }
        viewModel.loadVideo(
            request = request,
            networkLibrary = requireContext().prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
            gqlHeaders = TwitchApiHelper.getGQLHeaders(requireContext(), requireContext().prefs().getBoolean(C.TOKEN_INCLUDE_TOKEN_VIDEO, true)),
            videoId = videoId,
            playerType = requireContext().prefs().getString(C.TOKEN_PLAYER_TYPE_VIDEO, "channel_home_live"),
            supportedCodecs = requireContext().prefs().getString(C.TOKEN_SUPPORTED_CODECS, "av1,h265,h264"),
        )
    }

    protected fun configureDirectVideoQualities(
        videoUrl: String,
        currentUri: String? = null,
        preserveCurrentQuality: Boolean = false,
        audioOnly: Boolean = false,
        qualityMetadata: List<VideoQuality>? = null,
        preferredQualityName: String? = null,
    ): String? {
        val directVideoQuality = parseTwitchDirectVideoUrl(videoUrl)
        val template = directVideoQuality?.template
            ?: videoUrl.removeSuffix("/chunked/index-dvr.m3u8")
        val querySuffix = directVideoQuality?.querySuffix.orEmpty()
        val metadataQualities = qualityMetadata?.takeIf { it.isNotEmpty() }?.mapNotNull { metadata ->
            val name = metadata.name ?: return@mapNotNull null
            val rendition = resolveTwitchDirectRendition(name, metadata.frameRate) ?: return@mapNotNull null
            VideoQuality(
                name,
                metadata.codecs,
                metadata.bitrate,
                "$template/$rendition/index-dvr.m3u8$querySuffix",
                metadata.frameRate,
            )
        }?.takeIf { it.isNotEmpty() }
        val qualities = metadataQualities ?: TwitchApiHelper.defaultQualityList.map { quality ->
            val name = if (quality == "chunked") "source" else quality
            VideoQuality(name, url = "$template/$quality/index-dvr.m3u8$querySuffix")
        }.sortedByDescending { it.bitrate }
            .sortedByDescending {
                it.name?.substringAfter("p", "")?.takeWhile { value -> value.isDigit() }?.toIntOrNull()
            }
            .sortedByDescending {
                it.name?.substringBefore("p", "")?.takeWhile { value -> value.isDigit() }?.toIntOrNull()
            }
            .toMutableList()
            .apply {
                find { it.name.equals("source", ignoreCase = true) }?.let { source ->
                    remove(source)
                    add(0, VideoQuality(SOURCE_QUALITY, source.codecs, source.bitrate, source.url))
                }
                val audio = find { it.name?.startsWith("audio", ignoreCase = true) == true }
                audio?.let(::remove)
                add(VideoQuality(AUDIO_ONLY_QUALITY, audio?.codecs, audio?.bitrate, audio?.url))
            }
        viewModel.qualities = qualities
        if (videoType == STREAM) bindQualityCatalogToCurrentSource(currentUri ?: videoUrl)
        viewModel.updateQualities = false
        val restoredQuality = restorePlaybackQuality(qualities)
        val preferredQuality = preferredQualityName?.let { name ->
            qualities.find { it.name.equals(name, ignoreCase = true) }
        }
        viewModel.quality = when {
            preserveCurrentQuality && preferredQuality?.url == currentUri -> preferredQuality
            preserveCurrentQuality && audioOnly -> qualities.find { it.name == AUDIO_ONLY_QUALITY }
            preserveCurrentQuality -> currentUri?.let { uri -> qualities.find { it.url == uri } }
            else -> null
        } ?: restoredQuality
            ?: directVideoQuality?.qualityName?.let { qualityName ->
                qualities.find { it.name.equals(qualityName, ignoreCase = true) }
            }
            ?: qualities.firstOrNull()
        changePlayerMode()
        setQualityText()
        refreshOpenQualityDialog()
        return viewModel.quality?.url
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        pipActions = null
        with(binding) {
            isPortrait = newConfig.orientation == Configuration.ORIENTATION_PORTRAIT
            if (!requireArguments().getString(KEY_VIDEO_ID).isNullOrBlank()) {
                clipWindow?.bindVideoAction(watchVideo, isPortrait && supportsChat)
            }
            isChatOpen = shouldChatBeOpenForCurrentOrientation()
            if (isMaximized) {
                enableBackground()
            } else {
                disableBackground()
            }
            val isInPIPMode = when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> requireActivity().isInPictureInPictureMode
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.O -> !useController && isMaximized
                else -> false
            }
            if (!isInPIPMode) {
                (requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(chatLayout.windowToken, 0)
                chatLayout.clearFocus()
                initLayout()
                refreshPlayerControls()
                binding.playerControls.root.refreshAvailability()
                hideTvSecondaryActions()
                refreshHudLayout()
                if (isInteractionLocked) {
                    setInteractionLocked(true, force = true)
                }
                refreshPipParams()
            }
            (childFragmentManager.findFragmentByTag("closeOnPip") as? PlayerSettingsDialog?)?.dismiss()
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean) {
        if (isInPictureInPictureMode) {
            (childFragmentManager.findFragmentByTag(AlternateStreamsNoticeDialog.TAG) as? AlternateStreamsNoticeDialog)?.dismiss()
            swipeGestureController?.endSession(restoreBrightness = true)
        }
        with(binding) {
            if (isInPictureInPictureMode) {
                // PiP can be requested during the minimize/maximize animation. Stop it
                // before normalizing the player or its end frame can shrink the video
                // inside the system-sized PiP window.
                slidingLayout.animate().cancel()
                if (!isMaximized) {
                    isMaximized = true
                    requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, backPressedCallback)
                    if (videoType == STREAM) chatFragment?.toggleBackPressedCallback(true)
                }
                slidingLayout.translationX = 0f
                slidingLayout.translationY = 0f
                slidingLayout.scaleX = 1f
                slidingLayout.scaleY = 1f
                enableBackground()
                syncDismissButton()
                applyPictureInPictureChat()
                useController = false
                hideController(force = true)
                // player dialog
                (childFragmentManager.findFragmentByTag("closeOnPip") as? BottomSheetDialogFragment)?.dismiss()
                // player chat message dialog
                (chatFragment?.childFragmentManager?.findFragmentByTag("messageDialog") as? BottomSheetDialogFragment)?.dismiss()
                (chatFragment?.childFragmentManager?.findFragmentByTag("replyDialog") as? BottomSheetDialogFragment)?.dismiss()
                (chatFragment?.childFragmentManager?.findFragmentByTag("imageDialog") as? BottomSheetDialogFragment)?.dismiss()
                if (clipWindow == null) (activity as? MainActivity)?.onPlayerEnteredPlayback(isLive = videoType == STREAM)
            } else {
                chatFragment?.setPipMode(false)
                if (isPortrait) setChatLayoutVisibility(if (isChatOpen) View.VISIBLE else View.GONE)
                updatePortraitShowChatButton()
                if (clipWindow == null) (activity as? MainActivity)?.onPlayerEnteredPlayback(isLive = videoType == STREAM)
                useController = true
                refreshPipParams()
            }
        }
    }

    override fun onStop() {
        if (activity?.isChangingConfigurations != true) {
            swipeGestureController?.endSession(restoreBrightness = true)
        }
        super.onStop()
        _binding?.let {
            hudVisibility.onScrubStop()
            it.playerControls.root.removeCallbacks(controllerHideAction)
            hideController(force = true)
        }
    }

    protected fun savePosition() {
        when (videoType) {
            VIDEO -> {
                if (requireContext().prefs().getBoolean(C.PLAYER_USE_VIDEO_POSITIONS, true)) {
                    requireArguments().getString(KEY_VIDEO_ID)?.toLongOrNull()?.let { id ->
                        getCurrentPosition()?.let { position ->
                            viewModel.saveVideoPosition(id, position)
                        }
                    }
                }
            }
            OFFLINE_VIDEO -> {
                if (requireContext().prefs().getBoolean(C.PLAYER_USE_VIDEO_POSITIONS, true)) {
                    getCurrentPosition()?.let { position ->
                        viewModel.saveOfflineVideoPosition(requireArguments().getInt(KEY_OFFLINE_VIDEO_ID), position)
                    }
                }
            }
        }
    }

    fun minimize() {
        clipWindow?.let { it.dismiss(); return }
        if (!isAdded || view == null) return
        if (requireContext().isTelevision()) {
            (activity as? MainActivity)?.closePlayer() ?: close()
            return
        }
        swipeGestureController?.endSession(restoreBrightness = true)
        with(binding) {
            val wasMaximized = isMaximized
            isMaximized = false
            dismissPlayer.visibility = View.VISIBLE
            if (wasMaximized) {
                (activity as? MainActivity)?.onPlayerReturnedToBrowsing(
                    playerStillOpen = true,
                    minimizedChannel = if (videoType == STREAM) arguments?.getString(KEY_CHANNEL_LOGIN) else null,
                )
            }
            if (videoType == STREAM) chatFragment?.toggleBackPressedCallback(false)
            backPressedCallback.remove()
            useController = false
            hideController(true)
            refreshPipParams()
            fun animate() {
                // A tap can maximize again before this deferred animation runs.
                if (isMaximized || view == null) return
                val (minimizedScaleX, minimizedScaleY) = getScaleValues()
                applyMinimizedDismissButtonTransform()
                val windowInsets = ViewCompat.getRootWindowInsets(requireView())
                val insets = windowInsets?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                val keyboardInsets = windowInsets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom?.let { if (it > 0) it - (insets?.bottom ?: 0) else it } ?: 0
                val scaledXDiff = (slidingLayout.width * (1f - minimizedScaleX)) / 2
                val scaledYDiff = (slidingLayout.height * (1f - minimizedScaleY)) / 2
                val navBarHeight = requireView().rootView.findViewById<LinearLayout>(R.id.navBarContainer)?.height?.takeIf { it > 0 }?.let { it - keyboardInsets } ?: (insets?.bottom ?: 0)
                val playerWidth = if (isPortrait) {
                    playerLayout.width
                } else {
                    slidingLayout.width - getHorizontalInsets(windowInsets)
                }
                val newX = slidingLayout.width - (insets?.right ?: 0) - (playerWidth * minimizedScaleX) - (TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 20F, resources.displayMetrics) * minimizedScaleX)
                val newY = slidingLayout.height - navBarHeight - (playerLayout.height * minimizedScaleY) - (TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 30F, resources.displayMetrics) * minimizedScaleY)
                slidingLayout.animate().apply {
                    translationX(0f - scaledXDiff - ((insets?.left ?: 0) * minimizedScaleX) + newX)
                    translationY(0f - scaledYDiff - ((insets?.top ?: 0) * minimizedScaleY) + newY)
                    scaleX(minimizedScaleX)
                    scaleY(minimizedScaleY)
                    setDuration(250L)
                    setListener(
                        object : AnimatorListenerAdapter() {
                            override fun onAnimationStart(animation: Animator) {
                                isAnimating = true
                                if (view != null) {
                                    disableBackground()
                                }
                            }

                            override fun onAnimationEnd(animation: Animator) {
                                isAnimating = false
                                setListener(null)
                                if (view != null) {
                                    syncDismissButton()
                                    refreshPipParams()
                                }
                                activePointerId = -1
                            }
                        }
                    )
                    start()
                }
            }
            if (isPortrait) {
                setChatLayoutVisibility(View.GONE)
                slidingLayout.doOnLayout {
                    animate()
                }
            } else {
                showStatusBar()
                hideChatLayout()
                slidingLayout.doOnPreDraw {
                    animate()
                }
                val activity = requireActivity()
                activity.lifecycleScope.launch {
                    delay(500.milliseconds)
                    activity.applyAppOrientation()
                }
            }
        }
    }

    fun maximize(showControls: Boolean = false) {
        with(binding) {
            isMaximized = true
            syncDismissButton()
            if (clipWindow == null) (activity as? MainActivity)?.onPlayerEnteredPlayback(isLive = videoType == STREAM)
            requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, backPressedCallback)
            if (videoType == STREAM) chatFragment?.toggleBackPressedCallback(true)
            useController = true
            if (showControls || !controllerHideOnTouch) {
                showController(force = true)
                updateProgress()
            }
            refreshPlayerHudLayout()
            if (isPortrait) {
                setChatLayoutVisibility(if (isChatOpen) View.VISIBLE else View.GONE)
            } else {
                hideStatusBar()
                if (isChatOpen) {
                    showChatLayout()
                }
            }
            slidingLayout.post { refreshPipParams() }
            slidingLayout.animate().apply {
                translationX(0f)
                translationY(0f)
                scaleX(1f)
                scaleY(1f)
                setDuration(250L)
                setListener(
                    object : AnimatorListenerAdapter() {
                        override fun onAnimationStart(animation: Animator) {
                            isAnimating = true
                        }

                        override fun onAnimationEnd(animation: Animator) {
                            isAnimating = false
                            setListener(null)
                            if (view != null) {
                                enableBackground()
                                syncDismissButton()
                                refreshPipParams()
                            }
                            activePointerId = -1
                        }
                    }
                )
                start()
            }
        }
    }

    fun showDownloadDialog() {
        if (viewModel.loaded.value) {
            when (videoType) {
                STREAM -> {
                    val qualities = getQualities()?.map { it.second }?.filter { !it.url.isNullOrBlank() }
                    DownloadDialog.newStreamInstance(
                        id = requireArguments().getString(KEY_STREAM_ID),
                        channelId = requireArguments().getString(KEY_CHANNEL_ID),
                        channelLogin = requireArguments().getString(KEY_CHANNEL_LOGIN),
                        channelName = requireArguments().getString(KEY_CHANNEL_NAME),
                        channelImage = requireArguments().getString(KEY_CHANNEL_IMAGE),
                        gameId = requireArguments().getString(KEY_GAME_ID),
                        gameSlug = requireArguments().getString(KEY_GAME_SLUG),
                        gameName = requireArguments().getString(KEY_GAME_NAME),
                        title = requireArguments().getString(KEY_TITLE),
                        thumbnail = requireArguments().getString(KEY_THUMBNAIL),
                        createdAt = requireArguments().getString(KEY_STARTED_AT),
                        qualityNames = qualities?.map { it.name.toString() }?.toTypedArray(),
                        qualityCodecs = qualities?.map { it.codecs.toString() }?.toTypedArray(),
                        qualityBitrates = qualities?.map { it.bitrate.toString() }?.toTypedArray(),
                        qualityUrls = qualities?.map { it.url.toString() }?.toTypedArray(),
                    ).show(childFragmentManager, null)
                }
                VIDEO -> {
                    downloadVideo()
                }
                CLIP -> {
                    val qualities = viewModel.qualities?.filter { !it.url.isNullOrBlank() }
                    DownloadDialog.newClipInstance(
                        id = requireArguments().getString(KEY_CLIP_ID),
                        channelId = requireArguments().getString(KEY_CHANNEL_ID),
                        channelLogin = requireArguments().getString(KEY_CHANNEL_LOGIN),
                        channelName = requireArguments().getString(KEY_CHANNEL_NAME),
                        channelImage = requireArguments().getString(KEY_CHANNEL_IMAGE),
                        gameId = requireArguments().getString(KEY_GAME_ID),
                        gameSlug = requireArguments().getString(KEY_GAME_SLUG),
                        gameName = requireArguments().getString(KEY_GAME_NAME),
                        title = requireArguments().getString(KEY_TITLE),
                        thumbnail = requireArguments().getString(KEY_THUMBNAIL),
                        createdAt = requireArguments().getString(KEY_CREATED_AT),
                        durationSeconds = requireArguments().getInt(KEY_DURATION_SECONDS),
                        videoId = requireArguments().getString(KEY_VIDEO_ID),
                        videoOffsetSeconds = requireArguments().getInt(KEY_VIDEO_OFFSET_SECONDS),
                        videoCreatedAt = requireArguments().getString(KEY_VIDEO_CREATED_AT),
                        qualityNames = qualities?.map { it.name.toString() }?.toTypedArray(),
                        qualityCodecs = qualities?.map { it.codecs.toString() }?.toTypedArray(),
                        qualityBitrates = qualities?.map { it.bitrate.toString() }?.toTypedArray(),
                        qualityUrls = qualities?.map { it.url.toString() }?.toTypedArray(),
                    ).show(childFragmentManager, null)
                }
            }
        }
    }

    fun onSleepTimerChanged(durationMs: Long, hours: Int, minutes: Int, lockScreen: Boolean) {
        if (durationMs > 0L) {
            Toast.makeText(
                requireContext(),
                when {
                    hours == 0 -> getString(
                        R.string.playback_will_stop,
                        resources.getQuantityString(R.plurals.minutes, minutes, minutes)
                    )
                    minutes == 0 -> getString(
                        R.string.playback_will_stop,
                        resources.getQuantityString(R.plurals.hours, hours, hours)
                    )
                    else -> getString(
                        R.string.playback_will_stop_hours_minutes,
                        resources.getQuantityString(R.plurals.hours, hours, hours),
                        resources.getQuantityString(R.plurals.minutes, minutes, minutes)
                    )
                },
                Toast.LENGTH_LONG
            ).show()
        } else if (((activity as? MainActivity)?.getSleepTimerTimeLeft() ?: 0) > 0L) {
            Toast.makeText(requireContext(), R.string.timer_canceled, Toast.LENGTH_LONG).show()
        }
        if (lockScreen != requireContext().prefs().getBoolean(C.SLEEP_TIMER_LOCK, false)) {
            requireContext().prefs().edit { putBoolean(C.SLEEP_TIMER_LOCK, lockScreen) }
        }
        (activity as? MainActivity)?.setSleepTimer(durationMs)
    }

    override fun onChange(requestCode: Int, index: Int, text: CharSequence, tag: String?, tag2: String?) {
        when (requestCode) {
            REQUEST_CODE_QUALITY -> {
                if (!isQualityCatalogCurrent()) {
                    refreshOpenQualityDialog(loading = true)
                    ensureQualities {}
                    return
                }
                val selectedQuality = viewModel.qualities?.getOrNull(index)
                    ?.takeIf { it.name == tag && it.url == tag2 } ?: return
                changeQuality(selectedQuality)
                changePlayerMode()
                setQualityText()
            }
            REQUEST_CODE_SPEED -> {
                requireContext().prefs().getString(C.PLAYER_SPEED_LIST, "0.25\n0.5\n0.75\n1.0\n1.25\n1.5\n1.75\n2.0\n3.0\n4.0\n8.0")?.split("\n")?.let { speeds ->
                    speeds.getOrNull(index)?.toFloatOrNull()?.let { speed ->
                        setPlaybackSpeed(speed)
                        requireContext().prefs().edit { putFloat(C.PLAYER_SPEED, speed) }
                        (childFragmentManager.findFragmentByTag("closeOnPip") as? PlayerSettingsDialog?)?.setSpeed(speed.toString())
                    }
                }
            }
        }
    }

    protected fun getStreamArguments(item: Stream, tapElapsedMs: Long? = null): Bundle {
        return Bundle().apply {
            putString(KEY_TYPE, STREAM)
            putString(KEY_STREAM_ID, item.id)
            putString(KEY_CHANNEL_ID, item.channelId)
            putString(KEY_CHANNEL_LOGIN, item.channelLogin)
            putString(KEY_CHANNEL_NAME, item.channelName)
            putString(KEY_CHANNEL_IMAGE, item.channelImage)
            putString(KEY_GAME_ID, item.gameId)
            putString(KEY_GAME_SLUG, item.gameSlug)
            putString(KEY_GAME_NAME, item.gameName)
            putString(KEY_TITLE, item.title)
            putString(KEY_THUMBNAIL, item.thumbnail)
            putString(KEY_STARTED_AT, item.createdAt)
            putInt(KEY_VIEWER_COUNT, item.viewerCount ?: -1)
            tapElapsedMs?.let { putLong(KEY_TAP_ELAPSED_MS, it) }
        }
    }

    protected fun getVideoArguments(
        item: Video,
        offset: Long?,
        ignoreSavedPosition: Boolean,
        videoUrl: String? = null,
    ): Bundle {
        return Bundle().apply {
            putString(KEY_TYPE, VIDEO)
            putString(KEY_VIDEO_ID, item.id)
            putString(KEY_URL, videoUrl)
            putString(KEY_CHANNEL_ID, item.channelId)
            putString(KEY_CHANNEL_LOGIN, item.channelLogin)
            putString(KEY_CHANNEL_NAME, item.channelName)
            putString(KEY_CHANNEL_IMAGE, item.channelImage)
            putString(KEY_GAME_ID, item.gameId)
            putString(KEY_GAME_SLUG, item.gameSlug)
            putString(KEY_GAME_NAME, item.gameName)
            putString(KEY_TITLE, item.title)
            putString(KEY_THUMBNAIL, item.thumbnail)
            putString(KEY_CREATED_AT, item.createdAt)
            putInt(KEY_DURATION_SECONDS, item.durationSeconds ?: 0)
            putString(KEY_VIDEO_TYPE, item.type)
            putString(KEY_VIDEO_ANIMATED_PREVIEW, item.animatedPreviewURL)
            putLong(KEY_OFFSET, offset ?: -1L)
            putBoolean(KEY_IGNORE_SAVED_POSITION, ignoreSavedPosition)
        }
    }

    protected fun getClipArguments(item: Clip): Bundle {
        return Bundle().apply {
            putString(KEY_TYPE, CLIP)
            putString(KEY_CLIP_ID, item.id)
            putString(KEY_CHANNEL_ID, item.channelId)
            putString(KEY_CHANNEL_LOGIN, item.channelLogin)
            putString(KEY_CHANNEL_NAME, item.channelName)
            putString(KEY_PROFILE_IMAGE_URL, item.channelImageURL)
            putString(KEY_CHANNEL_IMAGE, item.channelImage)
            putString(KEY_GAME_ID, item.gameId)
            putString(KEY_GAME_SLUG, item.gameSlug)
            putString(KEY_GAME_NAME, item.gameName)
            putString(KEY_TITLE, item.title)
            putString(KEY_THUMBNAIL, item.thumbnail)
            putString(KEY_CREATED_AT, item.createdAt)
            putInt(KEY_DURATION_SECONDS, item.durationSeconds ?: 0)
            putString(KEY_VIDEO_ID, item.videoId)
            putInt(KEY_VIDEO_OFFSET_SECONDS, item.videoOffsetSeconds ?: -1)
            putString(KEY_VIDEO_CREATED_AT, item.videoCreatedAt)
            putString(KEY_VIDEO_ANIMATED_PREVIEW, item.videoAnimatedPreviewURL)
        }
    }

    protected fun getOfflineVideoArguments(item: OfflineVideo): Bundle {
        return Bundle().apply {
            putString(KEY_TYPE, OFFLINE_VIDEO)
            putInt(KEY_OFFLINE_VIDEO_ID, item.id)
            putString(KEY_CLIP_ID, item.clipId)
            putString(KEY_URL, item.url)
            putString(KEY_CHAT_URL, item.chatUrl)
            putString(KEY_CHANNEL_ID, item.channelId)
            putString(KEY_CHANNEL_LOGIN, item.channelLogin)
            putString(KEY_CHANNEL_NAME, item.channelName)
            putString(KEY_CHANNEL_IMAGE, item.channelLogo)
            putString(KEY_GAME_ID, item.gameId)
            putString(KEY_GAME_SLUG, item.gameSlug)
            putString(KEY_GAME_NAME, item.gameName)
            putString(KEY_TITLE, item.name)
            putString(KEY_CREATED_AT, item.uploadDate?.toString())
            putString(KEY_VIDEO_CREATED_AT, item.videoCreatedAt)
        }
    }

    override fun onDestroyView() {
        viewModel.vodRequests.detach()
        pipActions = null
        pipChatPreferenceListener?.let { context?.prefs()?.unregisterOnSharedPreferenceChangeListener(it) }
        pipChatPreferenceListener = null
        swipeGestureController?.release(restoreBrightness = activity?.isChangingConfigurations != true)
        swipeGestureController = null
        interactionLockBackCallback?.remove()
        interactionLockBackCallback = null
        _binding?.playerLayout?.interactionLocked = false
        _binding?.playerLayout?.interactionUnlockView = null
        _binding?.playerControls?.root?.interactionLocked = false
        _binding?.playerControls?.root?.interactionUnlockView = null
        phoneChatOverlayGesture?.detach()
        phoneChatOverlayGesture = null
        _binding?.let { cancelLiveTapSeek() }
        _binding?.playerControls?.root?.let { root ->
            pendingTvFocusRequest?.let(root::removeCallbacks)
            root.removeCallbacks(controllerHideAction)
        }
        pendingTvFocusRequest = null
        renderedLiveRewindState = null
        velocityTracker?.recycle()
        velocityTracker = null
        if (clipWindow == null) xtraModule.liveCaptionManager.resetForPlaybackTransition()
        loadedChannelAvatarUrl = null
        liveRewindDiscoveryJob?.cancel()
        liveRewindDiscoveryJob = null
        liveCaptionModelVerificationJob?.cancel()
        liveCaptionModelVerificationJob = null
        stopLiveRewindTicker()
        stopStreamUptimeTicker()
        streamUptimeWasLive = false
        liveRewindScrubPositionMs = null
        liveRewindTransitionPositionMs = null
        pausedLivePositionMs = null
        liveRewindSwitchGeneration++
        liveRewindSwitchJob?.cancel()
        liveRewindSwitchJob = null
        liveRewindSwitching = false
        liveRewindReturningLive = false
        liveRewindPendingVodId = null
        liveRewindPendingTargetMs = null
        super.onDestroyView()
        _binding = null
    }

    companion object {
        private const val CHAT_RULES_DIALOG_TAG = "playerChatRules"
        private const val LIVE_DOT_MUTED_TAG = "live_dot_muted"
        // A 16:9 video takes 56% of this window, leaving the rest for compact chat.
        private val PIP_CHAT_ASPECT_RATIO = Rational(1, 1)
        private const val CONTROLLER_ANIMATION_DURATION_MS = 250L
        private const val CONTROLLER_AUTO_HIDE_DELAY_MS = 3_000L
        protected const val AUTO_QUALITY = "auto"
        protected const val SOURCE_QUALITY = "source"
        protected const val AUDIO_ONLY_QUALITY = "audio_only"
        protected const val CHAT_ONLY_QUALITY = "chat_only"

        private const val REQUEST_CODE_QUALITY = 0
        private const val REQUEST_CODE_SPEED = 1
        private const val REQUEST_CODE_AUDIO_ONLY = 2
        private const val REQUEST_CODE_PLAY_PAUSE = 3
        private const val REQUEST_CODE_TOGGLE_CHAT = 4

        internal const val STREAM = "stream"
        internal const val VIDEO = "video"
        internal const val CLIP = "clip"
        internal const val OFFLINE_VIDEO = "offlineVideo"

        protected const val KEY_TYPE = "type"
        protected const val KEY_STREAM_ID = "streamId"
        protected const val KEY_VIDEO_ID = "videoId"
        protected const val KEY_CLIP_ID = "clipId"
        protected const val KEY_OFFLINE_VIDEO_ID = "offlineVideoId"
        protected const val KEY_URL = "url"
        protected const val KEY_CHAT_URL = "chatUrl"
        protected const val KEY_CHANNEL_ID = "channelId"
        protected const val KEY_CHANNEL_LOGIN = "channelLogin"
        protected const val KEY_CHANNEL_NAME = "channelName"
        protected const val KEY_PROFILE_IMAGE_URL = "profileImageUrl"
        protected const val KEY_CHANNEL_IMAGE = "channelImage"
        protected const val KEY_GAME_ID = "gameId"
        protected const val KEY_GAME_SLUG = "gameSlug"
        protected const val KEY_GAME_NAME = "gameName"
        protected const val KEY_TITLE = "title"
        protected const val KEY_THUMBNAIL = "thumbnail"
        protected const val KEY_STARTED_AT = "startedAt"
        protected const val KEY_CREATED_AT = "createdAt"
        protected const val KEY_VIEWER_COUNT = "viewerCount"
        protected const val KEY_DURATION_SECONDS = "durationSeconds"
        protected const val KEY_VIDEO_TYPE = "videoType"
        protected const val KEY_VIDEO_OFFSET_SECONDS = "videoOffsetSeconds"
        protected const val KEY_VIDEO_CREATED_AT = "videoCreatedAt"
        protected const val KEY_VIDEO_ANIMATED_PREVIEW = "videoAnimatedPreview"
        protected const val KEY_RESTORED_PLAYBACK = "restoredPlayback"
        protected const val KEY_RESTORED_PAUSED = "restoredPaused"
        protected const val KEY_RESTORED_POSITION = "restoredPosition"
        protected const val KEY_RESTORED_QUALITIES = "restoredQualities"
        protected const val KEY_RESTORED_QUALITY = "restoredQuality"
        protected const val KEY_RESTORED_PREVIOUS_QUALITY = "restoredPreviousQuality"
        protected const val KEY_RESTORED_QUALITY_RESTORE = "restoredQualityRestore"
        protected const val KEY_OFFSET = "offset"
        protected const val KEY_IGNORE_SAVED_POSITION = "ignoreSavedPosition"
        protected const val KEY_TAP_ELAPSED_MS = "tapElapsedMs"
    }
}




