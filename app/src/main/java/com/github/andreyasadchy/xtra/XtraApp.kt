package com.github.andreyasadchy.xtra

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.app.Application
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.os.StrictMode
import androidx.core.content.edit
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.disk.DiskCache
import coil3.SingletonImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.network.NetworkClient
import coil3.network.NetworkFetcher
import coil3.network.NetworkHeaders
import coil3.network.NetworkRequest
import coil3.network.NetworkResponse
import coil3.network.NetworkResponseBody
import coil3.network.DeDupeConcurrentRequestStrategy
import coil3.network.okhttp.asNetworkClient
import com.github.andreyasadchy.xtra.util.coil.EmoteTraffic
import okhttp3.Dispatcher
import coil3.util.DebugLogger
import com.github.andreyasadchy.xtra.util.BuildMetadata
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.ui.main.MainActivity
import com.github.andreyasadchy.xtra.ui.settings.SettingsRestoreCoordinator
import com.github.andreyasadchy.xtra.util.NetworkUtils
import com.github.andreyasadchy.xtra.util.PocketTouchGuard
import com.github.andreyasadchy.xtra.util.MainLooperStallWatchdog
import com.github.andreyasadchy.xtra.util.coil.EmoteCacheStrategy
import com.github.andreyasadchy.xtra.util.coil.EmoteRoutingDiskCache
import com.github.andreyasadchy.xtra.util.prefs
import com.github.andreyasadchy.xtra.util.tokenPrefs
import com.github.andreyasadchy.xtra.repository.auth.AuthSessionStore
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsCategory
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsField
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsFieldKey
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsPhase
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsSeverity
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsTransport
import com.github.andreyasadchy.xtra.repository.streamfeed.StreamFeedPrewarmScheduler
import com.github.andreyasadchy.xtra.ui.main.LiveNotificationScheduler
import com.github.andreyasadchy.xtra.ui.main.LiveNotificationRealtimeEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.filter
import okio.Buffer
import okio.Path.Companion.toOkioPath
import org.conscrypt.Conscrypt
import java.security.Security

class XtraApp : Application(), SingletonImageLoader.Factory, androidx.work.Configuration.Provider, GlideClientProvider {
    override val glideClient get() = xtraModule.okHttpClient.value

    override val workManagerConfiguration: androidx.work.Configuration
        get() = androidx.work.Configuration.Builder().build()

    companion object {
        lateinit var INSTANCE: Application
        private const val BYTES_PER_MIB = 1024L * 1024L
        private const val KEY_LAST_DIAGNOSTIC_EXIT_TIMESTAMP = "diagnostics_last_process_exit_timestamp"
        private const val EMOTE_CACHE_ALLOCATION_NUMERATOR = 2L
        private const val EMOTE_CACHE_ALLOCATION_DENOMINATOR = 3L
        private const val MILLIS_PER_DAY = 24L * 60 * 60 * 1000
    }

    lateinit var xtraModule: XtraModule
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val accountCleanupMutex = Mutex()

    @Volatile
    var isInForeground: Boolean = false
        private set
    private var startedActivityCount = 0
    private var backgroundStartedElapsedMs: Long? = null
    private var restoreMigrationPending = false
    private var deferredStartupTasksStarted = false

    internal val hasPendingSettingsRestoreMigration: Boolean
        get() = restoreMigrationPending

    override fun onCreate() {
        super.onCreate()
        INSTANCE = this
        // GeckoView owns its child processes. They must not touch the main
        // database, run restore migrations, or start a second auth scheduler.
        val processName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Application.getProcessName()
        } else {
            getSystemService(ActivityManager::class.java)?.runningAppProcesses
                ?.firstOrNull { it.pid == Process.myPid() }?.processName
        }
        if (processName != null && processName != packageName) return
        BuildMetadata.initialize(this)
        com.github.andreyasadchy.xtra.player.hls.VaftPlaylistCapture.initialize(this)
        if (BuildConfig.PERF_DIAGNOSTICS) {
            StrictMode.setThreadPolicy(
                StrictMode.ThreadPolicy.Builder()
                    .detectDiskReads()
                    .detectDiskWrites()
                    .detectNetwork()
                    .penaltyLog()
                    .build(),
            )
            StrictMode.setVmPolicy(
                StrictMode.VmPolicy.Builder()
                    .detectLeakedClosableObjects()
                    .penaltyLog()
                    .build(),
            )
        }
        MainLooperStallWatchdog.start()
        val pendingSettingsRestore = SettingsRestoreCoordinator.installPendingDatabase(this)
        xtraModule = XtraModule(this)
        if (pendingSettingsRestore) {
            val database = xtraModule.database
            try {
                SettingsRestoreCoordinator.finishAfterDatabaseValidation(this)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                database.close()
                runCatching { com.github.andreyasadchy.xtra.util.DatabaseRestoreRecovery.rollback(this) }
                SettingsRestoreCoordinator.failAfterBootstrap(this, error.message)
                startActivity(android.content.Intent(this, MainActivity::class.java).apply {
                    addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK)
                })
                kotlin.system.exitProcess(1)
            }
        }
        restoreMigrationPending = pendingSettingsRestore && SettingsRestoreCoordinator.hasPendingSettingsMigration(this)
        applicationScope.launch(Dispatchers.IO) {
            // Start rescheduling in parallel with activity inflation. Earlier callers
            // can still initialize the same singleton through Configuration.Provider.
            androidx.work.WorkManager.getInstance(this@XtraApp)
            recordPreviousProcessExit()
        }
        registerActivityLifecycleCallbacks(createActivityLifecycleCallbacks())
        PocketTouchGuard.install(this)
        if (!restoreMigrationPending) startDeferredStartupTasks()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val conscrypt = Conscrypt.newProvider()
            Security.insertProviderAt(conscrypt, 1)
        }
    }

    private fun recordPreviousProcessExit() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val logger = xtraModule.diagnosticsLogger
        if (!logger.isEnabled) return
        val reportableReasons = setOf(
            ApplicationExitInfo.REASON_ANR,
            ApplicationExitInfo.REASON_CRASH,
            ApplicationExitInfo.REASON_CRASH_NATIVE,
            ApplicationExitInfo.REASON_LOW_MEMORY,
            ApplicationExitInfo.REASON_SIGNALED,
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE,
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE,
            ApplicationExitInfo.REASON_DEPENDENCY_DIED,
        )
        val lastReportedTimestamp = prefs().getLong(KEY_LAST_DIAGNOSTIC_EXIT_TIMESTAMP, 0L)
        val previousExit = runCatching {
            getSystemService(ActivityManager::class.java)
                ?.getHistoricalProcessExitReasons(packageName, 0, 8)
                ?.firstOrNull { exit ->
                    exit.processName == packageName &&
                        exit.timestamp > lastReportedTimestamp &&
                        exit.reason in reportableReasons
                }
        }.getOrNull() ?: return
        val reason = processExitReason(previousExit.reason)
        logger.event(
            category = DiagnosticsCategory.PLAYBACK,
            severity = if (previousExit.reason == ApplicationExitInfo.REASON_CRASH ||
                previousExit.reason == ApplicationExitInfo.REASON_CRASH_NATIVE ||
                previousExit.reason == ApplicationExitInfo.REASON_ANR
            ) DiagnosticsSeverity.ERROR else DiagnosticsSeverity.WARN,
            transport = DiagnosticsTransport.LOCAL,
            operation = "app_process",
            event = "previous_process_exit",
            phase = DiagnosticsPhase.ERROR,
            code = reason,
            fields = listOf(
                DiagnosticsField(DiagnosticsFieldKey.PROCESS_EXIT_REASON, reason),
                DiagnosticsField(DiagnosticsFieldKey.PROCESS_IMPORTANCE, previousExit.importance.toString()),
                DiagnosticsField(DiagnosticsFieldKey.EXIT_TIMESTAMP_MS, previousExit.timestamp.toString()),
                DiagnosticsField(DiagnosticsFieldKey.EXIT_STATUS_CODE, previousExit.status.toString()),
            ),
        )
        prefs().edit { putLong(KEY_LAST_DIAGNOSTIC_EXIT_TIMESTAMP, previousExit.timestamp) }
    }

    private fun processExitReason(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_ANR -> "anr"
        ApplicationExitInfo.REASON_CRASH -> "crash"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "native_crash"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "low_memory"
        ApplicationExitInfo.REASON_SIGNALED -> "signaled"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "excessive_resource_usage"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "initialization_failure"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "dependency_died"
        else -> "other_$reason"
    }

    internal fun completeRestoredSettingsMigration() {
        if (!restoreMigrationPending) return
        SettingsRestoreCoordinator.completeAfterSettingsMigration(this)
        restoreMigrationPending = false
        startDeferredStartupTasks()
    }

    internal fun rollbackRestoredSettingsMigration(error: Throwable) {
        if (!restoreMigrationPending) throw error
        xtraModule.database.close()
        runCatching { com.github.andreyasadchy.xtra.util.DatabaseRestoreRecovery.rollback(this) }
            .exceptionOrNull()
            ?.let(error::addSuppressed)
        SettingsRestoreCoordinator.failAfterBootstrap(this, error.message)
        restoreMigrationPending = false
    }

    private fun startDeferredStartupTasks() {
        if (deferredStartupTasksStarted) return
        deferredStartupTasksStarted = true
        // Chat notification bubbles are temporarily disabled. Clear state left by older builds.
        applicationScope.launch(Dispatchers.IO) {
            xtraModule.chatBubbleManager.retire()
        }
        // Restore persisted Live Update notifications as soon as the process starts. The
        // managers only consume existing state here; they do not create a new network source.
        applicationScope.launch(Dispatchers.IO) {
            if (prefs().contains(C.PREDICTION_LIVE_UPDATE_SNAPSHOT)) {
                xtraModule.predictionLiveUpdateManager
            }
            if (prefs().contains(C.DROPS_LIVE_UPDATE_SNAPSHOT)) {
                xtraModule.dropsLiveUpdateManager
            }
        }
        reconcilePendingAccountScopedState()
        applicationScope.launch(Dispatchers.IO) {
            val maintainer = xtraModule.authSessionMaintainer
            maintainer.start(applicationScope)
            maintainer.authenticationChangeGeneration
                .filter { it > 0L }
                .collect {
                    LiveNotificationScheduler.requestImmediateReconciliation(
                        this@XtraApp,
                        reason = "authentication_changed",
                    )
                }
        }
    }

    private fun createActivityLifecycleCallbacks(): ActivityLifecycleCallbacks = object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: android.app.Activity) {
                val wasInBackground = startedActivityCount == 0
                startedActivityCount += 1
                isInForeground = true
                if (wasInBackground) {
                    val awayMs = backgroundStartedElapsedMs?.let { (SystemClock.elapsedRealtime() - it).coerceAtLeast(0L) }
                    if (awayMs != null) {
                        LiveNotificationRealtimeEngine.onVisibilityChanged()
                        StreamFeedPrewarmScheduler.recordBackgroundReturn(this@XtraApp, awayMs)
                        xtraModule.streamFeedRefreshCoordinator.onAppForeground(awayMs)
                        xtraModule.gameFeedRefreshCoordinator.onAppForeground(awayMs)
                    }
                    backgroundStartedElapsedMs = null
                    StreamFeedPrewarmScheduler.cancel(this@XtraApp)
                    xtraModule.onStreamPreloadAppForeground()
                }
            }

            override fun onActivityStopped(activity: android.app.Activity) {
                startedActivityCount = (startedActivityCount - 1).coerceAtLeast(0)
                isInForeground = startedActivityCount > 0
                if (!isInForeground) {
                    backgroundStartedElapsedMs = SystemClock.elapsedRealtime()
                    LiveNotificationRealtimeEngine.onVisibilityChanged()
                    StreamFeedPrewarmScheduler.schedule(this@XtraApp)
                    xtraModule.onStreamPreloadAppBackground()
                }
            }

            override fun onActivityCreated(activity: android.app.Activity, savedInstanceState: android.os.Bundle?) = Unit
            override fun onActivityResumed(activity: android.app.Activity) = Unit
            override fun onActivityPaused(activity: android.app.Activity) = Unit
            override fun onActivitySaveInstanceState(activity: android.app.Activity, outState: android.os.Bundle) = Unit
            override fun onActivityDestroyed(activity: android.app.Activity) = Unit
        }

    internal fun scheduleAccountScopedStateCleanup(userId: String?, login: String?) {
        val sessionStore = AuthSessionStore(prefs(), tokenPrefs())
        if (!sessionStore.markAccountCleanupPending(userId, login)) return
        reconcilePendingAccountScopedState()
    }

    private fun reconcilePendingAccountScopedState() {
        applicationScope.launch(Dispatchers.IO) {
            accountCleanupMutex.withLock {
                val sessionStore = AuthSessionStore(prefs(), tokenPrefs())
                val pending = sessionStore.pendingAccountCleanups()
                if (pending.isEmpty()) return@withLock
                val globalCleanupSucceeded = runCatching {
                    clearAccountScopedState(
                        disableScheduler = { LiveNotificationScheduler.disable(this@XtraApp) },
                        disableNotifications = {
                            prefs().edit {
                                putBoolean(C.LIVE_NOTIFICATIONS_ENABLED, false)
                                putBoolean(C.WATCH_STREAK_PROTECTION_ENABLED, false)
                            }
                        },
                        clearNotificationState = { xtraModule.notificationsRepository.clearNotificationState() },
                        clearTwitchInboxState = {
                            xtraModule.twitchNotificationsRepository.clearAccountState()
                            xtraModule.whispersRepository.clearAccountState()
                        },
                        clearWatchStreakState = { xtraModule.watchStreakReminderStateStore.clear() },
                        clearAccountMetadata = {},
                    )
                }.isSuccess
                if (!globalCleanupSucceeded) return@withLock
                pending.forEach { target ->
                    runCatching {
                        val activeSession = sessionStore.read()
                        val belongsToActiveAccount = when {
                            !target.userId.isNullOrBlank() -> target.userId == activeSession?.userId
                            !target.login.isNullOrBlank() -> target.login.equals(activeSession?.login, ignoreCase = true)
                            else -> false
                        }
                        if (!belongsToActiveAccount) {
                            xtraModule.metadataCache.clearAccount(target.userId, target.login)
                        }
                        check(sessionStore.clearAccountCleanup(target))
                    }
                }
            }
        }
    }

    @OptIn(ExperimentalCoilApi::class)
    override fun newImageLoader(context: PlatformContext): ImageLoader {
        val preferences = context.prefs()
        val imageCacheSizeMib = preferences.getInt(
            C.IMAGE_DISK_CACHE_SIZE_MIB,
            C.IMAGE_DISK_CACHE_SIZE_MIB_DEFAULT,
        ).coerceIn(C.IMAGE_DISK_CACHE_SIZE_MIB_MIN, C.IMAGE_DISK_CACHE_SIZE_MIB_MAX)
        val totalImageCacheBytes = imageCacheSizeMib * BYTES_PER_MIB
        val emoteDiskCacheBytes = totalImageCacheBytes * EMOTE_CACHE_ALLOCATION_NUMERATOR /
            EMOTE_CACHE_ALLOCATION_DENOMINATOR
        val otherImageDiskCacheBytes = totalImageCacheBytes - emoteDiskCacheBytes
        val emoteRevalidationDays = preferences.getInt(
            C.EMOTE_CACHE_REVALIDATION_DAYS,
            C.EMOTE_CACHE_REVALIDATION_DAYS_DEFAULT,
        ).coerceIn(C.EMOTE_CACHE_REVALIDATION_DAYS_MIN, C.EMOTE_CACHE_REVALIDATION_DAYS_MAX)
        val emoteCacheMaxAgeMs = emoteRevalidationDays * MILLIS_PER_DAY
        val imageDiskCache = EmoteRoutingDiskCache(
            emotes = DiskCache.Builder()
                .directory(context.cacheDir.resolve("coil3_disk_cache").toOkioPath())
                .maxSizeBytes(emoteDiskCacheBytes)
                .build(),
            other = DiskCache.Builder()
                .directory(context.cacheDir.resolve("coil3_other_disk_cache").toOkioPath())
                .maxSizeBytes(otherImageDiskCacheBytes)
                .build(),
        )
        applicationScope.launch(Dispatchers.IO) {
            imageDiskCache.clearOversizedCaches()
        }
        return ImageLoader.Builder(context).apply {
            // Emotes keep Coil's original folder and get their own budget; other images cannot evict them.
            diskCache { imageDiskCache }
            if (BuildConfig.DEBUG) {
                logger(DebugLogger())
            }
            components {
                val networkLibrary = prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP)
                when {
                    networkLibrary == C.HTTP_ENGINE && xtraModule.httpEngine.value != null -> @SuppressLint("NewApi") {
                        add(NetworkFetcher.Factory(
                            networkClient = {
                                object : NetworkClient {
                                    override suspend fun <T> executeRequest(request: NetworkRequest, block: suspend (NetworkResponse) -> T): T {
                                        request.extras[EmoteTraffic.key]?.awaitVisibleCell()
                                        val requestBody = request.body?.let {
                                            val buffer = Buffer()
                                            it.writeTo(buffer)
                                            buffer.readByteArray()
                                        }
                                        val requestMillis = System.currentTimeMillis()
                                        val response = suspendCancellableCoroutine { continuation ->
                                            val timeout = NetworkUtils.HttpEngineStreamingTimeout()
                                            val request = xtraModule.httpEngine.value!!.newUrlRequestBuilder(
                                                request.url,
                                                xtraModule.httpExecutor.value,
                                                NetworkUtils.StreamingUrlCallback(continuation, timeout)
                                            ).apply {
                                                request.headers.asMap().forEach { entry ->
                                                    entry.value.forEach {
                                                        addHeader(entry.key, it)
                                                    }
                                                }
                                                requestBody?.let {
                                                    setUploadDataProvider(NetworkUtils.ByteArrayUploadProvider(requestBody), xtraModule.httpExecutor.value)
                                                }
                                                setHttpMethod(request.method)
                                            }.build()
                                            timeout.start(request)
                                            request.start()
                                            continuation.invokeOnCancellation {
                                                request.cancel()
                                                timeout.stop()
                                            }
                                        }
                                        val responseMillis = System.currentTimeMillis()
                                        return block(
                                            NetworkResponse(
                                                code = response.info.httpStatusCode,
                                                requestMillis = requestMillis,
                                                responseMillis = responseMillis,
                                                headers = NetworkHeaders.Builder().apply {
                                                    response.info.headers.asList.forEach {
                                                        add(it.key, it.value)
                                                    }
                                                }.build(),
                                                body = response.body.let(::NetworkResponseBody),
                                            )
                                        )
                                    }
                                }
                            },
                            concurrentRequestStrategy = { DeDupeConcurrentRequestStrategy() },
                            cacheStrategy = { EmoteCacheStrategy(maxAgeMs = emoteCacheMaxAgeMs) }
                        ))
                    }
                    else -> {
                        add(NetworkFetcher.Factory(
                            networkClient = {
                                val client = xtraModule.okHttpClient.value
                                // Share sockets and client configuration, but keep a picker scroll
                                // from queueing live chat behind dozens of same-CDN requests.
                                fun imageClient(perHost: Int) = client.newBuilder()
                                    .dispatcher(Dispatcher().apply { maxRequestsPerHost = perHost })
                                    .build().asNetworkClient()
                                val chat = imageClient(8)
                                val picker = imageClient(10)
                                val previews = imageClient(6)
                                val other = client.asNetworkClient()
                                object : NetworkClient {
                                    override suspend fun <T> executeRequest(
                                        request: NetworkRequest,
                                        block: suspend (NetworkResponse) -> T,
                                    ): T {
                                        val traffic = request.extras[EmoteTraffic.key]
                                        traffic?.awaitVisibleCell()
                                        val network = when (traffic) {
                                            EmoteTraffic.CHAT -> chat
                                            EmoteTraffic.PICKER, EmoteTraffic.PICKER_ANIMATION -> picker
                                            EmoteTraffic.PREVIEW -> previews
                                            null -> other
                                        }
                                        return network.executeRequest(request, block)
                                    }
                                }
                            },
                            concurrentRequestStrategy = { DeDupeConcurrentRequestStrategy() },
                            cacheStrategy = { EmoteCacheStrategy(maxAgeMs = emoteCacheMaxAgeMs) }
                        ))
                    }
                }
            }
        }.build()
    }
}
