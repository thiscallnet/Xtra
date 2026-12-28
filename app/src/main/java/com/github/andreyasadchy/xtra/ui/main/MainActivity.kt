package com.github.andreyasadchy.xtra.ui.main

import android.Manifest
import android.app.ActivityOptions
import android.app.PictureInPictureParams
import android.app.admin.DevicePolicyManager
import android.content.pm.ActivityInfo
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Rect
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.os.ext.SdkExtensions
import android.util.Log
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.appcompat.widget.Toolbar
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.content.res.use
import androidx.core.os.LocaleListCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.FragmentTransaction
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.withStarted
import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.fragment.NavHostFragment
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import kotlinx.coroutines.CancellationException
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.BuildConfig
import com.github.andreyasadchy.xtra.databinding.ActivityMainBinding
import com.github.andreyasadchy.xtra.databinding.MainNavigationRailBinding
import com.github.andreyasadchy.xtra.model.ui.Clip
import com.github.andreyasadchy.xtra.model.ui.DropStreamFilter
import com.github.andreyasadchy.xtra.model.ui.OfflineVideo
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.model.ui.Video
import com.github.andreyasadchy.xtra.repository.auth.AuthSessionMaintenanceState
import com.github.andreyasadchy.xtra.ui.channel.ChannelPagerFragmentDirections
import com.github.andreyasadchy.xtra.ui.common.Scrollable
import com.github.andreyasadchy.xtra.ui.download.StreamDownloadService
import com.github.andreyasadchy.xtra.ui.download.VideoDownloadService
import com.github.andreyasadchy.xtra.ui.game.GamePagerFragmentDirections
import com.github.andreyasadchy.xtra.ui.games.GamesFragmentDirections
import com.github.andreyasadchy.xtra.ui.login.TwitchWebLoginActivity
import com.github.andreyasadchy.xtra.ui.account.AccountActivity
import com.github.andreyasadchy.xtra.ui.appearance.ActivityBackgroundController
import com.github.andreyasadchy.xtra.ui.appearance.AppearanceRepository
import com.github.andreyasadchy.xtra.ui.appearance.makeBackdropAwareChrome
import com.github.andreyasadchy.xtra.ui.search.SearchPagerFragment
import com.github.andreyasadchy.xtra.ui.tv.TvRemoteKeyHandler
import com.github.andreyasadchy.xtra.ui.main.MainViewModel.Companion.MainViewModelFactory
import com.github.andreyasadchy.xtra.ui.player.Media3Fragment
import com.github.andreyasadchy.xtra.ui.player.Media3PlayerFragment
import com.github.andreyasadchy.xtra.ui.player.PlayerQualityNetworkProfile
import com.github.andreyasadchy.xtra.ui.multiview.MultiviewFragment
import com.github.andreyasadchy.xtra.ui.player.PlaybackService
import com.github.andreyasadchy.xtra.ui.saved.SavedMediaFragment
import com.github.andreyasadchy.xtra.ui.saved.SavedPagerFragment
import com.github.andreyasadchy.xtra.ui.saved.downloads.DownloadsFragment
import com.github.andreyasadchy.xtra.ui.settings.openTabCustomization
import com.github.andreyasadchy.xtra.ui.settings.resolveNavigationTabList
import com.github.andreyasadchy.xtra.ui.settings.SettingsRestoreCoordinator
import com.github.andreyasadchy.xtra.ui.tv.applyTvSafePadding
import com.github.andreyasadchy.xtra.ui.tv.disableTvClippingUpTree
import com.github.andreyasadchy.xtra.ui.team.TeamFragmentDirections
import com.github.andreyasadchy.xtra.ui.top.TopStreamsFragmentDirections
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.NetworkInterferenceReporter
import com.github.andreyasadchy.xtra.util.PlaybackBackend
import com.github.andreyasadchy.xtra.util.SettingsUpdateIndicator
import com.github.andreyasadchy.xtra.util.SettingsMigration
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.UiInteractionGovernor
import com.github.andreyasadchy.xtra.util.PerfFrameMetricsDiagnostics
import com.github.andreyasadchy.xtra.util.PlaybackRuntimeDiagnostic
import com.github.andreyasadchy.xtra.util.applyAppOrientation
import com.github.andreyasadchy.xtra.util.updater.UpdateCheckScheduler
import com.github.andreyasadchy.xtra.util.updater.UpdateState
import com.github.andreyasadchy.xtra.ui.update.UpdateDetailsBottomSheet
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsCategory
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsField
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsFieldKey
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsPhase
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsSeverity
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsTransport
import com.github.andreyasadchy.xtra.util.applyTheme
import com.github.andreyasadchy.xtra.util.rawPrefs
import com.github.andreyasadchy.xtra.util.isChatEnabled
import com.github.andreyasadchy.xtra.util.isRecentChatHistoryEnabled
import com.github.andreyasadchy.xtra.util.prefs
import com.github.andreyasadchy.xtra.util.tokenPrefs
import com.github.andreyasadchy.xtra.util.isTelevision
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.color.MaterialColors
import com.google.android.material.navigation.NavigationBarView
import com.google.android.material.snackbar.Snackbar
import java.util.Locale
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.Timer
import kotlin.concurrent.schedule
import kotlin.math.roundToInt

private data class RootNavigationDestination(
    val key: String,
    val id: Int,
    val label: Int,
    val icon: Int,
)

class MainActivity : AppCompatActivity() {

    companion object {
        const val KEY_VIDEO = "video"

        const val INTENT_LIVE_NOTIFICATION = "com.github.andreyasadchy.xtra.LIVE_NOTIFICATION"
        const val INTENT_LIVE_NOTIFICATION_CHAT = "com.github.andreyasadchy.xtra.LIVE_NOTIFICATION_CHAT"
        const val INTENT_LIVE_NOTIFICATION_LISTEN = "com.github.andreyasadchy.xtra.LIVE_NOTIFICATION_LISTEN"
        const val INTENT_OPEN_DOWNLOADS_TAB = "com.github.andreyasadchy.xtra.OPEN_DOWNLOADS_TAB"
        const val INTENT_OPEN_DOWNLOADED_VIDEO = "com.github.andreyasadchy.xtra.OPEN_DOWNLOADED_VIDEO"
        const val INTENT_OPEN_PLAYER = "com.github.andreyasadchy.xtra.OPEN_PLAYER"
        const val INTENT_START_AUDIO_ONLY = "com.github.andreyasadchy.xtra.START_AUDIO_ONLY"
        const val INTENT_TOGGLE_PIP_CHAT = "com.github.andreyasadchy.xtra.TOGGLE_PIP_CHAT"
        const val INTENT_PLAY_PAUSE_PLAYER = "com.github.andreyasadchy.xtra.PLAY_PAUSE_PLAYER"
        const val INTENT_OPEN_OWN_PROFILE = "com.github.andreyasadchy.xtra.OPEN_OWN_PROFILE"
        const val INTENT_OPEN_DROPS = "com.github.andreyasadchy.xtra.OPEN_DROPS"
        const val INTENT_FIND_DROPS_STREAMS = "com.github.andreyasadchy.xtra.FIND_DROPS_STREAMS"
        const val EXTRA_DROPS_CAMPAIGN_ID = "drops_campaign_id"
        const val EXTRA_DROPS_ID = "drops_id"
        const val EXTRA_DROPS_GAME_NAME = "drops_game_name"
        const val EXTRA_OPEN_UPDATE_DETAILS = "com.github.andreyasadchy.xtra.OPEN_UPDATE_DETAILS"
        const val EXTRA_START_PLAYBACK = "android.intent.extra.START_PLAYBACK"

        private const val DEEP_LINK_NAV_DEBOUNCE_MS = 500L

        private val ROOT_NAVIGATION_DESTINATIONS = listOf(
            RootNavigationDestination("0", R.id.rootGamesFragment, R.string.browse, R.drawable.ic_games_black_24dp),
            RootNavigationDestination("4", R.id.rootDiscoverFragment, R.string.discover, R.drawable.ic_explore),
            RootNavigationDestination("1", R.id.rootTopFragment, R.string.following_overview, R.drawable.baseline_home_black_24),
            RootNavigationDestination("2", R.id.followPagerFragment, R.string.following, R.drawable.ic_favorite_black_24dp),
            RootNavigationDestination("3", R.id.savedPagerFragment, R.string.saved, R.drawable.ic_file_download_black_24dp),
            RootNavigationDestination("5", R.id.statisticsFragment, R.string.statistics, R.drawable.ic_statistics),
            RootNavigationDestination("6", R.id.dropsFragment, R.string.drops, R.drawable.ic_drops),
        )
    }

    private lateinit var binding: ActivityMainBinding
    private lateinit var appBackgroundController: ActivityBackgroundController
    private val viewModel: MainViewModel by viewModels { MainViewModelFactory }
    private val anonymousModeProfilePreferenceListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == C.CHAT_ANONYMOUS_MODE) {
                allToolbarViews().forEach { toolbar ->
                    ProfileMenuBinder.refreshAnonymousModeBadge(toolbar, this)
                }
            }
        }
    private lateinit var navController: NavController
    var playerFragment: Fragment? = null
        private set
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var qualityNetworkCallback: ConnectivityManager.NetworkCallback? = null
    private var lastPlaybackNetworkProfile: PlayerQualityNetworkProfile? = null
    private var pipActionReceiver: BroadcastReceiver? = null
    private var wasInPictureInPictureMode = false
    private var backgroundAudioActionExitingPictureInPicture = false
    private var preserveBackgroundPlaybackOnDestroy = false
    private var pendingPictureInPictureClose: Runnable? = null
    private lateinit var prefs: SharedPreferences
    private var appliedUiStyle: String? = null
    var settingsResultLauncher: ActivityResultLauncher<Intent>? = null
    var loginResultLauncher: ActivityResultLauncher<Intent>? = null
    var logoutResultLauncher: ActivityResultLauncher<Intent>? = null
    private var authMaintenanceResultLauncher: ActivityResultLauncher<Intent>? = null
    private val updateRepository by lazy { (application as XtraApp).xtraModule.updateRepository }
    private val authSessionMaintainer by lazy { (application as XtraApp).xtraModule.authSessionMaintainer }
    private var networkSnackbar: Snackbar? = null
    private var networkFilterSnackbar: Snackbar? = null
    private var updateNotificationSnackbar: Snackbar? = null
    private var updateNotificationPermissionLauncher: ActivityResultLauncher<String>? = null
    private var fragmentLifecycleCallbacks: FragmentManager.FragmentLifecycleCallbacks? = null
    private var startupTasksReady = false
    private var pendingBottomNavigationItemId: Int? = null
    private var bottomNavigationTransactionInFlight = false
    private var bottomNavigationDestinationInFlight: Int? = null
    private var bottomNavigationDrainPosted = false
    private var playbackRestoreRequested = false
    private var playbackRestoreGeneration = 0
    private val bottomNavigationInteractionSource = Any()
    private val playbackDiagnosticOwner = Any()
    private var keepStateNavigator: KeepStateFragmentNavigator? = null
    private var lastDeepLinkNavKey: String? = null
    private var lastDeepLinkNavTime = 0L
    private var useNavigationRail = false
    private var dropsFilterKeyboardVisible = false
    private var hasNavigationDestinations = true
    private var enabledNavigationDestinations: List<RootNavigationDestination> = emptyList()
    private var configuredTopNavigationKeys: Set<String> = emptySet()
    private var topNavigationDestinations: List<RootNavigationDestination> = emptyList()
    private var phoneBottomNavigationDestinations: List<RootNavigationDestination> = emptyList()
    private val isTv: Boolean get() = isTelevision()

    private val rail by lazy {
        MainNavigationRailBinding.inflate(layoutInflater, binding.tvNavigationContainer).also {
            it.tvSearch.isVisible = isTv
            it.tvAccount.isVisible = isTv
            it.tvSettings.isVisible = isTv
            makeBackdropAwareChrome(binding.tvNavigationContainer)
        }
    }

    private fun rootNavigationView(): NavigationBarView =
        if (useNavigationRail) rail.tvNavRail else binding.navBar

    private fun updateNavigationPresentation(configuration: Configuration) {
        useNavigationRail = isTv || configuration.smallestScreenWidthDp >= 600
        val showNavigation = isTv || hasNavigationDestinations
        topNavigationDestinations = ROOT_NAVIGATION_DESTINATIONS.filter {
            !useNavigationRail && it.key in configuredTopNavigationKeys
        }.take(com.github.andreyasadchy.xtra.ui.settings.maxTopNavigationTabs(configuration.screenWidthDp))
        phoneBottomNavigationDestinations = enabledNavigationDestinations.filterNot {
            it in topNavigationDestinations
        }
        binding.tvNavigationContainer.isVisible = useNavigationRail && showNavigation
        binding.navBar.updateHeight(configuration)
        val compactDropsFilter = dropsFilterKeyboardVisible &&
            configuration.orientation == Configuration.ORIENTATION_LANDSCAPE && configuration.screenHeightDp < 480
        binding.navBarContainer.isVisible = !useNavigationRail && showNavigation && !compactDropsFilter
        allToolbarViews().forEach { toolbar ->
            updateTopSearchVisibility(toolbar)
            updateTopNavigationItems(toolbar)
        }
        binding.tvNavigationContainer.layoutParams = binding.tvNavigationContainer.layoutParams.apply {
            width = if (isTv) {
                resources.getDimensionPixelSize(R.dimen.tv_navigation_width)
            } else {
                (
                    resources.getDimensionPixelSize(R.dimen.adaptive_navigation_rail_width) *
                        configuration.fontScale.coerceAtLeast(1f)
                    ).roundToInt()
            }
        }
        updatePhoneNavigationLabelVisibility()
        binding.mainNavigationDivider.isVisible = !useNavigationRail &&
            prefs.getString(C.SETTINGS_UI_STYLE, "expressive") != "expressive"
    }

    private fun updatePhoneNavigationLabelVisibility() {
        val expressivePhoneNavigation = !useNavigationRail &&
            prefs.getString(C.SETTINGS_UI_STYLE, "expressive") == "expressive"
        val phoneNavigationItemCount = phoneBottomNavigationDestinations.size + 1 // Search
        val densePhoneNavigation = !useNavigationRail && phoneNavigationItemCount > 5
        binding.navBar.labelVisibilityMode = when {
            // Keep the selected icon in the same compact bar as its neighbors.
            densePhoneNavigation && !binding.navBar.isCompactLandscape && isSearchDestination() ->
                NavigationBarView.LABEL_VISIBILITY_SELECTED
            densePhoneNavigation -> NavigationBarView.LABEL_VISIBILITY_UNLABELED
            expressivePhoneNavigation -> NavigationBarView.LABEL_VISIBILITY_SELECTED
            else -> NavigationBarView.LABEL_VISIBILITY_LABELED
        }
        binding.navBar.setItemHorizontalTranslationEnabled(!densePhoneNavigation)
    }

    private fun isSearchDestination(
        destination: androidx.navigation.NavDestination? =
            if (::navController.isInitialized) navController.currentDestination else null,
    ): Boolean =
        ::navController.isInitialized &&
            destination?.hierarchy?.any { it.id == R.id.searchPagerFragment } == true

    fun setDropsFilterKeyboardVisible(visible: Boolean) {
        if (dropsFilterKeyboardVisible == visible) return
        dropsFilterKeyboardVisible = visible
        updateNavigationPresentation(resources.configuration)
    }

    fun hasBottomSearchShortcut(): Boolean = !useNavigationRail && hasNavigationDestinations

    private fun updateTopSearchVisibility(toolbar: Toolbar) {
        val showTopSearch = !hasBottomSearchShortcut()
        val isDownloads = toolbar.menu.findItem(R.id.importFiles)?.isVisible == true
        toolbar.menu.findItem(R.id.search)?.isVisible = showTopSearch && !isDownloads
        toolbar.menu.findItem(R.id.searchOverflow)?.isVisible = showTopSearch && isDownloads
    }

    //Lifecycle methods

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = prefs()
        appliedUiStyle = prefs.getString(C.SETTINGS_UI_STYLE, "expressive") ?: "expressive"
        val app = application as XtraApp
        val restoringSettings = app.hasPendingSettingsRestoreMigration
        try {
            migrateSettings()
            if (restoringSettings) app.completeRestoredSettingsMigration()
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            if (!restoringSettings) throw error
            app.rollbackRestoredSettingsMigration(error)
            startActivity(Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            })
            kotlin.system.exitProcess(1)
        }
        SettingsRestoreCoordinator.takeResult(this)?.let { result ->
            val message = if (result.succeeded) {
                getString(
                    if (result.message == "archive_authoritative") {
                        R.string.settings_restore_archive_authoritative
                    } else {
                        R.string.settings_restore_complete
                    },
                )
            } else {
                getString(R.string.settings_operation_failed, result.message ?: "Unknown error")
            }
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            if (result.succeeded) {
                val restoredLanguage = prefs.getString(C.UI_LANGUAGE, "")
                AppCompatDelegate.setApplicationLocales(
                    LocaleListCompat.forLanguageTags(restoredLanguage?.takeIf { it != "auto" }),
                )
            }
        }
        LiveNotificationScheduler.migrateMode(this)
        applyTheme()
        binding = ActivityMainBinding.inflate(layoutInflater)
        binding.mainNavigationDivider.isVisible = prefs.getString(C.SETTINGS_UI_STYLE, "expressive") != "expressive"
        setContentView(binding.root)
        appBackgroundController = ActivityBackgroundController(
            root = binding.root,
            image = binding.appBackgroundImage,
            scrim = binding.appBackgroundScrim,
            repository = AppearanceRepository(this),
        )
        makeBackdropAwareChrome(binding.root)
        restoreAppOrientation()
        binding.playerContainer.isFocusable = !isTv
        if (isTv) {
            binding.root.disableTvClippingUpTree(levels = 2)
            binding.tvNavigationContainer.disableTvClippingUpTree(levels = 1)
            binding.navHostFragment.applyTvSafePadding()
            rail.tvSearch.setOnClickListener {
                leavePlayerForBrowsing()
                navController.navigate(R.id.action_global_searchPagerFragment)
            }
            rail.tvAccount.setOnClickListener { openTvAccount() }
            rail.tvSettings.setOnClickListener {
                settingsResultLauncher?.launch(Intent(this, com.github.andreyasadchy.xtra.ui.settings.SettingsActivity::class.java))
            }
        }
        PerfFrameMetricsDiagnostics.attach(this)
        fragmentLifecycleCallbacks = object : FragmentManager.FragmentLifecycleCallbacks() {
            override fun onFragmentStarted(fragmentManager: FragmentManager, fragment: Fragment) {
                // Sheets have their own window. Android 8.0 supports dark navigation
                // icons but only picks up windowLightNavigationBar from XML in 8.1.
                if (Build.VERSION.SDK_INT != Build.VERSION_CODES.O || fragment !is BottomSheetDialogFragment) return
                val sheet = fragment.dialog?.window ?: return
                // In landscape the navigation bar can sit beside the sheet over video.
                // Use the window's own backing, even if the sheet has a different theme.
                @Suppress("DEPRECATION")
                val bar = sheet.navigationBarColor
                WindowCompat.getInsetsController(sheet, sheet.decorView).isAppearanceLightNavigationBars =
                    MaterialColors.isColorLight(bar)
            }

            override fun onFragmentViewCreated(
                fragmentManager: FragmentManager,
                fragment: Fragment,
                view: View,
                savedInstanceState: Bundle?,
            ) {
                makeBackdropAwareChrome(view)
                view.findViewById<Toolbar>(R.id.toolbar)?.let {
                    SettingsUpdateIndicator.update(it, this@MainActivity)
                    ProfileMenuBinder.bind(it, this@MainActivity)
                    TwitchInboxMenuBinder.bind(it, this@MainActivity)
                    updateTopSearchVisibility(it)
                    updateTopNavigationItems(it)
                }
            }
        }.also {
            supportFragmentManager.registerFragmentLifecycleCallbacks(it, true)
        }
        setNavBarColor(resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT)
        val ignoreCutouts = prefs.getBoolean(C.UI_DRAW_BEHIND_CUTOUTS, false)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, windowInsets ->
            val insets = if (ignoreCutouts) {
                windowInsets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            } else {
                windowInsets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime() or WindowInsetsCompat.Type.displayCutout())
            }
            binding.navHostFragment.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                leftMargin = insets.left
                rightMargin = insets.right
            }
            binding.navBarContainer.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                leftMargin = insets.left
                rightMargin = insets.right
            }
            if (!isTv && useNavigationRail) {
                val leadingInset = if (binding.root.layoutDirection == View.LAYOUT_DIRECTION_RTL) {
                    insets.right
                } else {
                    insets.left
                }
                binding.tvNavigationContainer.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                    marginStart = leadingInset
                    topMargin = insets.top
                    bottomMargin = insets.bottom
                }
            }
            windowInsets
        }
        settingsResultLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                if (result.data?.getBooleanExtra(com.github.andreyasadchy.xtra.ui.settings.SettingsActivity.EXTRA_HUD_CHANGED, false) == true) {
                    reloadActivePlayerHud()
                } else {
                    recreate()
                }
            }
        }
        loginResultLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                bindVisibleToolbarMenu()
                restartActivity()
            }
        }
        logoutResultLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            bindVisibleToolbarMenu()
            restartActivity()
        }
        authMaintenanceResultLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                restartActivity()
            }
        }
        updateNotificationPermissionLauncher = registerForActivityResult(
            ActivityResultContracts.RequestPermission(),
        ) {
            updateNotificationSnackbar?.dismiss()
            updateNotificationSnackbar = null
        }

        var initialized = savedInstanceState != null
        initNavigation()
        val connectivityManager = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        if (!initialized) {
            val networkCapabilities = connectivityManager.getNetworkCapabilities(connectivityManager.activeNetwork)
            val isNetworkAvailable = networkCapabilities != null
                    && networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    && networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            if (!isNetworkAvailable) {
                initialized = true
                showNetworkFeedback(isNetworkAvailable = false)
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.checkNetworkStatus.collectLatest {
                    if (it) {
                        val connectivityManager = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
                        val networkCapabilities = connectivityManager.getNetworkCapabilities(connectivityManager.activeNetwork)
                        val isNetworkAvailable = networkCapabilities != null
                                && networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                                && networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                        if (viewModel.isNetworkAvailable.value != isNetworkAvailable) {
                            viewModel.isNetworkAvailable.value = isNetworkAvailable
                            if (initialized) {
                                showNetworkFeedback(isNetworkAvailable)
                            } else {
                                initialized = true
                                if (!isNetworkAvailable) {
                                    showNetworkFeedback(isNetworkAvailable = false)
                                }
                            }
                            if (isNetworkAvailable) {
                                binding.root.post {
                                    if (isFinishing || isDestroyed || !startupTasksReady) return@post
                                    handleNetworkAvailable()
                                }
                            }
                        }
                        viewModel.checkNetworkStatus.value = false
                    }
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.checkCellularStatus.collectLatest {
                    if (it) {
                        val connectivityManager = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
                        val networkCapabilities = connectivityManager.getNetworkCapabilities(connectivityManager.activeNetwork)
                        val cellular = networkCapabilities != null && networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                        if (!cellular) {
                            if (prefs.getBoolean(C.DOWNLOAD_WIFI_ONLY, false)) {
                                val downloads = viewModel.getWaitingDownloads()
                                if (downloads.isNotEmpty()) {
                                    downloads.forEach {
                                        val intent = if (it.live) {
                                            Intent(this@MainActivity, StreamDownloadService::class.java).apply {
                                                action = StreamDownloadService.INTENT_START
                                                putExtra(StreamDownloadService.KEY_VIDEO_ID, it.id)
                                            }
                                        } else {
                                            Intent(this@MainActivity, VideoDownloadService::class.java).apply {
                                                action = VideoDownloadService.INTENT_START
                                                putExtra(VideoDownloadService.KEY_VIDEO_ID, it.id)
                                            }
                                        }
                                        startService(intent)
                                    }
                                    val currentFragment = supportFragmentManager.findFragmentById(R.id.navHostFragment)?.childFragmentManager?.fragments?.getOrNull(0)
                                    if (currentFragment is SavedPagerFragment || currentFragment is SavedMediaFragment) {
                                        val fragment = currentFragment.childFragmentManager.fragments.find { it is DownloadsFragment }
                                        if (downloads.any { it.live }) {
                                            (fragment as? DownloadsFragment)?.bindStreamDownloadService(true)
                                        }
                                        if (downloads.any { !it.live }) {
                                            (fragment as? DownloadsFragment)?.bindVideoDownloadService(true)
                                        }
                                    }
                                }
                            }
                        }
                        viewModel.checkCellularStatus.value = false
                    }
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                NetworkInterferenceReporter.events.collectLatest {
                    val connectivityManager = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
                    val networkCapabilities = connectivityManager.getNetworkCapabilities(connectivityManager.activeNetwork)
                    val isNetworkAvailable = networkCapabilities != null
                            && networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                            && networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    if (isNetworkAvailable && !isFinishing && !isDestroyed && NetworkInterferenceReporter.tryAcquireWarningPermit()) {
                        networkFilterSnackbar?.dismiss()
                        networkFilterSnackbar = makeNavigationSnackbar(
                            R.string.network_filter_warning,
                            Snackbar.LENGTH_LONG,
                        ).also { it.show() }
                    }
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.startDownloadService.collect {
                    val videoId = it.first
                    val live = it.second
                    if (live) {
                        val intent = Intent(this@MainActivity, StreamDownloadService::class.java).apply {
                            action = StreamDownloadService.INTENT_START
                            putExtra(StreamDownloadService.KEY_VIDEO_ID, videoId)
                        }
                        startService(intent)
                    } else {
                        val intent = Intent(this@MainActivity, VideoDownloadService::class.java).apply {
                            action = VideoDownloadService.INTENT_START
                            putExtra(VideoDownloadService.KEY_VIDEO_ID, videoId)
                        }
                        startService(intent)
                    }
                    val currentFragment = supportFragmentManager.findFragmentById(R.id.navHostFragment)?.childFragmentManager?.fragments?.getOrNull(0)
                    if (currentFragment is SavedPagerFragment || currentFragment is SavedMediaFragment) {
                        val fragment = currentFragment.childFragmentManager.fragments.find { it is DownloadsFragment }
                        if (live) {
                            (fragment as? DownloadsFragment)?.bindStreamDownloadService(true)
                        } else {
                            (fragment as? DownloadsFragment)?.bindVideoDownloadService(true)
                        }
                    }
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                updateRepository.state.collectLatest { state ->
                    updateSettingsIndicator(state)
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                updateRepository.automaticPromptEvents.collectLatest { release ->
                    showUpdateBanner(release)
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                authSessionMaintainer.state.collectLatest { state ->
                    handleAuthMaintenanceState(state)
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                authSessionMaintainer.authHealth.collectLatest {
                    allToolbarViews().forEach { toolbar ->
                        ProfileMenuBinder.refreshAuthHealth(toolbar, this@MainActivity)
                    }
                }
            }
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                lifecycleScope.launch {
                    viewModel.checkNetworkStatus.value = true
                }
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                lifecycleScope.launch {
                    viewModel.checkCellularStatus.value = true
                }
            }

            override fun onLost(network: Network) {
                lifecycleScope.launch {
                    viewModel.checkNetworkStatus.value = true
                }
            }
        }
        connectivityManager.registerNetworkCallback(
            NetworkRequest.Builder().apply {
                addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            }.build(),
            callback
        )
        networkCallback = callback
        val qualityCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities,
            ) {
                if (!networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
                    !networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                ) {
                    return
                }

                val profile = PlayerQualityNetworkProfile.from(networkCapabilities)

                lifecycleScope.launch {
                    val previous = lastPlaybackNetworkProfile
                    lastPlaybackNetworkProfile = profile
                    if (BuildConfig.DEBUG) {
                        Log.d(
                            "XtraQuality",
                            "event=network_profile previous=${previous?.name?.lowercase() ?: "unknown"} " +
                                "current=${profile.name.lowercase()} " +
                                "action=${if (previous == null) "baseline" else if (previous == profile) "unchanged" else "changed"}",
                        )
                    }

                    // First callback only establishes the baseline.
                    // Only a change between quality profiles should reapply
                    // a playing stream's default.
                    if (previous == null || previous == profile) {
                        return@launch
                    }

                    (activePlayerFragment() as? Media3PlayerFragment)?.reapplyNetworkDefaultQuality(profile)
                }
            }
        }
        connectivityManager.registerDefaultNetworkCallback(qualityCallback)
        qualityNetworkCallback = qualityCallback
        val pipReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    INTENT_START_AUDIO_ONLY -> {
                        (playerFragment as? Media3PlayerFragment)?.let { player ->
                            val exitsPictureInPicture =
                                isInPictureInPictureMode || wasInPictureInPictureMode
                            backgroundAudioActionExitingPictureInPicture = exitsPictureInPicture
                            player.startBackgroundPlayback()
                            if (exitsPictureInPicture) {
                                preserveBackgroundPlaybackOnDestroy = true
                                finish()
                            } else {
                                moveTaskToBack(false)
                            }
                        }
                    }
                    INTENT_TOGGLE_PIP_CHAT -> {
                        (playerFragment as? Media3PlayerFragment)?.togglePipChat()
                        refreshOfflineFeedback()
                    }
                    INTENT_PLAY_PAUSE_PLAYER -> {
                        (playerFragment as? Media3PlayerFragment)?.playPause()
                    }
                }
            }
        }
        ContextCompat.registerReceiver(
            this,
            pipReceiver,
            IntentFilter().apply {
                addAction(INTENT_START_AUDIO_ONLY)
                addAction(INTENT_PLAY_PAUSE_PLAYER)
                addAction(INTENT_TOGGLE_PIP_CHAT)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        pipActionReceiver = pipReceiver
        restorePlayerFragment()
        handleIntent(intent)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.videoUrl.collectLatest { videoUrl ->
                    if (videoUrl != null) {
                        if (videoUrl == "") {
                            Toast.makeText(this@MainActivity, R.string.video_not_found, Toast.LENGTH_SHORT).show()
                        } else {
                            navigateDeepLinkOnce("videoUrl:$videoUrl") {
                                startVideo(Video(), 0, videoUrl = videoUrl)
                            }
                        }
                        viewModel.videoUrl.value = null
                    }
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.video.collectLatest { pair ->
                    val video = pair?.first
                    val offset = pair?.second
                    if (video != null) {
                        if (!video.id.isNullOrBlank()) {
                            navigateDeepLinkOnce("video:${video.id}|$offset") {
                                (playerFragment as? Media3PlayerFragment)?.also {
                                    if (!isTv) it.minimize()
                                }
                                startVideo(video, offset, offset != null)
                            }
                        } else {
                            Toast.makeText(this@MainActivity, R.string.video_not_found, Toast.LENGTH_SHORT).show()
                        }
                        viewModel.video.value = null
                    }
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.clip.collectLatest { result ->
                    if (result != null) {
                        val clip = result.clip
                        if (!clip.id.isNullOrBlank()) {
                            navigateDeepLinkOnce("clip:${clip.id}") {
                                val stream = activePlayerFragment() as? Media3Fragment
                                if (!result.fromChat || stream?.showChatClip(clip) != true) startClip(clip)
                            }
                        } else {
                            Toast.makeText(this@MainActivity, R.string.clip_not_found, Toast.LENGTH_SHORT).show()
                        }
                        viewModel.clip.value = null
                    }
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.user.collectLatest { user ->
                    if (user != null) {
                        if (!user.id.isNullOrBlank() || !user.login.isNullOrBlank()) {
                            navigateDeepLinkOnce("user:${user.id}|${user.login}") {
                                leavePlayerForBrowsing()
                                navController.navigate(
                                    ChannelPagerFragmentDirections.actionGlobalChannelPagerFragment(
                                        channelId = user.id,
                                        channelLogin = user.login,
                                        channelName = user.name,
                                        channelImage = user.profileImage,
                                    )
                                )
                            }
                        } else {
                            Toast.makeText(this@MainActivity, R.string.error_loading_user, Toast.LENGTH_SHORT).show()
                        }
                        viewModel.user.value = null
                    }
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.game.collectLatest { pair ->
                    if (pair != null) {
                        val game = pair.first
                        val tag = pair.second
                        if (game != null) {
                            navigateDeepLinkOnce("game:${game.id}|${game.slug}|${game.name}|$tag") {
                                leavePlayerForBrowsing()
                                navController.navigate(GamePagerFragmentDirections.actionGlobalGamePagerFragment(
                                    gameId = game.id,
                                    gameSlug = game.slug,
                                    gameName = game.name,
                                    boxArt = game.boxArt,
                                    tags = tag?.let { arrayOf(it) },
                                ))
                            }
                        } else {
                            Toast.makeText(this@MainActivity, R.string.game_not_found, Toast.LENGTH_SHORT).show()
                        }
                        viewModel.game.value = null
                    }
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.tag.collectLatest { tag ->
                    if (tag != null) {
                        if (!tag.id.isNullOrBlank()) {
                            navigateDeepLinkOnce("tag:${tag.id}") {
                                leavePlayerForBrowsing()
                                navController.navigate(
                                    GamesFragmentDirections.actionGlobalGamesFragment(
                                        tags = arrayOf(tag)
                                    )
                                )
                            }
                        } else {
                            Toast.makeText(this@MainActivity, R.string.tag_not_found, Toast.LENGTH_SHORT).show()
                        }
                        viewModel.tag.value = null
                    }
                }
            }
        }
        binding.root.postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed
            startupTasksReady = true
            handleAuthMaintenanceState(authSessionMaintainer.state.value)
            runDeferredStartupTasks()
        }, 250L)
    }

    override fun onStart() {
        super.onStart()
        pendingPictureInPictureClose?.let { binding.root.removeCallbacks(it) }
        pendingPictureInPictureClose = null
        if (!isInPictureInPictureMode) {
            backgroundAudioActionExitingPictureInPicture = false
        }
        prefs.registerOnSharedPreferenceChangeListener(anonymousModeProfilePreferenceListener)
        if (::appBackgroundController.isInitialized) appBackgroundController.start()
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean) {
        val wasInPictureInPicture = wasInPictureInPictureMode
        wasInPictureInPictureMode = isInPictureInPictureMode
        super.onPictureInPictureModeChanged(isInPictureInPictureMode)
        refreshOfflineFeedback()
        if (wasInPictureInPicture != isInPictureInPictureMode && playerFragment != null) {
            (application as? XtraApp)?.xtraModule?.diagnosticsLogger?.event(
                category = DiagnosticsCategory.PLAYBACK,
                severity = DiagnosticsSeverity.INFO,
                transport = DiagnosticsTransport.PLAYER,
                operation = "stream_surface",
                event = "surface_changed",
                phase = DiagnosticsPhase.EVENT,
                fields = listOf(
                    DiagnosticsField(
                        DiagnosticsFieldKey.PLAYBACK_SURFACE,
                        if (isInPictureInPictureMode) "picture_in_picture" else "fullscreen",
                    ),
                    DiagnosticsField(DiagnosticsFieldKey.ACTIVE, "true"),
                ),
            )
        }
        val backgroundAudioActionExitedPictureInPicture = wasInPictureInPicture &&
            !isInPictureInPictureMode &&
            backgroundAudioActionExitingPictureInPicture
        if (wasInPictureInPicture && !isInPictureInPictureMode) {
            backgroundAudioActionExitingPictureInPicture = false
        }

        // The system close button exits PiP and leaves this activity stopped.
        // Reopening the app can deliver the callback before lifecycle start,
        // so defer the check and cancel it from onStart().
        if (wasInPictureInPicture &&
            !isInPictureInPictureMode &&
            !backgroundAudioActionExitedPictureInPicture &&
            !isChangingConfigurations &&
            playerFragment != null
        ) {
            pendingPictureInPictureClose?.let { binding.root.removeCallbacks(it) }
            pendingPictureInPictureClose = Runnable {
                pendingPictureInPictureClose = null
                if (!isInPictureInPictureMode &&
                    !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                    !isChangingConfigurations &&
                    playerFragment != null &&
                    !prefs.getBoolean(C.PLAYER_KEEP_PLAYING_AFTER_PIP_CLOSED, false)
                ) {
                    closePlayer()
                }
            }.also { binding.root.post(it) }
        }
    }

    override fun onPause() {
        // A paused window may never receive the next animation frame.
        pendingPlayerCommit?.run()
        super.onPause()
    }

    override fun onStop() {
        prefs.unregisterOnSharedPreferenceChangeListener(anonymousModeProfilePreferenceListener)
        appBackgroundController.stop()
        super.onStop()
    }

    private fun runDeferredStartupTasks() {
        UpdateCheckScheduler.schedule(this)
        val liveNotificationsEnabled = prefs.getBoolean(C.LIVE_NOTIFICATIONS_ENABLED, false)
        val watchStreakProtectionEnabled = prefs.getBoolean(C.WATCH_STREAK_PROTECTION_ENABLED, false)
        val canPostConfiguredNotifications =
            (liveNotificationsEnabled && LiveNotificationScheduler.canPostNotifications(this)) ||
                (watchStreakProtectionEnabled && LiveNotificationScheduler.canPostWatchStreakNotifications(this))
        if ((liveNotificationsEnabled || watchStreakProtectionEnabled) && canPostConfiguredNotifications) {
            LiveNotificationScheduler.enable(this, baselineOnly = false)
        } else {
            if (liveNotificationsEnabled && !LiveNotificationScheduler.canPostNotifications(this)) {
                prefs.edit { putBoolean(C.LIVE_NOTIFICATIONS_ENABLED, false) }
            }
            if (watchStreakProtectionEnabled && !LiveNotificationScheduler.canPostWatchStreakNotifications(this)) {
                prefs.edit { putBoolean(C.WATCH_STREAK_PROTECTION_ENABLED, false) }
            }
            LiveNotificationScheduler.disable(this)
        }
        if (hasValidatedNetwork()) {
            handleNetworkAvailable()
        } else {
            checkUpdatesIfDue()
        }
    }

    private fun maybePromptForUpdateNotifications() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            !prefs.getBoolean(C.UPDATE_CHECK_ENABLED, true) ||
            prefs.getBoolean(C.UPDATE_NOTIFICATION_PERMISSION_PROMPT_SHOWN, false) ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        prefs.edit { putBoolean(C.UPDATE_NOTIFICATION_PERMISSION_PROMPT_SHOWN, true) }
        updateNotificationSnackbar = Snackbar.make(
            binding.root,
            R.string.update_notifications_prompt,
            Snackbar.LENGTH_LONG,
        ).setAction(R.string.update_notifications_enable) {
            updateNotificationPermissionLauncher?.launch(Manifest.permission.POST_NOTIFICATIONS)
        }.also { it.show() }
    }

    private fun hasValidatedNetwork(): Boolean {
        val connectivityManager = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        val capabilities = connectivityManager.getNetworkCapabilities(connectivityManager.activeNetwork)
        return capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    private fun handleNetworkAvailable() {
        (application as XtraApp).xtraModule.streamFeedRefreshCoordinator.onNetworkRestored()
        validateSessionIfDue()
        checkUpdatesIfDue()
    }

    private fun validateSessionIfDue() {
        if (!startupTasksReady || !hasValidatedNetwork()) return
        lifecycleScope.launch {
            authSessionMaintainer.validateIfDue()
        }
    }

    private fun handleAuthMaintenanceState(state: AuthSessionMaintenanceState) {
        if (!startupTasksReady || isFinishing || isDestroyed) return
        val launcher = authMaintenanceResultLauncher ?: return
        when (state) {
            AuthSessionMaintenanceState.REAUTHORIZATION_REQUIRED -> {
                if (authSessionMaintainer.consumeReauthorizationRequest() == state) {
                    Toast.makeText(this, R.string.token_expired, Toast.LENGTH_LONG).show()
                    launcher.launch(
                        Intent(this, TwitchWebLoginActivity::class.java)
                            .putExtra(TwitchWebLoginActivity.EXTRA_REAUTHORIZE, true),
                    )
                }
            }
            AuthSessionMaintenanceState.IDLE,
            AuthSessionMaintenanceState.VALID,
            AuthSessionMaintenanceState.TRANSIENT_FAILURE,
            -> Unit
        }
    }

    private fun showUpdateBanner(release: com.github.andreyasadchy.xtra.util.updater.UpdateRelease) {
        updateRepository.consumeAutomaticPrompt(release)
        updateRepository.dismissUpdateNotification()
        updateNotificationSnackbar?.dismiss()
        updateNotificationSnackbar = Snackbar.make(
            binding.root,
            getString(R.string.update_available_banner, release.displayVersion),
            Snackbar.LENGTH_LONG,
        ).setAction(R.string.update_view) { openUpdateDetails() }.also { it.show() }
    }

    private var updatePromptPending = false
    private val checkUpdatePrompt = Runnable {
        updatePromptPending = false
        if (!isFinishing && !isDestroyed && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            maybePromptForUpdateNotifications()
        }
    }

    private fun scheduleUpdateNotificationPrompt() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || updatePromptPending ||
            prefs.getBoolean(C.UPDATE_NOTIFICATION_PERMISSION_PROMPT_SHOWN, false)
        ) return
        updatePromptPending = binding.root.postDelayed(checkUpdatePrompt, 500L)
    }

    private fun showPersistedUpdateIfNeeded() {
        lifecycleScope.launch {
            updateRepository.awaitReady()
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@launch
            val release = (updateRepository.state.value as? UpdateState.Available)?.release ?: return@launch
            if (!updateRepository.hasPendingAutomaticPrompt(release)) return@launch
            showUpdateBanner(release)
        }
    }

    private fun openUpdateDetails() {
        if (supportFragmentManager.findFragmentByTag(UpdateDetailsBottomSheet.TAG) != null) return
        UpdateDetailsBottomSheet().show(supportFragmentManager, UpdateDetailsBottomSheet.TAG)
    }

    private fun checkUpdatesIfDue() {
        val connectivityManager = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        val capabilities = connectivityManager.getNetworkCapabilities(connectivityManager.activeNetwork)
        if (capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) != true ||
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) != true
        ) {
            return
        }
        updateRepository.checkIfDue(prefs.getString(C.NETWORK_LIBRARY, C.OKHTTP), C.DEFAULT_UPDATE_URL)
    }

    private fun updateSettingsIndicator(state: UpdateState? = null) {
        allToolbarViews().forEach { toolbar ->
            SettingsUpdateIndicator.update(toolbar, this, state)
        }
    }

    fun openOwnProfile() {
        val userId = tokenPrefs().getString(C.USER_ID, null)
        val login = tokenPrefs().getString(C.USERNAME, null)
        if (userId.isNullOrBlank() && login.isNullOrBlank()) {
            return
        }
        leavePlayerForBrowsing()
        navController.navigate(
            ChannelPagerFragmentDirections.actionGlobalChannelPagerFragment(
                channelId = userId,
                channelLogin = login,
                channelName = login,
                channelImage = tokenPrefs().getString(C.PROFILE_IMAGE_URL, null),
            )
        )
    }

    private fun setNavBarColor(isPortrait: Boolean) {
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                @Suppress("DEPRECATION")
                window.navigationBarColor = if (isPortrait && binding.navBarContainer.isVisible) {
                    Color.TRANSPARENT
                } else {
                    val isLightTheme = obtainStyledAttributes(intArrayOf(androidx.appcompat.R.attr.isLightTheme)).use {
                        it.getBoolean(0, false)
                    }
                    ContextCompat.getColor(this, if (!isLightTheme) R.color.darkScrim else R.color.lightScrim)
                }
                window.isNavigationBarContrastEnforced = !isPortrait || !binding.navBarContainer.isVisible
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O -> {
                @Suppress("DEPRECATION")
                window.navigationBarColor = if (isPortrait && binding.navBarContainer.isVisible) {
                    Color.TRANSPARENT
                } else {
                    val isLightTheme = obtainStyledAttributes(intArrayOf(androidx.appcompat.R.attr.isLightTheme)).use {
                        it.getBoolean(0, false)
                    }
                    ContextCompat.getColor(this, if (!isLightTheme) R.color.darkScrim else R.color.lightScrim)
                }
            }
            else -> {
                val isLightTheme = obtainStyledAttributes(intArrayOf(androidx.appcompat.R.attr.isLightTheme)).use {
                    it.getBoolean(0, false)
                }
                @Suppress("DEPRECATION")
                if (!isLightTheme) {
                    window.navigationBarColor = if (isPortrait && binding.navBarContainer.isVisible) {
                        Color.TRANSPARENT
                    } else {
                        ContextCompat.getColor(this, R.color.darkScrim)
                    }
                }
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateNavigationPresentation(newConfig)
        setupActiveNavigation()
        navController.currentDestination?.let(::syncBottomNavigationSelection)
        setNavBarColor(newConfig.orientation == Configuration.ORIENTATION_PORTRAIT)
    }

    private fun restoreAppOrientation() {
        // A fullscreen player can still own the landscape request after activity recreation.
        if (requestedOrientation != ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE) applyAppOrientation()
    }

    override fun onResume() {
        super.onResume()
        restoreAppOrientation()
        val currentUiStyle = prefs.getString(C.SETTINGS_UI_STYLE, "expressive") ?: "expressive"
        if (appliedUiStyle != currentUiStyle) {
            appliedUiStyle = currentUiStyle
            recreate()
            return
        }
        bindVisibleToolbarMenu()
        if (prefs.getBoolean(C.LIVE_NOTIFICATIONS_ENABLED, false) && !LiveNotificationScheduler.canPostNotifications(this)) {
            prefs.edit { putBoolean(C.LIVE_NOTIFICATIONS_ENABLED, false) }
            LiveNotificationScheduler.refresh(this)
        }
        if (prefs.getBoolean(C.WATCH_STREAK_PROTECTION_ENABLED, false) &&
            !LiveNotificationScheduler.canPostWatchStreakNotifications(this)
        ) {
            prefs.edit { putBoolean(C.WATCH_STREAK_PROTECTION_ENABLED, false) }
            LiveNotificationScheduler.refresh(this)
        }
        updateRepository.resumePendingInstall()
        if (startupTasksReady) {
            showPersistedUpdateIfNeeded()
            checkUpdatesIfDue()
        }
        updateSettingsIndicator()
        restorePlayerFragment()
        if (isTv) {
            binding.root.post { restoreTvRootFocusIfNeeded() }
        }
    }

    override fun onPostResume() {
        super.onPostResume()
        // A selection can be queued while FragmentManager has saved its state.
        drainBottomNavigation()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && isTv) {
            binding.root.post { restoreTvRootFocusIfNeeded() }
        }
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        if (startupTasksReady) {
            scheduleUpdateNotificationPrompt()
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            keepStateNavigator?.trimHiddenTabs()
            com.github.andreyasadchy.xtra.ui.common.releaseWarmStreamThumbnails()
        }
    }

    override fun onDestroy() {
        if (updatePromptPending) binding.root.removeCallbacks(checkUpdatePrompt)
        if (!preserveBackgroundPlaybackOnDestroy) {
            PlaybackRuntimeDiagnostic.clear(playbackDiagnosticOwner)
        }
        appBackgroundController.stop()
        PerfFrameMetricsDiagnostics.detach()
        UiInteractionGovernor.setInteracting(bottomNavigationInteractionSource, false)
        keepStateNavigator?.onNavigationTransactionCommitted = null
        keepStateNavigator?.onAsyncTransactionSettled = null
        keepStateNavigator = null
        networkSnackbar?.dismiss()
        networkSnackbar = null
        networkFilterSnackbar?.dismiss()
        networkFilterSnackbar = null
        updateNotificationSnackbar?.dismiss()
        updateNotificationSnackbar = null
        networkCallback?.let {
            val connectivityManager = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
            connectivityManager.unregisterNetworkCallback(it)
        }
        qualityNetworkCallback?.let {
            val connectivityManager = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
            connectivityManager.unregisterNetworkCallback(it)
        }
        qualityNetworkCallback = null
        pipActionReceiver?.let { unregisterReceiver(it) }
        fragmentLifecycleCallbacks?.let {
            supportFragmentManager.unregisterFragmentLifecycleCallbacks(it)
        }
        if (isFinishing && !preserveBackgroundPlaybackOnDestroy) {
            onPlayerReturnedToBrowsing(playerStillOpen = false)
            (playerFragment as? Media3PlayerFragment)?.close()
        }
        super.onDestroy()
    }

    private fun refreshOfflineFeedback() {
        if (viewModel.isNetworkAvailable.value == false) showNetworkFeedback(isNetworkAvailable = false)
    }

    private fun showNetworkFeedback(isNetworkAvailable: Boolean) {
        // The full-size snackbar covers the PiP video. Replay chat has its own compact retry status.
        val compactReplay = isInPictureInPictureMode &&
            (playerFragment as? Media3PlayerFragment)?.showsReplayChatInPip() == true
        if (!isNetworkAvailable && !compactReplay) {
            if (networkSnackbar == null) {
                networkSnackbar = makeNavigationSnackbar(
                    R.string.no_connection,
                    Snackbar.LENGTH_INDEFINITE,
                )
            }
            networkSnackbar?.show()
        } else {
            networkSnackbar?.dismiss()
            networkSnackbar = null
        }
    }

    private fun makeNavigationSnackbar(message: Int, duration: Int): Snackbar =
        Snackbar.make(binding.root, message, duration).also { snackbar ->
            if (!useNavigationRail && binding.navBarContainer.isVisible) {
                snackbar.setAnchorView(binding.navBarContainer)
                // Rotation and keyboard insets move navigation after the snackbar is shown.
                snackbar.setAnchorViewLayoutListenerEnabled(true)
            }
        }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun restartActivity() {
        finish()
        startActivity(
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
            },
            ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle()
        )
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (isTv) return
        // Multiview uses background audio when Home is pressed. Its explicit
        // toolbar action is the opt-in path into PiP, so Home never leaves a
        // grid unexpectedly floating over another app.
        if (playerFragment == null && currentMultiviewFragment() != null) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) &&
            prefs.getBoolean(C.PLAYER_PICTURE_IN_PICTURE, true) &&
            (playerFragment as? Media3PlayerFragment)?.canEnterPictureInPicture() == true
        ) {
            try {
                enterPictureInPictureMode(PictureInPictureParams.Builder().build())
            } catch (e: IllegalStateException) {
                //device doesn't support PIP
            }
        }
    }

    fun canMinimizeMultiview(): Boolean {
        return !isTv && playerFragment == null &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) &&
            prefs.getBoolean(C.PLAYER_PICTURE_IN_PICTURE, true)
    }

    fun minimizeMultiview() {
        if (!canMinimizeMultiview()) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        runCatching {
            enterPictureInPictureMode(PictureInPictureParams.Builder().build())
        }
    }

    fun prepareMultiviewPictureInPicture() {
        if (!canMinimizeMultiview() || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        setPictureInPictureParams(
            PictureInPictureParams.Builder()
                // Multiview deliberately keeps background audio on Home. PiP
                // is available through the explicit minimize control instead.
                .setAutoEnterEnabled(false)
                .build(),
        )
    }

    fun clearMultiviewPictureInPicture() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || playerFragment != null) return
        setPictureInPictureParams(PictureInPictureParams.Builder().setAutoEnterEnabled(false).build())
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_OPEN_UPDATE_DETAILS, false) == true) {
            intent.removeExtra(EXTRA_OPEN_UPDATE_DETAILS)
            openUpdateDetails()
            return
        }
        when (intent?.action) {
            INTENT_OPEN_DROPS -> {
                val campaignId = intent.getStringExtra(EXTRA_DROPS_CAMPAIGN_ID)
                val dropId = intent.getStringExtra(EXTRA_DROPS_ID)
                intent.action = null
                if (navController.currentDestination?.id != R.id.dropsFragment) {
                    // Drops is a bottom tab. Route notification intents through the same tab
                    // switch as a user tap so a global action cannot leave a second Drops entry
                    // above the preserved tab.
                    pendingBottomNavigationItemId = R.id.dropsFragment
                    drainBottomNavigation()
                }
                binding.root.post {
                    val drops = (supportFragmentManager.findFragmentById(R.id.navHostFragment) as? NavHostFragment)
                        ?.childFragmentManager?.primaryNavigationFragment
                    (drops as? com.github.andreyasadchy.xtra.ui.drops.DropsFragment)?.focusNotification(campaignId, dropId)
                }
            }
            INTENT_FIND_DROPS_STREAMS -> {
                val campaignId = intent.getStringExtra(EXTRA_DROPS_CAMPAIGN_ID)?.takeIf(String::isNotBlank)
                val dropId = intent.getStringExtra(EXTRA_DROPS_ID)?.takeIf(String::isNotBlank)
                val gameName = intent.getStringExtra(EXTRA_DROPS_GAME_NAME)?.takeIf(String::isNotBlank)
                intent.action = null
                if (campaignId != null && dropId != null && gameName != null) {
                    navController.navigate(
                        R.id.action_global_searchPagerFragment,
                        SearchPagerFragment.dropsSearchArguments(
                            listOf(
                                DropStreamFilter(
                                    campaignId = campaignId,
                                    campaignName = gameName,
                                    gameId = null,
                                    gameName = gameName,
                                    dropIds = setOf(dropId),
                                    dropNames = emptyList(),
                                ),
                            ),
                        ),
                    )
                }
            }
            Intent.ACTION_VIEW -> {
                val uri = intent.data ?: return
                if (!isTwitchWebUri(uri)) return
                val path = uri.pathSegments
                val networkLibrary = prefs.getString(C.NETWORK_LIBRARY, C.OKHTTP)
                val gqlHeaders = TwitchApiHelper.getGQLHeaders(this)
                val helixHeaders = TwitchApiHelper.getHelixHeaders(this)
                val clipId = when {
                    uri.host.equals("clips.twitch.tv", ignoreCase = true) -> path.firstOrNull()
                    path.firstOrNull() == "clip" -> path.getOrNull(1)
                    path.getOrNull(1) == "clip" -> path.getOrNull(2)
                    else -> null
                }
                if (!clipId.isNullOrBlank()) {
                    viewModel.loadClip(
                        clipId, networkLibrary, gqlHeaders, helixHeaders,
                        fromChat = intent.getBooleanExtra(com.github.andreyasadchy.xtra.ui.chat.EXTRA_CHAT_CLIP, false),
                    )
                } else when {
                    path.firstOrNull() == "videos" -> {
                        path.getOrNull(1)?.takeIf { it.isNotBlank() }?.let { id ->
                            val offset = uri.getQueryParameter("t")
                                ?.let { TwitchApiHelper.getDuration(it).toLong() * 1000 }
                            viewModel.loadVideo(id, offset, networkLibrary, gqlHeaders, helixHeaders)
                        }
                    }
                    path.take(2) == listOf("directory", "category") -> {
                        path.getOrNull(2)?.takeIf { it.isNotBlank() }?.let {
                            viewModel.loadGame(
                                gameSlug = it,
                                tag = uri.getQueryParameter("tl"),
                                networkLibrary = networkLibrary,
                                gqlHeaders = gqlHeaders,
                                helixHeaders = helixHeaders,
                            )
                        }
                    }
                    path.take(2) == listOf("directory", "game") -> {
                        path.getOrNull(2)?.takeIf { it.isNotBlank() }?.let {
                            viewModel.loadGame(
                                gameName = it,
                                tag = uri.getQueryParameter("tl"),
                                networkLibrary = networkLibrary,
                                gqlHeaders = gqlHeaders,
                                helixHeaders = helixHeaders,
                            )
                        }
                    }
                    path.take(3) == listOf("directory", "all", "tags") -> {
                        path.getOrNull(3)?.takeIf { it.isNotBlank() }?.let {
                            leavePlayerForBrowsing()
                            navController.navigate(TopStreamsFragmentDirections.actionGlobalTopFragment(tags = arrayOf(it)))
                        }
                    }
                    path == listOf("directory", "all") -> {
                        leavePlayerForBrowsing()
                        navController.navigate(TopStreamsFragmentDirections.actionGlobalTopFragment())
                    }
                    path.take(2) == listOf("directory", "tags") -> {
                        path.getOrNull(2)?.takeIf { it.isNotBlank() }?.let {
                            viewModel.loadTag(it, networkLibrary, gqlHeaders)
                        }
                    }
                    path.firstOrNull() == "directory" -> {
                        leavePlayerForBrowsing()
                        navController.navigate(GamesFragmentDirections.actionGlobalGamesFragment())
                    }
                    path.firstOrNull() == "team" -> {
                        path.getOrNull(1)?.takeIf { it.isNotBlank() }?.let {
                            leavePlayerForBrowsing()
                            navController.navigate(TeamFragmentDirections.actionGlobalTeamFragment(teamName = it))
                        }
                    }
                    else -> {
                        path.firstOrNull()?.takeIf { it.isNotBlank() }?.let {
                            if (intent.getBooleanExtra(EXTRA_START_PLAYBACK, false)) {
                                startStream(Stream(channelLogin = it))
                            } else {
                                viewModel.loadUser(it, networkLibrary, gqlHeaders, helixHeaders)
                            }
                        }
                    }
                }
            }
            INTENT_LIVE_NOTIFICATION -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(KEY_VIDEO, Stream::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(KEY_VIDEO)
                }?.let {
                    startStream(it)
                }
            }
            INTENT_LIVE_NOTIFICATION_LISTEN -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(KEY_VIDEO, Stream::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(KEY_VIDEO)
                }?.let {
                    startStream(it, audioOnly = true)
                }
            }
            INTENT_LIVE_NOTIFICATION_CHAT -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(KEY_VIDEO, Stream::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(KEY_VIDEO)
                }?.let {
                    startStream(it, openChat = true)
                }
            }
            INTENT_OPEN_DOWNLOADS_TAB -> {
                rootNavigationView().selectedItemId = R.id.savedPagerFragment
            }
            INTENT_OPEN_DOWNLOADED_VIDEO -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(KEY_VIDEO, OfflineVideo::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(KEY_VIDEO)
                }?.let {
                    startOfflineVideo(it)
                }
            }
            INTENT_OPEN_PLAYER -> {
                if (playerFragment != null) {
                    (playerFragment as? Media3PlayerFragment)?.maximize(showControls = true)
                }
            }
            INTENT_OPEN_OWN_PROFILE -> openOwnProfile()
        }
    }

    private fun isTwitchWebUri(uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        val host = uri.host?.lowercase(Locale.ROOT)
        return scheme in setOf("http", "https") &&
            (host == "twitch.tv" || host?.endsWith(".twitch.tv") == true)
    }

//Navigation listeners

    fun startStream(stream: Stream, openChat: Boolean = false, audioOnly: Boolean = false) {
        val tapElapsedMs = SystemClock.elapsedRealtime()
        val module = (application as XtraApp).xtraModule
        module.streamPreloadCoordinator.onStreamSelected(stream)
        val selected = stream.channelLogin?.let(module.streamPreloadCoordinator::prepareSelectedUrl)
        if (!stream.channelId.isNullOrBlank() && prefs.isChatEnabled()) {
            module.selectedChatCatalog.prepare(stream.channelId)
            if (prefs.isRecentChatHistoryEnabled()) module.prepareRecording(stream.channelId, stream.id)
        }
        onPlayerEnteredPlayback(isLive = true, channelLogin = stream.channelLogin)
        module.streamPreloadCoordinator.onPlaybackEntered()
        (playerFragment as? Media3PlayerFragment)?.close()
        val fragment = Media3Fragment.newInstance(stream, tapElapsedMs)
        fragment.pendingStreamUrl = selected
        startPlayer(fragment, showOpeningFrame = !audioOnly && !openChat)
        if (openChat) binding.root.postDelayed({ (playerFragment as? Media3PlayerFragment)?.showChat() }, 500L)
        if (audioOnly) requestAudioOnlyPlayback()
    }

    private fun reloadActivePlayerHud() {
        (playerFragment as? Media3PlayerFragment)?.reloadHudLayoutFromSettings()
    }

    private fun requestAudioOnlyPlayback() {
        fun request() {
            val fragment = playerFragment as? Media3Fragment ?: return
            fragment.requestAudioOnly()
            moveTaskToBack(false)
        }
        binding.root.post(::request)
    }

    fun startVideo(video: Video, offset: Long?, ignoreSavedPosition: Boolean = false, videoUrl: String? = null) {
        onPlayerChangedPlayback(isLive = false)
        if (prefs.getBoolean(C.PLAYER_USE_VIDEO_POSITIONS, true)) {
            viewModel.saveVideoHistory(video)
            if (offset != null) {
                video.id?.toLongOrNull()?.let { viewModel.saveVideoPosition(it, offset) }
            }
        }
        (playerFragment as? Media3PlayerFragment)?.close()
        val fragment = Media3Fragment.newInstance(video, offset, ignoreSavedPosition, videoUrl)
        startPlayer(fragment)
    }

    fun startClip(clip: Clip) {
        onPlayerChangedPlayback(isLive = false)
        (playerFragment as? Media3PlayerFragment)?.close()
        val fragment = Media3Fragment.newInstance(clip)
        startPlayer(fragment)
    }

    fun startOfflineVideo(video: OfflineVideo, offset: Long? = null) {
        onPlayerChangedPlayback(isLive = false)
        (playerFragment as? Media3PlayerFragment)?.close()
        val fragment = Media3Fragment.newInstance(video)
        if (offset != null && prefs.getBoolean(C.PLAYER_USE_VIDEO_POSITIONS, true)) {
            viewModel.saveOfflineVideoPosition(video.id, offset)
        }
        startPlayer(fragment)
    }

//Player methods

    private fun backendForPlayerFragment(fragment: Fragment): PlaybackBackend = PlaybackBackend.MEDIA3

    private var pendingPlayerCommit: Runnable? = null

    private fun startPlayer(fragment: Fragment, showOpeningFrame: Boolean = false) {
        playbackRestoreGeneration++
        (playerFragment as? Media3Fragment)?.releaseOpeningController()
        // A second tap can supersede an asynchronous commit before onCreate takes ownership.
        (playerFragment as? Media3PlayerFragment)?.pendingStreamUrl?.request?.cancel()
        val backend = backendForPlayerFragment(fragment)
        if (BuildConfig.DEBUG) {
            Log.d(
                "PlaybackBackend",
                "playback_backend=${backend.name.lowercase(Locale.ROOT)}",
            )
        }
        playerFragment = fragment
        pendingPlayerCommit?.run()
        PlaybackRuntimeDiagnostic.setActive(playbackDiagnosticOwner, backend)
        viewModel.isPlayerOpened = true
        val transaction = supportFragmentManager.beginTransaction()
            .setReorderingAllowed(true)
            .replace(R.id.playerContainer, fragment)
        if (supportFragmentManager.findFragmentById(R.id.playerContainer) != null) {
            // A player can be minimized when the next stream is selected. Commit the replacement
            // synchronously so the transformed old player cannot draw one more frame over the
            // new player's handoff cover.
            transaction.commitNow()
        } else if (showOpeningFrame && fragment is Media3Fragment && binding.playerContainer.isShown &&
            lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) &&
            !supportFragmentManager.isStateSaved
        ) {
            val container = binding.playerContainer
            val shell = android.widget.FrameLayout(this).apply {
                setBackgroundColor(Color.BLACK)
                isClickable = true
                addView(android.widget.ProgressBar(context), android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.CENTER,
                ))
            }
            container.addView(shell)
            transaction.runOnCommit { container.removeView(shell) }
            // Schedule the asynchronous commit in the animation phase. Traversal
            // can submit the opening frame before FragmentManager inflates the HUD.
            val commit = object : Runnable {
                override fun run() {
                    if (pendingPlayerCommit !== this) return
                    pendingPlayerCommit = null
                    container.removeCallbacks(this)
                    if (playerFragment !== fragment) {
                        container.removeView(shell)
                        return
                    }
                    transaction.commit()
                }
            }
            pendingPlayerCommit = commit
            container.postOnAnimation(commit)
            fragment.prepareLiveController(this)
        } else {
            transaction.commit()
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) &&
            prefs.getBoolean(C.PLAYER_PICTURE_IN_PICTURE, true)
        ) {
            setPictureInPictureParams(PictureInPictureParams.Builder().setAutoEnterEnabled(true).build())
        }
    }

    /**
     * Permanently closes the foreground player. Backgrounding the activity uses
     * the lifecycle playback path instead, so background playback remains available.
     */
    fun closePlayer() {
        closePlayerInternal(null)
    }

    fun closePlayer(expectedPlayer: Fragment) {
        closePlayerInternal(expectedPlayer)
    }

    private fun closePlayerInternal(expectedPlayer: Fragment?) {
        if (expectedPlayer != null && playerFragment !== expectedPlayer) {
            return
        }
        playbackRestoreGeneration++
        val player = playerFragment ?: supportFragmentManager.findFragmentById(R.id.playerContainer)
        (player as? Media3PlayerFragment)?.close()
        val playbackPersistence = (application as XtraApp).xtraModule.playbackPersistence
        lifecycleScope.launch {
            playbackPersistence.deletePlaybackStatesAndWait()
            stopService(Intent(this@MainActivity, PlaybackService::class.java))
        }
        onPlayerReturnedToBrowsing(playerStillOpen = false)
        supportFragmentManager.findFragmentById(R.id.playerContainer)?.let { player ->
            val transaction = supportFragmentManager.beginTransaction()
                .setTransition(FragmentTransaction.TRANSIT_FRAGMENT_FADE)
                .remove(player)
            // The system PiP close action can be delivered after onSaveInstanceState().
            // Playback has already been stopped above, so dropping this visual removal is
            // preferable to throwing and leaving the activity in a broken state.
            if (supportFragmentManager.isStateSaved) {
                transaction.commitAllowingStateLoss()
            } else {
                transaction.commit()
            }
        }
        playerFragment = null
        pendingPlayerCommit?.run()
        PlaybackRuntimeDiagnostic.clear(playbackDiagnosticOwner)
        viewModel.isPlayerOpened = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
            setPictureInPictureParams(PictureInPictureParams.Builder().setAutoEnterEnabled(false).build())
        }
        viewModel.sleepTimer?.cancel()
        viewModel.sleepTimerEndTime = 0L
        currentMultiviewFragment()?.resumeAfterExternalPlayer()
        if (isTv) {
            binding.root.post { restoreTvRootFocusIfNeeded() }
        }
    }

    fun onPlayerReturnedToBrowsing(playerStillOpen: Boolean, minimizedChannel: String? = null) {
        val module = (application as XtraApp).xtraModule
        module.streamPreviewCoordinator.onPlaybackReturned(playerStillOpen)
        module.streamFeedRefreshCoordinator.playbackReturned(playerStillOpen)
        module.streamPreloadCoordinator.onPlayerVisibilityChanged(minimizedChannel)
    }

    fun onPlayerEnteredPlayback(isLive: Boolean = true, channelLogin: String? = null) {
        viewModel.isPlayerOpened = true
        (application as XtraApp).xtraModule.streamPreloadCoordinator.onPlayerVisibilityChanged(null)
        (application as XtraApp).xtraModule.streamFeedRefreshCoordinator.playbackEntered(isLive)
        (application as XtraApp).xtraModule.streamPreviewCoordinator.onFullscreenPlaybackStarted(channelLogin)
    }

    fun onPlayerChangedPlayback(isLive: Boolean) {
        viewModel.isPlayerOpened = true
        (application as XtraApp).xtraModule.streamFeedRefreshCoordinator.playbackChanged(isLive)
        (application as XtraApp).xtraModule.streamPreviewCoordinator.onFullscreenPlaybackStarted()
    }

    private fun currentMultiviewFragment(): MultiviewFragment? {
        return (supportFragmentManager.findFragmentById(R.id.navHostFragment) as? NavHostFragment)
            ?.childFragmentManager
            ?.fragments
            ?.firstOrNull { it is MultiviewFragment } as? MultiviewFragment
    }

    private fun restorePlayerFragment() {
        if (playerFragment == null) {
            playerFragment = supportFragmentManager.findFragmentById(R.id.playerContainer) as? Media3PlayerFragment
            playerFragment?.let {
                PlaybackRuntimeDiagnostic.setActive(playbackDiagnosticOwner, backendForPlayerFragment(it))
            }
            if (playerFragment == null && !playbackRestoreRequested) {
                playbackRestoreRequested = true
                val restoreGeneration = playbackRestoreGeneration
                lifecycleScope.launch {
                    val savedState = try {
                        viewModel.getPlaybackStateForRestore()
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        if (restoreGeneration == playbackRestoreGeneration) {
                            playbackRestoreRequested = false
                            Log.w("MainActivity", "Unable to read saved playback state", error)
                        }
                        return@launch
                    }
                    if (restoreGeneration != playbackRestoreGeneration || savedState == null) return@launch

                    val offlineVideo = try {
                        savedState.offlineVideoId?.let { id ->
                            viewModel.getOfflineVideoForPlaybackRestore(id)
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        if (restoreGeneration == playbackRestoreGeneration) {
                            playbackRestoreRequested = false
                            Log.w("MainActivity", "Unable to read saved offline playback metadata", error)
                        }
                        return@launch
                    }
                    val restoredFragment = Media3Fragment.newInstance(savedState, offlineVideo)
                    if (restoredFragment == null) {
                        Log.w("MainActivity", "Saved playback state cannot be restored; clearing stale state")
                        (application as XtraApp).xtraModule.playbackPersistence.deletePlaybackStates()
                        return@launch
                    }
                    if (
                        restoreGeneration == playbackRestoreGeneration &&
                        playerFragment == null &&
                        !viewModel.isPlayerOpened &&
                        !isFinishing
                    ) {
                        val isLive = savedState.type == com.github.andreyasadchy.xtra.ui.player.PlaybackContract.STREAM
                        onPlayerEnteredPlayback(isLive, savedState.channelLogin)
                        startPlayer(restoredFragment)
                    }
                }
            }
        } else {
            if (viewModel.isPlayerOpened && (playerFragment as? Media3PlayerFragment)?.secondViewIsHidden() == true && prefs.getBoolean(C.PLAYER_PICTURE_IN_PICTURE, true)) {
                (playerFragment as? Media3PlayerFragment)?.maximize()
            }
        }
    }

    fun setSleepTimer(duration: Long) {
        viewModel.sleepTimer?.cancel()
        viewModel.sleepTimerEndTime = 0L
        if (duration > 0L) {
            viewModel.sleepTimer = Timer().apply {
                schedule(duration) {
                    lifecycleScope.launch {
                        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                            (playerFragment as? Media3PlayerFragment)?.also {
                                if (!isTv) it.minimize()
                                closePlayer()
                            }
                            if (prefs.getBoolean(C.SLEEP_TIMER_LOCK, false)) {
                                if ((getSystemService(POWER_SERVICE) as PowerManager).isInteractive) {
                                    try {
                                        (getSystemService(DEVICE_POLICY_SERVICE) as DevicePolicyManager).lockNow()
                                    } catch (e: SecurityException) {

                                    }
                                }
                            }
                        } else {
                            withStarted {
                                (playerFragment as? Media3PlayerFragment)?.also {
                                    if (!isTv) it.minimize()
                                    closePlayer()
                                }
                            }
                        }
                    }
                }
            }
            viewModel.sleepTimerEndTime = System.currentTimeMillis() + duration
        }
    }

    fun getSleepTimerTimeLeft(): Long {
        return viewModel.sleepTimerEndTime - System.currentTimeMillis()
    }

    fun findVideoUrl(streamId: String?, channelLogin: String?, streamCreatedAt: String?) {
        viewModel.findVideoUrl(prefs.getString(C.NETWORK_LIBRARY, C.OKHTTP), streamId, channelLogin, streamCreatedAt)
    }

    fun downloadStream(filesDir: String, id: String?, title: String?, createdAt: String?, channelId: String?, channelLogin: String?, channelName: String?, channelImage: String?, thumbnail: String?, gameId: String?, gameSlug: String?, gameName: String?, downloadPath: String, quality: String, downloadChat: Boolean, downloadChatEmotes: Boolean, wifiOnly: Boolean) {
        viewModel.downloadStream(prefs.getString(C.NETWORK_LIBRARY, C.OKHTTP), filesDir, id, title, createdAt, channelId, channelLogin, channelName, channelImage, thumbnail, gameId, gameSlug, gameName, downloadPath, quality, downloadChat, downloadChatEmotes, wifiOnly)
    }

    fun downloadVideo(filesDir: String, id: String?, title: String?, createdAt: String?, type: String?, channelId: String?, channelLogin: String?, channelName: String?, channelImage: String?, thumbnail: String?, gameId: String?, gameSlug: String?, gameName: String?, url: String, downloadPath: String, quality: String, from: Long, to: Long, downloadChat: Boolean, downloadChatEmotes: Boolean, playlistToFile: Boolean, wifiOnly: Boolean) {
        viewModel.downloadVideo(prefs.getString(C.NETWORK_LIBRARY, C.OKHTTP), filesDir, id, title, createdAt, type, channelId, channelLogin, channelName, channelImage, thumbnail, gameId, gameSlug, gameName, url, downloadPath, quality, from, to, downloadChat, downloadChatEmotes, playlistToFile, wifiOnly)
    }

    fun downloadClip(filesDir: String, clipId: String?, title: String?, createdAt: String?, durationSeconds: Int?, videoId: String?, videoOffsetSeconds: Int?, videoCreatedAt: String?, channelId: String?, channelLogin: String?, channelName: String?, channelImage: String?, thumbnail: String?, gameId: String?, gameSlug: String?, gameName: String?, url: String, downloadPath: String, quality: String, downloadChat: Boolean, downloadChatEmotes: Boolean, wifiOnly: Boolean) {
        viewModel.downloadClip(prefs.getString(C.NETWORK_LIBRARY, C.OKHTTP), filesDir, clipId, title, createdAt, durationSeconds, videoId, videoOffsetSeconds, videoCreatedAt, channelId, channelLogin, channelName, channelImage, thumbnail, gameId, gameSlug, gameName, url, downloadPath, quality, downloadChat, downloadChatEmotes, wifiOnly)
    }

    fun popFragment() {
        navController.navigateUp()
    }

    private fun openTvAccount() {
        val tokenPreferences = tokenPrefs()
        val loggedIn = !tokenPreferences.getString(C.USER_ID, null).isNullOrBlank() ||
            !tokenPreferences.getString(C.USERNAME, null).isNullOrBlank()
        if (loggedIn) {
            startActivity(Intent(this, AccountActivity::class.java))
        } else {
            loginResultLauncher?.launch(Intent(this, TwitchWebLoginActivity::class.java))
        }
    }

    private fun leavePlayerForBrowsing() {
        if (isTv) {
            if (playerFragment != null) closePlayer()
        } else {
            (playerFragment as? Media3PlayerFragment)?.minimize()
        }
    }

    /**
     * Deep-link resolutions can fire twice for one user tap (overlapping
     * loads each post the same result). Ignore an identical navigation that
     * follows the previous one within a tap window; different targets still
     * navigate immediately.
     */
    private fun navigateDeepLinkOnce(key: String, navigate: () -> Unit) {
        val now = SystemClock.uptimeMillis()
        if (key == lastDeepLinkNavKey && now - lastDeepLinkNavTime < DEEP_LINK_NAV_DEBOUNCE_MS) {
            return
        }
        lastDeepLinkNavKey = key
        lastDeepLinkNavTime = now
        navigate()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (isTv) {
            // Fragment restoration can finish after the Activity has resumed. Resolve the
            // player from its container before routing remote keys so an underlying SearchView
            // or toolbar never receives an OK press while playback is still visible.
            val player = activePlayerFragment()
            if (player is TvRemoteKeyHandler && player.handleTvKeyEvent(event)) return true
            val focused = binding.tvNavigationContainer.findFocus() ?: currentFocus
            if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT &&
                focused != null && isDescendantOf(focused, binding.tvNavigationContainer)) {
                focused.focusSearch(View.FOCUS_RIGHT)?.takeIf {
                    !isDescendantOf(it, binding.tvNavigationContainer) &&
                        isTvContentFocusCandidate(it)
                }?.let { it.requestFocus(); return true }
                if (requestFirstTvContentFocus()) return true
                focused.requestFocus()
                return true
            }
            if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT &&
                focused != null && isDescendantOf(focused, binding.navHostFragment) &&
                focused.focusSearch(View.FOCUS_LEFT)
                    ?.takeIf { isTvContentFocusCandidate(it) } == null &&
                requestTvRootNavigationFocus()) {
                return true
            }
            if (event.action == KeyEvent.ACTION_DOWN && event.keyCode in setOf(
                    KeyEvent.KEYCODE_DPAD_LEFT,
                    KeyEvent.KEYCODE_DPAD_RIGHT,
                    KeyEvent.KEYCODE_DPAD_UP,
                    KeyEvent.KEYCODE_DPAD_DOWN,
                ) && !hasActivePlayer()) {
                binding.root.postDelayed({
                    if (!hasActivePlayer() && currentFocus == null && rootNavigationView().menu.size() > 0) {
                        rootNavigationView().findViewById<View>(rootNavigationView().selectedItemId)?.requestFocus()
                    }
                }, 50L)
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun restoreTvRootFocusIfNeeded() {
        if (!isTv || hasActivePlayer()) return
        val focused = currentFocus
        if (focused != null && focused.isShown && focused.isEnabled && focused.isFocusable &&
            (isDescendantOf(focused, binding.tvNavigationContainer) ||
                isDescendantOf(focused, binding.navHostFragment))
        ) return
        requestTvRootNavigationFocus()
    }

    private fun activePlayerFragment(): Fragment? = playerFragment
        ?: supportFragmentManager.findFragmentById(R.id.playerContainer)
            ?.also {
                playerFragment = it
                PlaybackRuntimeDiagnostic.setActive(playbackDiagnosticOwner, backendForPlayerFragment(it))
            }

    private fun hasActivePlayer(): Boolean = activePlayerFragment() != null

    private fun requestTvRootNavigationFocus(): Boolean {
        val navigationView = rootNavigationView()
        val itemId = navigationView.selectedItemId
            .takeIf { it != View.NO_ID && navigationView.menu.findItem(it) != null }
            ?: navigationView.menu.takeIf { it.size() > 0 }?.getItem(0)?.itemId
            ?: return false
        return navigationView.findViewById<View>(itemId)?.requestFocus() == true
    }

    private fun isDescendantOf(view: View?, ancestor: ViewGroup): Boolean {
        var current = view
        while (current != null) {
            if (current === ancestor) return true
            current = current.parent as? View
        }
        return false
    }

    private fun requestFirstTvContentFocus(): Boolean {
        val candidates = buildList {
            collectTvFocusableViews(binding.navHostFragment, this)
        }
        val navRight = binding.tvNavigationContainer.right
        val candidate = candidates
            .filter { view ->
                isTvContentFocusCandidate(view, navRight)
            }
            .minWithOrNull(compareBy<View> { view ->
                val bounds = Rect()
                view.getGlobalVisibleRect(bounds)
                bounds.top
            }.thenBy { view ->
                val bounds = Rect()
                view.getGlobalVisibleRect(bounds)
                bounds.left
            })
        return candidate?.let { view ->
            if (view.requestFocus()) {
                true
            } else {
                // Paging/shelf layouts can finish their focusability pass one frame after the
                // rail receives the key. Keep the event in the TV shell and retry on that frame.
                view.post { if (view.isShown && view.isFocusable) view.requestFocus() }
                true
            }
        } ?: false
    }

    private fun isTvContentFocusCandidate(view: View, minimumLeft: Int = binding.tvNavigationContainer.right): Boolean {
        val bounds = Rect()
        return view.getGlobalVisibleRect(bounds) &&
            bounds.left >= minimumLeft &&
            bounds.top > resources.getDimensionPixelSize(R.dimen.tv_safe_vertical) * 3
    }

    private fun collectTvFocusableViews(view: View, result: MutableList<View>) {
        if (view.isShown && view.isFocusable && view.isClickable) result += view
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                collectTvFocusableViews(view.getChildAt(index), result)
            }
        }
    }

    private fun initNavigation() {
        navController = (supportFragmentManager.findFragmentById(R.id.navHostFragment) as NavHostFragment).navController
        navController.setOnBackPressedDispatcher(onBackPressedDispatcher)
        val tabList = resolveNavigationTabList(
            prefs.getString(C.UI_NAVIGATION_TAB_LIST, null),
            isTv,
        )
        enabledNavigationDestinations = tabList.mapNotNull { entry ->
            val parts = entry.split(':')
            if (parts.getOrNull(2) == "1") {
                ROOT_NAVIGATION_DESTINATIONS.firstOrNull { it.key == parts[0] }
            } else {
                null
            }
        }
        hasNavigationDestinations = enabledNavigationDestinations.isNotEmpty()
        configuredTopNavigationKeys = prefs.getStringSet(C.UI_NAVIGATION_TOP_TABS, emptySet()).orEmpty().toSet()
        updateNavigationPresentation(resources.configuration)
        navController.setGraph(navController.navInflater.inflate(R.navigation.nav_graph).also {
            val defaultItem = tabList.find { it.split(':')[1] != "0" }?.split(':')[0] ?: "1"
            when {
                defaultItem == "2" -> it.setStartDestination(R.id.followPagerFragment)
                defaultItem == "0" -> it.setStartDestination(R.id.rootGamesFragment)
                defaultItem == "4" -> it.setStartDestination(R.id.rootDiscoverFragment)
                defaultItem == "3" -> it.setStartDestination(R.id.savedPagerFragment)
                defaultItem == "5" -> it.setStartDestination(R.id.statisticsFragment)
                defaultItem == "6" -> it.setStartDestination(R.id.dropsFragment)
            }
        }, null)
        keepStateNavigator = navController.navigatorProvider
            .getNavigator<androidx.navigation.fragment.FragmentNavigator>("fragment")
            .let { it as? KeepStateFragmentNavigator }
            ?.also { navigator ->
                navigator.onNavigationTransactionCommitted = { destinationId ->
                    rootNavigationView().post {
                        if (bottomNavigationTransactionInFlight &&
                            destinationId == bottomNavigationDestinationInFlight
                        ) {
                            completeBottomNavigationSelection(destinationId)
                        } else {
                            bindVisibleToolbarMenu()
                            drainBottomNavigation()
                        }
                    }
                }
                navigator.onAsyncTransactionSettled = {
                    rootNavigationView().post { drainBottomNavigation() }
                }
        }
        setupActiveNavigation()
        navController.currentDestination?.let(::syncBottomNavigationSelection)
        navController.addOnDestinationChangedListener { _, destination, _ ->
            rootNavigationView().post {
                if (isFinishing || isDestroyed || navController.currentDestination != destination) return@post
                syncBottomNavigationSelection(destination)
            }
        }
    }

    // A resizable activity may switch between a phone bar and a rail without recreation.
    private val configuredNavigation = mutableSetOf<NavigationBarView>()

    // Material 1.14 resumes MenuBuilder dispatch after each add. Dynamic tabs cannot use
    // inflateMenu's XML API, so mirror its presenter batching here. Recheck on upgrades.
    @android.annotation.SuppressLint("RestrictedApi")
    private inline fun NavigationBarView.batchMenuUpdates(update: () -> Unit) {
        val menuPresenter = presenter
        menuPresenter.setUpdateSuspended(true)
        try {
            update()
        } finally {
            menuPresenter.setUpdateSuspended(false)
        }
        menuPresenter.updateMenuView(true)
    }

    private fun setupActiveNavigation() {
        val navigationView = rootNavigationView()
        val firstSetup = configuredNavigation.add(navigationView)
        val phone = navigationView === binding.navBar
        val destinations = if (phone) phoneBottomNavigationDestinations else enabledNavigationDestinations
        val includeSearch = phone && hasNavigationDestinations
        navigationView.apply {
            val itemCount = destinations.size + if (includeSearch) 1 else 0
            if (!firstSetup && menu.size() == itemCount &&
                destinations.indices.all { menu.getItem(it).itemId == destinations[it].id } &&
                (!includeSearch || menu.getItem(destinations.size).itemId == R.id.searchPagerFragment)
            ) return
            batchMenuUpdates {
                menu.clear()
                destinations.forEach { destination ->
                    menu.add(Menu.NONE, destination.id, Menu.NONE, destination.label)
                        .setIcon(destination.icon)
                }
                if (includeSearch) {
                    menu.add(Menu.NONE, R.id.searchPagerFragment, Menu.NONE, R.string.search)
                        .setIcon(R.drawable.baseline_search_black_24)
                }
            }
            post {
                val menuView = getChildAt(0) as? ViewGroup ?: return@post
                for (index in 0 until minOf(menu.size(), menuView.childCount)) {
                    menuView.getChildAt(index).setOnLongClickListener {
                        openNavigationTabCustomization()
                        true
                    }
                }
                if (isTv && navigationView === rootNavigationView() && menu.size() > 0) {
                    configureTvRootFocusOrder()
                    findViewById<View>(menu.getItem(0).itemId)?.post {
                        findViewById<View>(menu.getItem(0).itemId)?.requestFocus()
                    }
                }
            }
            if (!firstSetup) return
            setOnItemSelectedListener {
                pendingBottomNavigationItemId = it.itemId
                drainBottomNavigation()
                return@setOnItemSelectedListener false
            }
            setOnItemReselectedListener {
                if (bottomNavigationTransactionInFlight) return@setOnItemReselectedListener
                reselectNavigationDestination(it.itemId)
            }
        }
    }

    private fun openNavigationTabCustomization() {
        settingsResultLauncher?.let {
            openTabCustomization(C.UI_NAVIGATION_TAB_LIST, it)
        } ?: openTabCustomization(C.UI_NAVIGATION_TAB_LIST)
    }

    private fun configureTvRootFocusOrder() {
        if (!isTv) return
        val railItems = (0 until rootNavigationView().menu.size())
            .mapNotNull { rootNavigationView().menu.getItem(it)?.itemId }
            .mapNotNull { rootNavigationView().findViewById<View>(it) }
        val actions = listOf(rail.tvSearch, rail.tvAccount, rail.tvSettings)
        val ordered = railItems + actions
        ordered.forEachIndexed { index, view ->
            ordered.getOrNull(index - 1)?.id?.takeIf { it != View.NO_ID }?.let { view.nextFocusUpId = it }
            ordered.getOrNull(index + 1)?.id?.takeIf { it != View.NO_ID }?.let { view.nextFocusDownId = it }
        }
    }

    private fun navigationDestinationId(destination: androidx.navigation.NavDestination?): Int? {
        var current = destination
        while (current != null) {
            enabledNavigationDestinations.firstOrNull { it.id == current.id }?.let { return it.id }
            current = current.parent
        }
        return null
    }

    private fun allToolbarViews(visibleOnly: Boolean = false): List<Toolbar> {
        val fragmentManager = (supportFragmentManager.findFragmentById(R.id.navHostFragment) as? NavHostFragment)
            ?.childFragmentManager ?: return emptyList()
        return fragmentManager.fragments.mapNotNull { fragment ->
            if (visibleOnly && fragment.isHidden) return@mapNotNull null
            fragment.view?.findViewById<Toolbar>(R.id.toolbar)
        }.distinct()
    }

    private fun bindVisibleToolbarMenu() {
        allToolbarViews(visibleOnly = true).forEach { toolbar ->
            SettingsUpdateIndicator.update(toolbar, this)
            ProfileMenuBinder.bind(toolbar, this)
            TwitchInboxMenuBinder.bind(toolbar, this)
            updateTopSearchVisibility(toolbar)
            updateTopNavigationItems(toolbar)
        }
    }

    private fun updateTopNavigationItems(toolbar: Toolbar) {
        val destinations = if (::navController.isInitialized && !useNavigationRail) topNavigationDestinations else emptyList()
        ROOT_NAVIGATION_DESTINATIONS.forEach { item ->
            if (destinations.none { it.id == item.id }) toolbar.menu.removeItem(item.id)
        }
        destinations.forEachIndexed { index, destination ->
            val existing = toolbar.menu.findItem(destination.id)
            if (existing != null) {
                if (existing.order == 50 + index && existing.title == getString(destination.label)) return@forEachIndexed
                toolbar.menu.removeItem(destination.id)
            }
            toolbar.menu.add(Menu.NONE, destination.id, 50 + index, destination.label).apply {
                setIcon(destination.icon)
                setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_ALWAYS)
                setOnMenuItemClickListener {
                    if (navigationDestinationId(navController.currentDestination) == destination.id) {
                        reselectNavigationDestination(destination.id)
                    } else {
                        pendingBottomNavigationItemId = destination.id
                        drainBottomNavigation()
                    }
                    true
                }
            }
        }
    }

    private fun syncBottomNavigationSelection(destination: androidx.navigation.NavDestination) {
        val selected = navigationDestinationId(destination)
            ?: R.id.searchPagerFragment.takeIf { isSearchDestination(destination) }
        selectBottomNavigationItem(selected)
        updatePhoneNavigationLabelVisibility()
    }

    private fun selectBottomNavigationItem(destinationId: Int?) {
        // selectedItemId dispatches a click. After a detail screen clears the check,
        // Material can still treat restoring the previous ID as a reselect.
        val menu = rootNavigationView().menu
        // Check the destination first. Material clears the old exclusive item
        // in the same update, avoiding a second pass with nothing selected.
        destinationId?.let(menu::findItem)?.let { if (!it.isChecked) it.isChecked = true }
        for (index in 0 until menu.size()) {
            val item = menu.getItem(index)
            if (item.isChecked && item.itemId != destinationId) item.isChecked = false
        }
    }

    private fun reselectNavigationDestination(destinationId: Int) {
        if (!navController.popBackStack(destinationId, false)) {
            val currentFragment = (supportFragmentManager.findFragmentById(R.id.navHostFragment) as? NavHostFragment)
                ?.childFragmentManager
                ?.primaryNavigationFragment
            if (currentFragment is Scrollable && currentFragment.isResumed && currentFragment.view != null) {
                currentFragment.scrollToTop()
            }
        }
    }

    private fun completeBottomNavigationSelection(destinationId: Int?) {
        val committedDestinationId = destinationId ?: return
        if (!bottomNavigationTransactionInFlight ||
            committedDestinationId != bottomNavigationDestinationInFlight
        ) {
            return
        }

        selectBottomNavigationItem(committedDestinationId)
        bindVisibleToolbarMenu()
        UiInteractionGovernor.setInteracting(bottomNavigationInteractionSource, false)
        bottomNavigationTransactionInFlight = false
        bottomNavigationDestinationInFlight = null
        drainBottomNavigation()
    }

    private fun drainBottomNavigation() {
        if (pendingBottomNavigationItemId == null || bottomNavigationDrainPosted) return
        bottomNavigationDrainPosted = true
        rootNavigationView().post {
            bottomNavigationDrainPosted = false
            if (isFinishing || isDestroyed || bottomNavigationTransactionInFlight) return@post
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@post

            val itemId = pendingBottomNavigationItemId ?: return@post
            if (itemId == R.id.searchPagerFragment) {
                pendingBottomNavigationItemId = null
                if (!isSearchDestination()) {
                    navController.navigate(R.id.action_global_searchPagerFragment)
                }
                return@post
            }

            val currentRootDestinationId = navigationDestinationId(navController.currentDestination)
            if (currentRootDestinationId == itemId) {
                pendingBottomNavigationItemId = null
                selectBottomNavigationItem(itemId)
                return@post
            }

            if (enabledNavigationDestinations.none { it.id == itemId } &&
                topNavigationDestinations.none { it.id == itemId }
            ) {
                pendingBottomNavigationItemId = null
                return@post
            }
            val navigator = keepStateNavigator ?: return@post
            if (!navigator.beginBottomRootSelection(itemId)) {
                return@post
            }

            pendingBottomNavigationItemId = null
            bottomNavigationTransactionInFlight = true
            bottomNavigationDestinationInFlight = itemId
            UiInteractionGovernor.setInteracting(bottomNavigationInteractionSource, true)
            val rootSelectionCommitted = try {
                navigator.navigateToBottomRoot(navController, itemId)
                navigator.endBottomRootSelection(navController.currentDestination?.id)
            } catch (exception: RuntimeException) {
                navigator.endBottomRootSelection(navController.currentDestination?.id)
                bottomNavigationTransactionInFlight = false
                bottomNavigationDestinationInFlight = null
                UiInteractionGovernor.setInteracting(bottomNavigationInteractionSource, false)
                throw exception
            }
            if (!rootSelectionCommitted) {
                bottomNavigationTransactionInFlight = false
                bottomNavigationDestinationInFlight = null
                UiInteractionGovernor.setInteracting(bottomNavigationInteractionSource, false)
                drainBottomNavigation()
            } else {
                completeBottomNavigationSelection(itemId)
            }
        }
    }

    @OptIn(UnstableApi::class)
    private fun migrateSettings() {
        val freshInstall = !rawPrefs().contains(C.SETTINGS_VERSION) && rawPrefs().all.isEmpty()
        val version = prefs.getInt(C.SETTINGS_VERSION, 0).let {
            if (it == 0 && !prefs.getBoolean(C.FIRST_LAUNCH2, true)) {
                when {
                    !prefs.getBoolean(C.FIRST_LAUNCH9, true) -> 8
                    !prefs.getBoolean(C.FIRST_LAUNCH8, true) -> 7
                    !prefs.getBoolean(C.FIRST_LAUNCH7, true) -> 6
                    !prefs.getBoolean(C.FIRST_LAUNCH6, true) -> 5
                    !prefs.getBoolean(C.FIRST_LAUNCH5, true) -> 4
                    !prefs.getBoolean(C.FIRST_LAUNCH3, true) -> 3
                    !prefs.getBoolean(C.FIRST_LAUNCH1, true) -> 2
                    else -> 1
                }
            } else {
                it
            }
        }
        if (version < 1) {
            prefs.edit {
                val width = resources.displayMetrics.widthPixels
                val height = resources.displayMetrics.heightPixels
                val chatWidth = ((if (height > width) height else width) * (30 / 100f)).toInt()
                putInt(C.LANDSCAPE_CHAT_WIDTH, chatWidth)
                if (resources.getBoolean(R.bool.isTablet)) {
                    putString(C.PORTRAIT_COLUMN_COUNT, "2")
                    putString(C.LANDSCAPE_COLUMN_COUNT, "3")
                }
            }
        }
        if (version < 3) {
            val langPref = prefs.getString(C.UI_LANGUAGE, "")
            if (!langPref.isNullOrBlank() && langPref != "auto") {
                AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(langPref))
            }
        }
        if (version < 5) {
            prefs.edit {
                if (prefs.getString(C.PLAYER_PROXY, "1")?.toIntOrNull() == 0) {
                    putBoolean(C.PLAYER_STREAM_PROXY, true)
                }
            }
        }
        if (version < 6) {
            prefs.edit {
                when {
                    MediaCodecSelector.DEFAULT.getDecoderInfos(MimeTypes.VIDEO_H265, false, false).none { it.hardwareAccelerated } -> {
                        putString(C.TOKEN_SUPPORTED_CODECS, "h264")
                    }
                    MediaCodecSelector.DEFAULT.getDecoderInfos(MimeTypes.VIDEO_AV1, false, false).none { it.hardwareAccelerated } -> {
                        putString(C.TOKEN_SUPPORTED_CODECS, "h265,h264")
                    }
                }
            }
        }
        if (version < 7) {
            prefs.edit {
                if (prefs.getString(C.UI_CUTOUT_MODE, "0") == "1") {
                    putBoolean(C.UI_DRAW_BEHIND_CUTOUTS, true)
                }
            }
        }
        if (version < 8) {
            prefs.edit {
                remove(C.USER_ID)
                remove(C.USERNAME)
                remove(C.TOKEN)
            }
        }
        if (version < 9) {
            // Image decoding is selected by the production pipeline now.
        }
        if (version < 10) {
            viewModel.deleteOldImages()
            prefs.edit {
                prefs.getString(C.PLAYER_BACKGROUND_PLAYBACK, "0")?.let {
                    if (it == "1") {
                        putBoolean(C.PLAYER_PICTURE_IN_PICTURE, false)
                    } else if (it == "2") {
                        putBoolean(C.PLAYER_PICTURE_IN_PICTURE, false)
                        putBoolean(C.PLAYER_BACKGROUND_AUDIO, false)
                    }
                }
            }
        }
        if (version < 11) {
            prefs.edit {
                val tabs = prefs.getStringSet(C.UI_NAVIGATION_TABS, null)?.toSortedSet()
                val defaultPage = prefs.getString(C.UI_DEFAULT_PAGE, null)
                if (tabs != null || defaultPage != null) {
                    val set = tabs ?: setOf("0", "1", "2", "3")
                    val default = defaultPage ?: "1"
                    val list = "0:${if (default == "0") "1" else "0"}:${if (set.contains("0")) "1" else "0"}," +
                            "1:${if (default == "1") "1" else "0"}:${if (set.contains("1")) "1" else "0"}," +
                            "2:${if (default == "2") "1" else "0"}:${if (set.contains("2")) "1" else "0"}," +
                            "3:${if (default == "3") "1" else "0"}:${if (set.contains("3")) "1" else "0"}"
                    putString(C.UI_NAVIGATION_TAB_LIST, list)
                }
                val defaultFollowPage = prefs.getString(C.UI_FOLLOW_DEFAULT_PAGE, null)
                if (defaultFollowPage != null) {
                    val list = "0:${if (defaultFollowPage == "3") "1" else "0"}:1," +
                            "1:${if (defaultFollowPage == "0") "1" else "0"}:1," +
                            "2:${if (defaultFollowPage == "1") "1" else "0"}:1," +
                            "3:${if (defaultFollowPage == "2") "1" else "0"}:1"
                    putString(C.UI_FOLLOWING_TABS, list)
                }
                val defaultSavedPage = prefs.getString(C.UI_SAVED_DEFAULT_PAGE, null)
                if (defaultSavedPage != null) {
                    val list = "0:${if (defaultSavedPage == "0") "1" else "0"}:1," +
                            "1:${if (defaultSavedPage == "1") "1" else "0"}:1"
                    putString(C.UI_SAVED_TABS, list)
                }
            }
        }
        if (version < 12) {
            prefs.edit {
                if (!prefs.getBoolean("ui_theme_rounded_corners", true)) {
                    putString(C.UI_THEME_ROUNDED_CORNERS, "2")
                }
            }
        }
        if (version < 13) {
            prefs.edit {
                putString(C.NETWORK_LIBRARY, C.AUTOMATIC)
                prefs.getString("playerRewind", null)?.toLongOrNull()?.let {
                    putString(C.PLAYER_REWIND, (it / 1000).toString())
                }
                prefs.getString("playerForward", null)?.toLongOrNull()?.let {
                    putString(C.PLAYER_FORWARD, (it / 1000).toString())
                }
                putInt(C.SETTINGS_VERSION, 13)
            }
        }
        if (version < 14) {
            prefs.edit {
                when {
                    prefs.contains(C.PLAYER_VAFT_ENABLED) && !prefs.contains(C.PLAYER_HIDE_VAFT_OUTPUT) -> {
                        putBoolean(C.PLAYER_HIDE_VAFT_OUTPUT, prefs.getBoolean(C.PLAYER_VAFT_ENABLED, false))
                    }
                }
                putInt(C.SETTINGS_VERSION, 14)
            }
        }
        if (version < 15) {
            // GeckoView is now the only account authority. Do not let an old OAuth cache make
            // the profile look signed in; preserve an already-imported Gecko session.
            val hasWebSession = !tokenPrefs().getString(C.GQL_TOKEN_WEB, null).isNullOrBlank()
            tokenPrefs().edit {
                // A legacy Helix credential is never valid for the Gecko account.
                remove(C.TOKEN)
                remove(C.TOKEN_CLIENT_ID)
                if (!hasWebSession) {
                    remove(C.USER_ID)
                    remove(C.USERNAME)
                    remove(C.TOKEN_SCOPES)
                }
            }
            prefs.edit {
                putString(C.GQL_CLIENT_ID_WEB, C.DEFAULT_GQL_CLIENT_ID_WEB)
                putInt(C.SETTINGS_VERSION, 15)
            }
        }
        SettingsMigration.migrate(this, freshInstall = freshInstall)
    }
}
