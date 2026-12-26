package com.github.andreyasadchy.xtra.util.updater

import android.app.DownloadManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import androidx.core.content.edit
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.github.andreyasadchy.xtra.BuildConfig
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsCategory
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsField
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsFieldKey
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsLogger
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsTransport
import com.github.andreyasadchy.xtra.ui.main.MainActivity
import com.github.andreyasadchy.xtra.util.BuildMetadata
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import com.github.andreyasadchy.xtra.util.tokenPrefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

internal fun isUpdateNotificationSuppressed(
    preferences: SharedPreferences,
    releaseId: String,
    now: Long,
): Boolean {
    return preferences.getString(C.UPDATE_NOTIFIED_VERSION, null) == releaseId &&
        preferences.getLong(C.UPDATE_NOTIFICATION_SUPPRESSED_UNTIL, 0L) > now
}

/** Owns the single persisted update state shared by automatic and manual checks. */
@Suppress("ApplySharedPref", "UseKtx")
class UpdateRepository(
    private val context: Context,
    private val releaseClient: ReleaseSource,
    private val downloadStore: UpdateDownloadStore? = runCatching {
        context.getSystemService(DownloadManager::class.java)
    }.getOrNull()?.let { AndroidUpdateDownloadStore(context, it) },
    private val installPreparer: UpdateInstallPreparer = UpdateInstaller(context),
    private val installSessionStore: UpdateInstallSessionStore = AndroidUpdateInstallSessionStore(context),
    private val coroutineDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val foregroundChecker: () -> Boolean = {
        (context.applicationContext as? XtraApp)?.isInForeground == true
    },
    private val pendingInstallStarter: (Intent) -> Unit = { intent ->
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    },
    private val supportedAbis: () -> List<String> = { Build.SUPPORTED_ABIS?.toList().orEmpty() },
    private val diagnosticsLogger: DiagnosticsLogger? = null,
) {

    private val preferences = context.tokenPrefs()
    private val settingsPreferences = context.prefs()
    private val scope = CoroutineScope(SupervisorJob() + coroutineDispatcher)
    private val ready = CompletableDeferred<Unit>()
    private val historyJson = Json { ignoreUnknownKeys = true }
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    private val _releaseHistory = MutableStateFlow<List<UpdateRelease>>(emptyList())
    private val _releaseHistoryComplete = MutableStateFlow(false)
    /** A one-shot event backed by a persisted prompt marker for lifecycle gaps. */
    private val _automaticPromptEvents = MutableSharedFlow<UpdateRelease>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private val resetGeneration = AtomicLong(0L)
    private var checkJob: Job? = null
    @Volatile
    private var activeCheckJob: Job? = null
    private val checkLock = Mutex()
    private val downloadMonitor = downloadStore?.let { store ->
        UpdateDownloadMonitor(store, scope)
    }
    private val downloadTelemetry = UpdateDownloadTelemetry(preferences)
    // Lock order is check -> install -> download. Check claims install ownership for its state
    // transition and each result publication; download and install callbacks must take their
    // corresponding lock before inspecting or publishing ownership-backed state.
    private val downloadLock = Mutex()
    private val installLock = Mutex()
    private var activeDownloadId: Long? = preferences.getLong(C.UPDATE_DOWNLOAD_ID, -1L).takeIf { it >= 0L }
    private var activeDownloadDiagnosticsToken: DiagnosticsLogger.RequestToken? = null
    private var activeInstallSessionId: Int? = preferences.getInt(C.UPDATE_INSTALL_SESSION_ID, -1).takeIf { it >= 0 }
    private var activeInstallDiagnosticsToken: DiagnosticsLogger.RequestToken? = null
    private var activeInstallReleaseId: String? = preferences.getString(C.UPDATE_INSTALL_RELEASE_ID, null)
    private var installCommitStarted: Boolean = preferences.getBoolean(C.UPDATE_INSTALL_COMMIT_STARTED, false)
    private val installGate = UpdateInstallGate(activeInstallSessionId)
    private var pendingInstallIntent: Intent? = preferences.getString(C.UPDATE_INSTALL_PENDING_INTENT, null)?.let { encoded ->
        runCatching { Intent.parseUri(encoded, Intent.URI_INTENT_SCHEME) }.getOrNull()
    }
    private var pendingInstallLaunchAttempted = false
    private var lastCheckNetworkLibrary: String? = null
    private var lastCheckUrl: String = C.DEFAULT_UPDATE_URL

    val state: StateFlow<UpdateState> = _state.asStateFlow()
    val releaseHistory: StateFlow<List<UpdateRelease>> = _releaseHistory.asStateFlow()
    val releaseHistoryComplete: StateFlow<Boolean> = _releaseHistoryComplete.asStateFlow()
    val automaticPromptEvents: SharedFlow<UpdateRelease> = _automaticPromptEvents.asSharedFlow()

    init {
        scope.launch {
            try {
                val persistedHistory = loadPersistedReleaseHistory()
                _releaseHistory.value = persistedHistory
                _releaseHistoryComplete.value = loadPersistedReleaseHistoryComplete(persistedHistory)
                compactPersistedReleaseHistory(persistedHistory)
                recoverPersistedState()
            } finally {
                ready.complete(Unit)
            }
        }
    }

    fun check(networkLibrary: String?, url: String = C.DEFAULT_UPDATE_URL, automatic: Boolean = false) {
        if (isRateLimitCooldownActive()) return
        val generation = resetGeneration.get()
        if (checkJob?.isActive == true || _state.value is UpdateState.Checking || _state.value.isLongRunningUpdateOperation()) return
        lastCheckNetworkLibrary = networkLibrary
        lastCheckUrl = url
        checkJob = scope.launch {
            checkInternal(networkLibrary, url, automatic, generation)
        }
    }

    private suspend fun checkInternal(
        networkLibrary: String?,
        url: String,
        automatic: Boolean,
        generation: Long,
    ) {
        checkLock.withLock {
            val executingJob = coroutineContext[Job]
            activeCheckJob = executingJob
            var activeCheck: CheckStart? = null
            var diagnosticsToken: DiagnosticsLogger.RequestToken? = null
            try {
                    ready.await()
                    ensureCurrentCheck(generation)
                    if (isRateLimitCooldownActive()) return@withLock
                    val checkStart = installLock.withLock {
                        if (activeInstallSessionId != null ||
                            _state.value is UpdateState.Checking ||
                            _state.value.isLongRunningUpdateOperation()
                        ) {
                            null
                        } else {
                            CheckStart(_state.value, activeInstallSessionId).also {
                                _state.value = UpdateState.Checking
                            }
                        }
                    } ?: return@withLock
                    activeCheck = checkStart
                    diagnosticsToken = diagnosticsLogger?.takeIf { it.isEnabled }?.beginRequest(
                        category = DiagnosticsCategory.UPDATER,
                        transport = DiagnosticsTransport.UPDATER,
                        operation = "update_check",
                        fields = updateDiagnosticsFields(networkLibrary, url),
                    )
                    val previousState = checkStart.previousState
                    val preservedAction = previousState.preservedAction()
                    markAttempted()
                    var stage = UpdateStage.CHECK
                    try {
                        val response = releaseClient.fetch(url, networkLibrary)
                        ensureCurrentCheck(generation)
                        stage = UpdateStage.PARSE
                        val parsed = ReleaseParser.parse(response, url)
                        ensureCurrentCheck(generation)
                        val release = (parsed as? ReleaseParseResult.Success)?.release
                            ?: throw UpdateException((parsed as ReleaseParseResult.Failure).error, stage = UpdateStage.PARSE)
                        // Older clients stripped the marker with the GitHub attribution. Keep
                        // their complete history usable offline until we can refresh it in full.
                        val cached = _releaseHistoryComplete.value && _releaseHistory.value.any { it.id == release.id }
                        val notesVersion = preferences.getInt(C.UPDATE_RELEASE_HISTORY_NOTES_VERSION, 0)
                        if (!cached || notesVersion != RELEASE_HISTORY_NOTES_VERSION) {
                            when (val history = fetchReleaseHistory(url, networkLibrary, generation)) {
                                is ReleaseHistoryResult.Complete -> updateReleaseHistory(
                                    releases = listOf(release) + history.releases,
                                    complete = true,
                                )
                                is ReleaseHistoryResult.Partial -> if (!cached) updateReleaseHistory(
                                    releases = listOf(release) + history.releases,
                                    complete = false,
                                )
                                ReleaseHistoryResult.Unavailable -> if (!cached) markReleaseHistoryIncomplete()
                            }
                        } else {
                            // Refresh the cached latest release from the canonical release body.
                            // This also repairs entries saved by older versions that combined the
                            // body with compare commits.
                            updateReleaseHistory(listOf(release), complete = true)
                        }
                        ensureCurrentCheck(generation)
                        val now = System.currentTimeMillis()
                        val deferred = isDeferred(release)
                        val decision = UpdatePolicy.decide(
                            installedVersionName = BuildConfig.VERSION_NAME,
                            installedBuildNumber = installedBuildNumber,
                            release = release,
                            ignoredReleaseId = ignoredReleaseId,
                            automatic = automatic,
                            deferred = deferred,
                        )
                        when (decision) {
                            UpdateDecision.Available -> {
                                stage = UpdateStage.ASSET_SELECTION
                                val asset = UpdatePolicy.selectAsset(release, supportedAbis()).getOrElse { throw it }
                                val selectedRelease = release.copy(expectedSha256 = release.expectedSha256For(asset))
                                publishCheckResult(generation, checkStart.installSessionId) {
                                    // Serialize candidate replacement with UI-triggered downloads.
                                    // Whichever operation gets this lock first owns the old
                                    // candidate; the other operation revalidates persisted state.
                                    replacePersistedRelease(release, asset)
                                    restoreDownloadOrShow(selectedRelease)
                                    val finalState = when (val current = _state.value) {
                                        is UpdateState.Available -> current.copy(
                                            release = selectedRelease,
                                            previouslySkipped = isSkipped(selectedRelease),
                                            previouslyDeferred = !automatic && deferred,
                                        )
                                        is UpdateState.Skipped -> if (!automatic && isSkipped(selectedRelease)) {
                                            UpdateState.Available(selectedRelease, previouslySkipped = true, previouslyDeferred = false)
                                        } else {
                                            current
                                        }
                                        is UpdateState.Deferred -> if (!automatic && deferred) {
                                            UpdateState.Available(selectedRelease, previouslyDeferred = true)
                                        } else {
                                            current
                                        }
                                        else -> current
                                    }
                                    if (automatic && finalState is UpdateState.Available &&
                                        finalState.release.id == selectedRelease.id
                                    ) {
                                        ensureCurrentCheck(generation)
                                        preferences.edit()
                                            .putString(C.UPDATE_AUTOMATIC_PROMPT_VERSION, selectedRelease.id)
                                            .commit()
                                    }
                                    _state.value = finalState
                                    if (automatic && finalState is UpdateState.Available &&
                                        finalState.release.id == selectedRelease.id
                                    ) {
                                        _automaticPromptEvents.tryEmit(selectedRelease)
                                        if (!foregroundChecker()) {
                                            postUpdateAvailableNotification(selectedRelease)
                                        }
                                    }
                                }
                            }
                            UpdateDecision.Current -> {
                                publishCheckResult(generation, checkStart.installSessionId) {
                                    clearReleaseAndDownload()
                                    _state.value = UpdateState.UpToDate(release, now)
                                }
                            }
                            UpdateDecision.Ignored -> {
                                publishCheckResult(generation, checkStart.installSessionId) {
                                    discardStalePersistedRelease(release.id)
                                    _state.value = UpdateState.Skipped(release)
                                }
                            }
                            UpdateDecision.Deferred -> {
                                publishCheckResult(generation, checkStart.installSessionId) {
                                    discardStalePersistedRelease(release.id)
                                    _state.value = UpdateState.Deferred(release)
                                }
                            }
                        }
                        ensureCurrentCheck(generation)
                        markSuccessful(now)
                        diagnosticsLogger?.finishRequest(
                            diagnosticsToken,
                            successful = true,
                            code = decision::class.simpleName?.lowercase() ?: "completed",
                            fields = listOf(
                                DiagnosticsField(DiagnosticsFieldKey.STATE, updateStateName(_state.value)),
                                DiagnosticsField(DiagnosticsFieldKey.COUNT, _releaseHistory.value.size.toString()),
                            ),
                        )
                    } catch (cancellation: CancellationException) {
                        diagnosticsLogger?.finishRequest(
                            diagnosticsToken,
                            successful = false,
                            code = "cancelled",
                            fields = listOf(DiagnosticsField(DiagnosticsFieldKey.STATE, "cancelled")),
                        )
                        throw cancellation
                    } catch (error: Throwable) {
                        if (error is CancellationException) throw error
                        if (automatic && previousState is UpdateState.Deferred && isDeferred(previousState.release)) {
                            publishCheckResult(generation, checkStart.installSessionId) {
                                _state.value = previousState
                            }
                            diagnosticsLogger?.finishRequest(
                                diagnosticsToken,
                                successful = true,
                                code = "deferred",
                                fields = listOf(DiagnosticsField(DiagnosticsFieldKey.STATE, "deferred")),
                            )
                            return@withLock
                        }
                        val errorStage = (error as? UpdateException)?.stage ?: stage
                        val cause = UpdateErrorMapper.fromThrowable(error)
                        if (cause == UpdateError.RateLimited) {
                            markRateLimited((error as? UpdateException)?.retryAtMillis)
                        }
                        publishCheckResult(generation, checkStart.installSessionId) {
                            _state.value = UpdateState.Error(
                                stage = errorStage,
                                cause = cause,
                                retryable = UpdatePolicy.isRetryable(errorStage, cause),
                                release = preservedAction?.release,
                                artifact = preservedAction?.artifact,
                                preservedAction = preservedAction?.action,
                            )
                        }
                        diagnosticsLogger?.finishRequest(
                            diagnosticsToken,
                            successful = false,
                            code = "check_failed",
                            fields = listOf(DiagnosticsField(DiagnosticsFieldKey.STATE, errorStage.name.lowercase())),
                        )
                    }
                } catch (cancellation: CancellationException) {
                    val check = activeCheck
                    if (check != null && generation == resetGeneration.get()) {
                        withContext(NonCancellable) {
                            installLock.withLock {
                                if (_state.value is UpdateState.Checking &&
                                    activeInstallSessionId == check.installSessionId
                                ) {
                                    _state.value = check.previousState
                                }
                            }
                        }
                    }
                    throw cancellation
                } finally {
                    if (activeCheckJob === executingJob) {
                        activeCheckJob = null
                    }
                }
            }
        }

    private suspend fun publishCheckResult(
        generation: Long,
        expectedInstallSessionId: Int?,
        result: suspend () -> Unit,
    ) {
        installLock.withLock {
            downloadLock.withLock {
                ensureCheckCanPublish(generation, expectedInstallSessionId)
                result()
            }
        }
    }

    fun checkIfDue(networkLibrary: String?, url: String = C.DEFAULT_UPDATE_URL) {
        if (!automaticCheckIsDue()) return
        check(networkLibrary, url, automatic = true)
    }

    suspend fun checkIfDueAndWait(
        networkLibrary: String?,
        url: String = C.DEFAULT_UPDATE_URL,
        force: Boolean = false,
    ): Boolean {
        if (isRateLimitCooldownActive() || (!force && !automaticCheckIsDue())) return false
        if (checkJob?.isActive == true || _state.value is UpdateState.Checking ||
            _state.value.isLongRunningUpdateOperation()
        ) return false
        lastCheckNetworkLibrary = networkLibrary
        lastCheckUrl = url
        checkInternal(networkLibrary, url, automatic = true, generation = resetGeneration.get())
        return true
    }

    suspend fun awaitReady() {
        ready.await()
    }

    fun dismissUpdateNotification() {
        runCatching {
            NotificationManagerCompat.from(context).cancel(UPDATE_NOTIFICATION_ID)
        }
    }

    fun hasPendingAutomaticPrompt(release: UpdateRelease): Boolean {
        return preferences.getString(C.UPDATE_AUTOMATIC_PROMPT_VERSION, null) == release.id
    }

    fun consumeAutomaticPrompt(release: UpdateRelease) {
        if (hasPendingAutomaticPrompt(release)) {
            preferences.edit { remove(C.UPDATE_AUTOMATIC_PROMPT_VERSION) }
        }
    }

    private fun automaticCheckIsDue(): Boolean {
        if (!settingsPreferences.getBoolean(C.UPDATE_CHECK_ENABLED, true)) return false
        if (isRateLimitCooldownActive()) return false
        val now = System.currentTimeMillis()
        val lastSuccessful = preferences.getLong(C.UPDATE_LAST_CHECKED, 0L)
        val lastAttempted = preferences.getLong(C.UPDATE_LAST_ATTEMPTED, 0L)
        val lastCheck = maxOf(lastSuccessful, lastAttempted)
        val interval = UpdateCheckFrequency.fromPreference(
            settingsPreferences.getString(C.UPDATE_CHECK_FREQUENCY, null),
        ).intervalMillis
        return lastCheck <= 0L || now - lastCheck >= interval
    }

    fun skip(release: UpdateRelease) {
        scope.launch {
            ready.await()
            downloadLock.withLock {
                val authoritative = authoritativeDownloadRelease(release) ?: return@withLock
                preferences.edit {
                    putString(C.UPDATE_IGNORED_VERSION, authoritative.id)
                    remove(C.UPDATE_AUTOMATIC_PROMPT_VERSION)
                    remove(C.UPDATE_NOTIFIED_VERSION)
                    remove(C.UPDATE_NOTIFICATION_SUPPRESSED_UNTIL)
                }
                dismissUpdateNotification()
                _state.value = UpdateState.Skipped(authoritative)
            }
        }
    }

    fun defer(release: UpdateRelease) {
        scope.launch {
            ready.await()
            downloadLock.withLock {
                val authoritative = authoritativeDownloadRelease(release) ?: return@withLock
                preferences.edit {
                    putString(C.UPDATE_NOT_NOW_VERSION, authoritative.id)
                    putLong(C.UPDATE_NOT_NOW_UNTIL, System.currentTimeMillis() + NOT_NOW_MILLIS)
                    remove(C.UPDATE_AUTOMATIC_PROMPT_VERSION)
                    remove(C.UPDATE_NOTIFIED_VERSION)
                    remove(C.UPDATE_NOTIFICATION_SUPPRESSED_UNTIL)
                }
                dismissUpdateNotification()
                _state.value = UpdateState.Deferred(authoritative)
            }
        }
    }

    fun isDeferred(release: UpdateRelease): Boolean {
        return preferences.getString(C.UPDATE_NOT_NOW_VERSION, null) == release.id &&
            preferences.getLong(C.UPDATE_NOT_NOW_UNTIL, 0L) > System.currentTimeMillis()
    }

    fun undoSkip() {
        scope.launch {
            ready.await()
            downloadLock.withLock {
                preferences.edit {
                    remove(C.UPDATE_IGNORED_VERSION)
                    remove(C.UPDATE_NOT_NOW_VERSION)
                    remove(C.UPDATE_NOT_NOW_UNTIL)
                }
                val release = loadPersistedRelease()
                    ?: (_state.value as? UpdateState.Skipped)?.release
                    ?: (_state.value as? UpdateState.Available)?.release
                    ?: return@withLock
                if (UpdatePolicy.isNewer(BuildConfig.VERSION_NAME, installedBuildNumber, release)) {
                    _state.value = UpdateState.Available(release)
                } else {
                    _state.value = UpdateState.UpToDate(release, lastSuccessfulCheck)
                }
            }
        }
    }

    fun reset() {
        resetGeneration.incrementAndGet()
        scope.launch {
            ready.await()
            checkJob?.cancelAndJoin()
            activeCheckJob?.cancelAndJoin()
            // Hold checkLock while clearing state so a check cannot start between cancellation
            // and the reset mutation. Lock order is check -> install -> download.
            checkLock.withLock {
                installLock.withLock {
                    downloadLock.withLock {
                        // Reset must invalidate the system session before its ownership
                        // keys disappear, otherwise a callback can arrive with no owner.
                        abandonActiveInstallSession()
                        clearReleaseAndDownload()
                        preferences.edit {
                            remove(C.UPDATE_IGNORED_VERSION)
                            remove(C.UPDATE_LAST_CHECKED)
                            remove(C.UPDATE_LAST_ATTEMPTED)
                            remove(C.UPDATE_NOT_NOW_VERSION)
                            remove(C.UPDATE_NOT_NOW_UNTIL)
                            remove(C.UPDATE_RELEASE_HISTORY)
                            remove(C.UPDATE_RELEASE_HISTORY_COMPLETE)
                            remove(C.UPDATE_RELEASE_HISTORY_NOTES_VERSION)
                        }
                        _releaseHistory.value = emptyList()
                        _releaseHistoryComplete.value = false
                        _state.value = UpdateState.Idle
                    }
                }
            }
        }
    }

    fun download(release: UpdateRelease) {
        scope.launch {
            ready.await()
            downloadLock.withLock {
                val authoritative = authoritativeDownloadRelease(release) ?: return@withLock
                consumeAutomaticPrompt(authoritative)
                downloadLocked(authoritative)
            }
        }
    }

    fun downloadCurrent() {
        scope.launch {
            ready.await()
            downloadLock.withLock {
                val authoritative = authoritativeDownloadRelease() ?: return@withLock
                consumeAutomaticPrompt(authoritative)
                downloadLocked(authoritative)
            }
        }
    }

    private suspend fun downloadLocked(release: UpdateRelease) {
        if (_state.value is UpdateState.Checking ||
            _state.value is UpdateState.Downloading ||
            _state.value is UpdateState.Downloaded ||
            _state.value is UpdateState.Installing ||
            _state.value is UpdateState.AwaitingUserAction
        ) return
        try {
            finishUpdaterRequest(
                token = activeDownloadDiagnosticsToken,
                successful = false,
                code = "superseded",
                state = "superseded",
            )
            activeDownloadDiagnosticsToken = null
            activeDownloadDiagnosticsToken = beginUpdaterRequest("update_download", "starting")
            val asset = UpdatePolicy.selectAsset(release, supportedAbis()).getOrElse { throw it }
            val selectedRelease = release.copy(expectedSha256 = release.expectedSha256For(asset))
            if (activeDownloadId != null) {
                if (loadPersistedRelease()?.id == release.id) {
                    clearSuppressionForExplicitDownload(release)
                    reconcileDownload(release)
                    if (_state.value !is UpdateState.Downloading) {
                        val successful = _state.value is UpdateState.Downloaded
                        finishUpdaterRequest(
                            token = activeDownloadDiagnosticsToken,
                            successful = successful,
                            code = if (successful) "downloaded" else "download_resume_failed",
                            state = updateStateName(_state.value),
                            resultCount = if (successful) 1 else 0,
                        )
                        activeDownloadDiagnosticsToken = null
                    }
                    return
                }
                downloadStore?.remove(activeDownloadId!!)
                clearDownloadReference()
            }
            clearSuppressionForExplicitDownload(release)
            val fileName = fileNameFor(release, asset)
            val attemptId = downloadTelemetry.begin(selectedRelease, asset)
            val id = try {
                downloadStore?.enqueue(selectedRelease, asset, fileName)
                    ?: throw UpdateException(UpdateError.DownloadFailed)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                downloadTelemetry.recordEnqueueFailure(error)
                throw error
            }
            downloadTelemetry.recordEnqueued(attemptId, id)
            activeDownloadId = id
            if (!preferences.edit()
                    .putLong(C.UPDATE_DOWNLOAD_ID, id)
                    .putString(C.UPDATE_DOWNLOAD_FILE, fileName)
                    .commit()
            ) {
                removeDownload(id)
                clearDownloadReference()
                throw UpdateException(UpdateError.DownloadFailed)
            }
            _state.value = UpdateState.Downloading(
                selectedRelease,
                DownloadProgress(0L, asset.size),
                downloadManagerStatus = DownloadManager.STATUS_PENDING,
            )
            monitorDownload(selectedRelease)
        } catch (cancellation: CancellationException) {
            finishUpdaterRequest(
                token = activeDownloadDiagnosticsToken,
                successful = false,
                code = "cancelled",
                state = "cancelled",
            )
            activeDownloadDiagnosticsToken = null
            throw cancellation
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            finishUpdaterRequest(
                token = activeDownloadDiagnosticsToken,
                successful = false,
                code = "download_failed",
                state = "failed",
            )
            activeDownloadDiagnosticsToken = null
            val cause = UpdateErrorMapper.fromDownloadThrowable(error)
            val stage = (error as? UpdateException)?.stage ?: UpdateStage.DOWNLOAD
            _state.value = UpdateState.Error(
                stage,
                cause,
                UpdatePolicy.isRetryable(stage, cause),
                release = release.takeIf { stage == UpdateStage.DOWNLOAD },
            )
        }
    }

    fun cancelDownload() {
        scope.launch {
            ready.await()
            downloadLock.withLock {
                val cancelledDownloadId = activeDownloadId
                downloadTelemetry.recordCancelled(cancelledDownloadId)
                finishUpdaterRequest(
                    token = activeDownloadDiagnosticsToken,
                    successful = false,
                    code = "cancelled",
                    state = "cancelled",
                )
                activeDownloadDiagnosticsToken = null
                clearDownloadReference()
                removeDownload(cancelledDownloadId)
                _state.value = loadPersistedRelease()?.let(::stateForUnownedRelease) ?: UpdateState.Idle
            }
        }
    }

    fun restartDownload() {
        scope.launch {
            ready.await()
            downloadLock.withLock {
                val current = _state.value as? UpdateState.Downloading ?: return@withLock
                val oldDownloadId = activeDownloadId
                downloadTelemetry.recordCancelled(oldDownloadId)
                finishUpdaterRequest(
                    token = activeDownloadDiagnosticsToken,
                    successful = false,
                    code = "cancelled",
                    state = "restarting",
                )
                activeDownloadDiagnosticsToken = null
                clearDownloadReference()
                removeDownload(oldDownloadId)
                _state.value = UpdateState.Available(current.release)
                downloadLocked(current.release)
            }
        }
    }

    fun install() {
        scope.launch {
            ready.await()
            installLock.withLock {
                downloadLock.withLock {
                    val current = _state.value
                    val downloaded = when (current) {
                        is UpdateState.Downloaded -> current
                        is UpdateState.Error -> current.takeIf {
                            it.release != null && it.artifact != null &&
                                (it.primaryAction() == UpdatePrimaryAction.INSTALL ||
                                    (it.cause == UpdateError.InstallPermissionDenied && canInstallPackages()))
                        }?.let { UpdateState.Downloaded(it.release!!, it.artifact!!) }
                        else -> null
                    } ?: return@withLock
                    if (activeInstallSessionId != null) {
                        if (pendingInstallIntent != null && foregroundChecker()) {
                            resumePendingInstallInternal()
                        }
                        return@withLock
                    }
                    if (!installGate.tryBegin()) return@withLock
                    activeInstallDiagnosticsToken = beginUpdaterRequest("update_install", "starting")
                    _state.value = UpdateState.Installing(downloaded.release, downloaded.artifact, null)
                    var prepared: PreparedUpdateInstall? = null
                    var commitStarted = false
                    try {
                        val preparedInstall = installPreparer.prepare(downloaded.release, downloaded.artifact)
                        prepared = preparedInstall
                        val sessionId = preparedInstall.sessionId
                        activeInstallSessionId = sessionId
                        activeInstallReleaseId = downloaded.release.id
                        if (!persistInstallOwnership(sessionId, downloaded.release.id)) {
                            throw UpdateException(UpdateError.InstallFailed)
                        }
                        installGate.markCommitted(sessionId)
                        _state.value = UpdateState.Installing(downloaded.release, downloaded.artifact, sessionId)
                        if (!persistInstallCommitStarted()) {
                            throw UpdateException(UpdateError.InstallFailed)
                        }
                        commitStarted = true
                        preparedInstall.commit()
                        diagnosticsLogger?.event(
                            category = DiagnosticsCategory.UPDATER,
                            transport = DiagnosticsTransport.UPDATER,
                            operation = "update_install",
                            event = "install_handoff",
                            correlationId = activeInstallDiagnosticsToken?.correlationId,
                            fields = updaterDiagnosticsFields(state = "handoff"),
                        )
                    } catch (cancellation: CancellationException) {
                        finishUpdaterRequest(
                            token = activeInstallDiagnosticsToken,
                            successful = false,
                            code = "cancelled",
                            state = "cancelled",
                        )
                        activeInstallDiagnosticsToken = null
                        prepared?.abandon()
                        if (activeInstallSessionId != null) {
                            abandonActiveInstallSession()
                        } else {
                            installGate.abort()
                            clearInstallReference()
                        }
                        throw cancellation
                    } catch (error: Throwable) {
                        if (error is CancellationException) throw error
                        finishUpdaterRequest(
                            token = activeInstallDiagnosticsToken,
                            successful = false,
                            code = "install_failed",
                            state = "failed",
                        )
                        activeInstallDiagnosticsToken = null
                        prepared?.abandon()
                        if (commitStarted) {
                            // commit() is asynchronous, but a synchronous commit failure leaves the
                            // downloaded artifact usable for another attempt.
                            abandonActiveInstallSession()
                            _state.value = UpdateState.Downloaded(downloaded.release, downloaded.artifact)
                        } else {
                            if (activeInstallSessionId != null) {
                                abandonActiveInstallSession()
                            } else {
                                installGate.abort()
                                clearInstallReference()
                            }
                            val cause = UpdateErrorMapper.fromInstallThrowable(error)
                            if (cause == UpdateError.DownloadedFileMissing || cause == UpdateError.DownloadFailed) {
                                removeDownload(activeDownloadId)
                                clearDownloadReference()
                                _state.value = UpdateState.Error(
                                    UpdateStage.DOWNLOAD,
                                    cause,
                                    retryable = UpdatePolicy.isRetryable(UpdateStage.DOWNLOAD, cause),
                                    release = downloaded.release,
                                )
                            } else {
                                _state.value = UpdateState.Error(
                                    UpdateStage.INSTALL,
                                    cause,
                                    UpdatePolicy.isRetryable(UpdateStage.INSTALL, cause),
                                    release = downloaded.release,
                                    artifact = downloaded.artifact,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    fun retry() {
        scope.launch {
            ready.await()
            val current = _state.value as? UpdateState.Error ?: return@launch
            when (current.retryAction()) {
                UpdateRetryAction.CHECK -> {
                    checkJob?.join()
                    check(lastCheckNetworkLibrary, lastCheckUrl)
                }
                UpdateRetryAction.DOWNLOAD -> current.release?.let(::download)
                UpdateRetryAction.INSTALL -> install()
                null -> Unit
            }
        }
    }

    suspend fun handleDownloadComplete(id: Long) {
        ready.await()
        downloadLock.withLock {
            if (id != activeDownloadId) return@withLock
            if (activeDownloadDiagnosticsToken == null) {
                activeDownloadDiagnosticsToken = beginUpdaterRequest("update_download", "callback")
            }
            try {
                reconcileDownload(loadPersistedRelease())
                if (_state.value !is UpdateState.Downloading) {
                    val successful = _state.value is UpdateState.Downloaded
                    finishUpdaterRequest(
                        token = activeDownloadDiagnosticsToken,
                        successful = successful,
                        code = if (successful) "downloaded" else "download_callback_failed",
                        state = updateStateName(_state.value),
                        resultCount = if (successful) 1 else 0,
                    )
                    activeDownloadDiagnosticsToken = null
                }
            } catch (cancellation: CancellationException) {
                finishUpdaterRequest(
                    token = activeDownloadDiagnosticsToken,
                    successful = false,
                    code = "cancelled",
                    state = "cancelled",
                )
                activeDownloadDiagnosticsToken = null
                throw cancellation
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                if (id != activeDownloadId) return@withLock
                _state.value = UpdateState.Error(
                    UpdateStage.DOWNLOAD,
                    UpdateErrorMapper.fromDownloadThrowable(error),
                    retryable = true,
                    release = loadPersistedRelease(),
                )
                finishUpdaterRequest(
                    token = activeDownloadDiagnosticsToken,
                    successful = false,
                    code = "download_callback_failed",
                    state = "failed",
                )
                activeDownloadDiagnosticsToken = null
            }
        }
    }

    suspend fun handleInstallResult(
        status: Int,
        callbackReleaseId: String?,
        callbackSessionId: Int?,
        pendingUserAction: Intent? = null,
    ) {
        ready.await()
        installLock.withLock {
            downloadLock.withLock {
                handleInstallResultInternal(status, callbackReleaseId, callbackSessionId, pendingUserAction)
            }
        }
    }

    private suspend fun handleInstallResultInternal(
        status: Int,
        callbackReleaseId: String?,
        callbackSessionId: Int?,
        pendingUserAction: Intent?,
    ) {
        if (!UpdatePolicy.installCallbackMatches(activeInstallReleaseId, activeInstallSessionId, callbackReleaseId, callbackSessionId)) {
            return
        }
        val release = loadPersistedRelease()
        val artifact = currentArtifact()
        if (activeInstallDiagnosticsToken == null) {
            activeInstallDiagnosticsToken = beginUpdaterRequest("update_install", "callback")
        }
        when (status) {
            android.content.pm.PackageInstaller.STATUS_SUCCESS -> {
                clearInstallReference()
                clearReleaseAndDownload()
                _state.value = UpdateState.Idle
                finishUpdaterRequest(
                    token = activeInstallDiagnosticsToken,
                    successful = true,
                    code = "installed",
                    state = "installed",
                    resultCount = 1,
                )
                activeInstallDiagnosticsToken = null
            }
            android.content.pm.PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                if (release == null) {
                    abandonActiveInstallSession()
                    _state.value = UpdateState.Error(UpdateStage.INSTALL, UpdateError.DownloadedFileMissing, false)
                    finishUpdaterRequest(
                        token = activeInstallDiagnosticsToken,
                        successful = false,
                        code = "install_failed",
                        state = "failed",
                    )
                    activeInstallDiagnosticsToken = null
                } else if (pendingUserAction == null) {
                    abandonActiveInstallSession()
                    _state.value = UpdateState.Error(
                        UpdateStage.INSTALL,
                        UpdateError.InstallFailed,
                        retryable = artifact != null,
                        release = release,
                        artifact = artifact,
                    )
                    finishUpdaterRequest(
                        token = activeInstallDiagnosticsToken,
                        successful = false,
                        code = "install_failed",
                        state = "failed",
                    )
                    activeInstallDiagnosticsToken = null
                } else {
                    val sessionId = activeInstallSessionId ?: return
                    pendingInstallIntent = pendingUserAction
                    if (!persistPendingInstallIntent()) {
                        abandonActiveInstallSession()
                        _state.value = UpdateState.Error(
                            UpdateStage.INSTALL,
                            UpdateError.InstallFailed,
                            retryable = artifact != null,
                            release = release,
                            artifact = artifact,
                        )
                        finishUpdaterRequest(
                            token = activeInstallDiagnosticsToken,
                            successful = false,
                            code = "install_failed",
                            state = "failed",
                        )
                        activeInstallDiagnosticsToken = null
                    } else {
                        _state.value = UpdateState.AwaitingUserAction(release, artifact, sessionId)
                        diagnosticsLogger?.event(
                            category = DiagnosticsCategory.UPDATER,
                            transport = DiagnosticsTransport.UPDATER,
                            operation = "update_install",
                            event = "install_awaiting_user_action",
                            correlationId = activeInstallDiagnosticsToken?.correlationId,
                            fields = updaterDiagnosticsFields(state = "awaiting_user_action"),
                        )
                        if (foregroundChecker()) {
                            resumePendingInstallInternal()
                        } else {
                            postInstallNotification(release)
                        }
                    }
                }
            }
            else -> {
                val error = when (status) {
                    android.content.pm.PackageInstaller.STATUS_FAILURE_ABORTED -> UpdateError.InstallCancelled
                    android.content.pm.PackageInstaller.STATUS_FAILURE_BLOCKED -> UpdateError.InstallPermissionDenied
                    android.content.pm.PackageInstaller.STATUS_FAILURE_INCOMPATIBLE,
                    android.content.pm.PackageInstaller.STATUS_FAILURE_INVALID -> UpdateError.IncompatibleApk
                    else -> UpdateError.InstallFailed
                }
                clearInstallReference()
                _state.value = if (release != null && artifact != null) {
                    UpdateState.Error(UpdateStage.INSTALL, error, UpdatePolicy.isRetryable(UpdateStage.INSTALL, error), release, artifact)
                } else {
                    UpdateState.Error(UpdateStage.INSTALL, error, UpdatePolicy.isRetryable(UpdateStage.INSTALL, error), release)
                }
                finishUpdaterRequest(
                    token = activeInstallDiagnosticsToken,
                    successful = false,
                    code = "install_failed",
                    state = "failed",
                )
                activeInstallDiagnosticsToken = null
            }
        }
    }

    fun refreshInstallPermission() {
        scope.launch {
            ready.await()
            installLock.withLock {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()) {
                    _state.value = UpdatePolicy.restoreAfterInstallPermission(_state.value, true)
                }
            }
        }
    }

    fun launchPendingInstall() {
        scope.launch {
            ready.await()
            installLock.withLock {
                launchPendingInstallInternal(explicit = true)
            }
        }
    }

    /** Resumes a pending installer action from lifecycle recovery, at most once per process. */
    fun resumePendingInstall() {
        scope.launch {
            ready.await()
            installLock.withLock {
                resumePendingInstallInternal()
            }
        }
    }

    private fun resumePendingInstallInternal() {
        launchPendingInstallInternal(explicit = false)
    }

    private fun launchPendingInstallInternal(explicit: Boolean) {
        if (!foregroundChecker() || !pendingInstallIsCurrent()) return
        val pending = pendingInstallIntent ?: return
        if (!explicit && pendingInstallLaunchAttempted) return
        // Explicit Continue is allowed to retry the authoritative pending action, but every
        // successful launch still counts as attempted so lifecycle callbacks cannot loop.
        pendingInstallLaunchAttempted = true
        startPendingInstall(pending)
    }

    val lastSuccessfulCheck: Long
        get() = preferences.getLong(C.UPDATE_LAST_CHECKED, 0L)

    val lastAttemptedCheck: Long
        get() = preferences.getLong(C.UPDATE_LAST_ATTEMPTED, 0L)

    val ignoredReleaseId: String?
        get() = preferences.getString(C.UPDATE_IGNORED_VERSION, null)

    fun diagnostics(): UpdateDiagnosticsSnapshot = UpdateDiagnostics.snapshot(
        state = _state.value,
        installedVersion = UpdateVersionDisplay.installed(
            BuildConfig.VERSION_NAME,
            BuildMetadata.ciBuildNumber,
        ),
        assetName = preferences.getString(C.UPDATE_AVAILABLE_ASSET_NAME, null),
        lastSuccessfulCheck = lastSuccessfulCheck.takeIf { it > 0L },
        lastAttemptedCheck = lastAttemptedCheck.takeIf { it > 0L },
        downloadRecord = activeDownloadId?.let { id ->
            runCatching { downloadStore?.query(id) }
                .onFailure { error -> downloadTelemetry.recordQueryFailure(id, error.javaClass.simpleName) }
                .getOrNull()
        },
        downloadAttempt = downloadTelemetry.snapshot(),
        monitorActive = activeDownloadId?.let { id -> downloadMonitor?.isMonitoring(id) },
        foreground = runCatching { foregroundChecker() }.getOrNull(),
        network = UpdateDiagnostics.network(context),
        availableStorageBytes = UpdateDiagnostics.availableStorageBytes(context),
    )

    fun selectedAssetInfo(): UpdateSelectedAssetInfo? {
        val name = preferences.getString(C.UPDATE_AVAILABLE_ASSET_NAME, null) ?: return null
        val size = preferences.getLong(C.UPDATE_AVAILABLE_SIZE, -1L).takeIf { it >= 0L }
        return UpdateSelectedAssetInfo(name, size)
    }

    fun releasesSinceInstalled(fallbackRelease: UpdateRelease? = null): List<UpdateRelease> =
        if (_releaseHistoryComplete.value) {
            UpdateReleaseHistory.sinceInstalled(
                releases = _releaseHistory.value,
                installedVersionName = BuildConfig.VERSION_NAME,
                installedBuildNumber = installedBuildNumber,
                fallbackRelease = fallbackRelease,
            )
        } else {
            emptyList()
        }

    fun recentReleases(fallbackRelease: UpdateRelease? = null): List<UpdateRelease> =
        UpdateReleaseHistory.recent(
            releases = _releaseHistory.value,
            installedVersionName = BuildConfig.VERSION_NAME,
            installedBuildNumber = installedBuildNumber,
            fallbackRelease = fallbackRelease,
        )

    private val installedBuildNumber: Long?
        get() = UpdateVersionDisplay.installedBuildNumber(
            BuildMetadata.ciBuildNumber,
        )

    private fun beginUpdaterRequest(operation: String, state: String): DiagnosticsLogger.RequestToken? {
        val logger = diagnosticsLogger ?: return null
        if (!logger.isEnabled) return null
        return logger.beginRequest(
            category = DiagnosticsCategory.UPDATER,
            transport = DiagnosticsTransport.UPDATER,
            operation = operation,
            fields = updaterDiagnosticsFields(state = state),
        )
    }

    private fun finishUpdaterRequest(
        token: DiagnosticsLogger.RequestToken?,
        successful: Boolean,
        code: String,
        state: String,
        resultCount: Int? = null,
    ) {
        diagnosticsLogger?.finishRequest(
            token = token,
            successful = successful,
            code = code,
            fields = updaterDiagnosticsFields(state = state, resultCount = resultCount),
        )
    }

    private fun updaterDiagnosticsFields(
        state: String? = null,
        resultCount: Int? = null,
    ): List<DiagnosticsField> {
        if (diagnosticsLogger?.isEnabled != true) return emptyList()
        return buildList {
            state?.let { add(DiagnosticsField(DiagnosticsFieldKey.STATE, it)) }
            resultCount?.let {
                add(DiagnosticsField(DiagnosticsFieldKey.RESULT_COUNT, it.coerceAtLeast(0).toString()))
            }
        }
    }

    private fun updateDiagnosticsFields(networkLibrary: String?, url: String): List<DiagnosticsField> {
        if (diagnosticsLogger?.isEnabled != true) return emptyList()
        return buildList {
            networkLibrary?.let {
                add(DiagnosticsField(DiagnosticsFieldKey.NETWORK_LIBRARY, it))
            }
            runCatching { Uri.parse(url).host }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?.let { add(DiagnosticsField(DiagnosticsFieldKey.HOST, it)) }
        }
    }

    private fun updateStateName(state: UpdateState): String = when (state) {
        UpdateState.Idle -> "idle"
        UpdateState.Checking -> "checking"
        is UpdateState.Available -> "available"
        is UpdateState.Skipped -> "skipped"
        is UpdateState.Deferred -> "deferred"
        is UpdateState.UpToDate -> "up_to_date"
        is UpdateState.Downloading -> "downloading"
        is UpdateState.Downloaded -> "downloaded"
        is UpdateState.Installing -> "installing"
        is UpdateState.AwaitingUserAction -> "awaiting_user_action"
        is UpdateState.Error -> "error"
    }

    private data class PreservedAction(
        val release: UpdateRelease,
        val artifact: DownloadedArtifact?,
        val action: UpdatePrimaryAction,
    )

    private data class CheckStart(
        val previousState: UpdateState,
        val installSessionId: Int?,
    )

    private fun authoritativeDownloadRelease(requested: UpdateRelease? = null): UpdateRelease? {
        val persisted = loadPersistedRelease() ?: return null
        val current = _state.value.downloadAuthorizationRelease() ?: return null
        if (current.id != persisted.id || requested?.id?.let { it != persisted.id } == true) return null
        return persisted
    }

    // Retryable download errors retain release authorization without exposing a second Download
    // button beside Retry in Settings.
    private fun UpdateState.downloadAuthorizationRelease(): UpdateRelease? = when (this) {
        is UpdateState.Available -> release
        is UpdateState.Deferred -> release
        is UpdateState.Error -> release?.takeIf {
            primaryAction() == UpdatePrimaryAction.DOWNLOAD || retryAction() == UpdateRetryAction.DOWNLOAD
        }
        else -> null
    }

    private fun UpdateState?.preservedAction(): PreservedAction? = when (this) {
        is UpdateState.Available -> PreservedAction(release, null, UpdatePrimaryAction.DOWNLOAD)
        is UpdateState.Deferred -> PreservedAction(release, null, UpdatePrimaryAction.DOWNLOAD)
        is UpdateState.Downloaded -> PreservedAction(release, artifact, UpdatePrimaryAction.INSTALL)
        is UpdateState.Error -> primaryAction()?.let { action ->
            release?.let { PreservedAction(it, artifact, action) }
        }
        else -> null
    }

    private fun isSkipped(release: UpdateRelease): Boolean =
        ignoredReleaseId == release.id || ignoredReleaseId == release.displayVersion

    private fun stateForUnownedRelease(release: UpdateRelease): UpdateState = when {
        isSkipped(release) -> UpdateState.Skipped(release)
        isDeferred(release) -> UpdateState.Deferred(release)
        else -> UpdateState.Available(release)
    }

    private fun discardStalePersistedRelease(remoteReleaseId: String) {
        val persistedReleaseId = preferences.getString(C.UPDATE_AVAILABLE_VERSION, null)
        if (UpdatePolicy.shouldDiscardPersistedRelease(persistedReleaseId, remoteReleaseId)) {
            clearReleaseAndDownload()
        }
    }

    private sealed interface ReleaseHistoryResult {
        data class Complete(val releases: List<UpdateRelease>) : ReleaseHistoryResult
        data class Partial(val releases: List<UpdateRelease>) : ReleaseHistoryResult
        data object Unavailable : ReleaseHistoryResult
    }

    private suspend fun fetchReleaseHistory(
        url: String,
        networkLibrary: String?,
        generation: Long,
    ): ReleaseHistoryResult {
        val releases = mutableListOf<UpdateRelease>()
        var page = 1
        while (page <= MAX_RELEASE_HISTORY_PAGES) {
            ensureCurrentCheck(generation)
            val response = try {
                releaseClient.fetchHistory(url, networkLibrary, page)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                runCatching { android.util.Log.w(TAG, "Could not load update history page $page", error) }
                val updateError = error as? UpdateException
                if (updateError?.error == UpdateError.RateLimited) {
                    markRateLimited(updateError.retryAtMillis)
                }
                return releases.takeIf { it.isNotEmpty() }
                    ?.let(ReleaseHistoryResult::Partial)
                    ?: ReleaseHistoryResult.Unavailable
            } ?: return releases.takeIf { it.isNotEmpty() }
                ?.let(ReleaseHistoryResult::Partial)
                ?: ReleaseHistoryResult.Unavailable
            val pageReleases = ReleaseParser.parseHistory(response, url)
            releases += pageReleases
            val installedOrOlderCount = UpdateReleaseHistory.merge(releases).count { release ->
                !UpdatePolicy.isNewer(BuildConfig.VERSION_NAME, installedBuildNumber, release)
            }
            if (response.size < RELEASE_HISTORY_PAGE_SIZE ||
                installedOrOlderCount >= UpdateReleaseHistory.RECENT_RELEASE_COUNT
            ) {
                return ReleaseHistoryResult.Complete(releases)
            }
            page += 1
        }
        return releases.takeIf { it.isNotEmpty() }
            ?.let(ReleaseHistoryResult::Partial)
            ?: ReleaseHistoryResult.Unavailable
    }

    private fun updateReleaseHistory(releases: List<UpdateRelease>, complete: Boolean) {
        val merged = UpdateReleaseHistory.retainForInstalled(
            releases = releases + _releaseHistory.value,
            installedVersionName = BuildConfig.VERSION_NAME,
            installedBuildNumber = installedBuildNumber,
        )
        val compacted = merged
            .map(UpdateRelease::toCachedHistory)
            .map(CachedUpdateRelease::toUpdateRelease)
        _releaseHistory.value = compacted
        _releaseHistoryComplete.value = complete
        preferences.edit {
            putString(
                C.UPDATE_RELEASE_HISTORY,
                historyJson.encodeToString(compacted.map(UpdateRelease::toCachedHistory)),
            )
            putBoolean(C.UPDATE_RELEASE_HISTORY_COMPLETE, complete)
            putInt(C.UPDATE_RELEASE_HISTORY_NOTES_VERSION, RELEASE_HISTORY_NOTES_VERSION)
        }
    }

    private fun markReleaseHistoryIncomplete() {
        _releaseHistoryComplete.value = false
        preferences.edit { putBoolean(C.UPDATE_RELEASE_HISTORY_COMPLETE, false) }
    }

    private fun loadPersistedReleaseHistory(): List<UpdateRelease> = preferences
        .getString(C.UPDATE_RELEASE_HISTORY, null)
        ?.let { encoded ->
            runCatching {
                UpdateReleaseHistory.retainForInstalled(
                    releases = historyJson.decodeFromString<List<CachedUpdateRelease>>(encoded)
                        .map(CachedUpdateRelease::toUpdateRelease),
                    installedVersionName = BuildConfig.VERSION_NAME,
                    installedBuildNumber = installedBuildNumber,
                )
            }.getOrDefault(emptyList())
        }
        .orEmpty()

    private fun loadPersistedReleaseHistoryComplete(history: List<UpdateRelease>): Boolean = preferences
        .getBoolean(C.UPDATE_RELEASE_HISTORY_COMPLETE, false) &&
        preferences.getInt(C.UPDATE_RELEASE_HISTORY_NOTES_VERSION, 0) in 1..RELEASE_HISTORY_NOTES_VERSION &&
        history.isNotEmpty()

    private fun compactPersistedReleaseHistory(history: List<UpdateRelease>) {
        if (!preferences.contains(C.UPDATE_RELEASE_HISTORY)) return
        preferences.edit {
            if (history.isEmpty()) {
                remove(C.UPDATE_RELEASE_HISTORY)
                remove(C.UPDATE_RELEASE_HISTORY_COMPLETE)
                remove(C.UPDATE_RELEASE_HISTORY_NOTES_VERSION)
            } else {
                putString(
                    C.UPDATE_RELEASE_HISTORY,
                    historyJson.encodeToString(history.map(UpdateRelease::toCachedHistory)),
                )
            }
        }
    }

    private suspend fun recoverPersistedState() {
        installLock.withLock {
            val release = loadPersistedRelease()
            if (activeInstallSessionId != null) {
                val sessionId = activeInstallSessionId!!
                val snapshot = runCatching { installSessionStore.inspect(sessionId) }.getOrNull()
                val recoveryAction = UpdatePolicy.installRecoveryAction(
                    snapshot = snapshot,
                    pendingIntentPersisted = pendingInstallIntent != null,
                    commitStarted = installCommitStarted,
                )
                if (release == null || activeInstallReleaseId != release.id || recoveryAction == UpdateInstallRecoveryAction.RETRY) {
                    abandonActiveInstallSession()
                } else if (recoveryAction == UpdateInstallRecoveryAction.RECOMMIT) {
                    val recommitted = runCatching {
                        installSessionStore.recommit(sessionId, release.id)
                    }.getOrDefault(false)
                    if (!recommitted) {
                        // Old platforms cannot tell whether commit() ran before session commit. If
                        // the session cannot be safely re-committed, abandon it once and recover the
                        // still-owned download instead of waiting forever for a callback that may not exist.
                        abandonActiveInstallSession()
                    }
                }
            } else if (pendingInstallIntent != null) {
                pendingInstallIntent = null
                persistPendingInstallIntent()
            }
            downloadLock.withLock {
                val currentRelease = loadPersistedRelease() ?: return@withLock
                activeDownloadId?.let(downloadTelemetry::recordProcessRecovery)
                reconcileDownload(currentRelease)
            }
        }
    }

    private suspend fun reconcileDownload(
        release: UpdateRelease?,
        observedRecord: UpdateDownloadRecord? = null,
        observedProgress: DownloadProgress? = null,
    ) {
        if (release == null) {
            _state.value = UpdateState.Idle
            return
        }
        if (!UpdatePolicy.isNewer(BuildConfig.VERSION_NAME, installedBuildNumber, release)) {
            clearReleaseAndDownload()
            _state.value = UpdateState.UpToDate(release, lastSuccessfulCheck)
            return
        }
        if (activeInstallSessionId != null && activeInstallReleaseId == release.id) {
            restoreInstallState(release)
            return
        }
        val id = activeDownloadId
        if (id == null) {
            _state.value = if (activeInstallSessionId != null && activeInstallReleaseId == release.id) {
                installState(release)
            } else {
                stateForUnownedRelease(release)
            }
            return
        }
        val store = downloadStore ?: run {
            clearDownloadReference()
            _state.value = UpdateState.Error(UpdateStage.DOWNLOAD, UpdateError.DownloadFailed, true, release)
            return
        }
        val record = try {
            observedRecord ?: store.query(id)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            downloadTelemetry.recordQueryFailure(id, error.javaClass.simpleName)
            _state.value = UpdateState.Error(
                UpdateStage.DOWNLOAD,
                UpdateErrorMapper.fromDownloadThrowable(error),
                retryable = true,
                release = release,
            )
            return
        }
        if (record == null) {
            if (downloadMonitor?.isMonitoring(id) != true) {
                downloadTelemetry.recordMissing(id)
            }
            clearDownloadReference()
            _state.value = if (activeInstallSessionId != null && activeInstallReleaseId == release.id) {
                installState(release)
            } else {
                stateForUnownedRelease(release)
            }
            return
        }
        val status = record.status
        val downloaded = record.downloadedBytes
        val total = record.totalBytes
        when (status) {
            DownloadManager.STATUS_PENDING, DownloadManager.STATUS_RUNNING,
            DownloadManager.STATUS_PAUSED -> {
                _state.value = UpdateState.Downloading(
                    release,
                    observedProgress ?: DownloadProgress(downloaded, total),
                    downloadManagerStatus = status,
                    downloadManagerReason = record.reason,
                )
                monitorDownload(release)
            }
            DownloadManager.STATUS_SUCCESSFUL -> {
                if (!record.fileAvailable || downloaded <= 0L) {
                    clearDownloadReference()
                    _state.value = UpdateState.Error(UpdateStage.DOWNLOAD, UpdateError.DownloadedFileMissing, true, release)
                } else {
                    val fileName = preferences.getString(C.UPDATE_DOWNLOAD_FILE, "xtra-update.apk") ?: "xtra-update.apk"
                    _state.value = UpdateState.Downloaded(release, DownloadedArtifact(id, record.uri, fileName, downloaded))
                }
            }
            else -> {
                clearDownloadReference()
                val error = UpdateErrorMapper.fromDownloadReason(record.reason)
                _state.value = UpdateState.Error(
                    UpdateStage.DOWNLOAD,
                    error,
                    UpdatePolicy.isRetryable(UpdateStage.DOWNLOAD, error),
                    release,
                    downloadManagerReason = record.reason,
                )
            }
        }
    }

    private suspend fun restoreDownloadOrShow(release: UpdateRelease) {
        reconcileDownload(release)
    }

    private fun monitorDownload(release: UpdateRelease) {
        val id = activeDownloadId ?: return
        val started = downloadMonitor?.start(
            id,
            onEvent = { event ->
                downloadLock.withLock {
                    if (activeDownloadId != id) return@withLock
                    when (event) {
                        is UpdateDownloadEvent.Progress -> {
                            downloadTelemetry.recordObservation(id, event.record, event.telemetry)
                            reconcileDownload(
                                release,
                                observedRecord = event.record,
                                observedProgress = event.telemetry,
                            )
                        }
                        is UpdateDownloadEvent.Completed -> {
                            downloadTelemetry.recordObservation(
                                id,
                                event.record,
                                DownloadProgress(event.record.downloadedBytes, event.record.totalBytes),
                            )
                            downloadTelemetry.recordCompleted(id)
                            reconcileDownload(
                                release,
                                observedRecord = event.record,
                            )
                            val downloadedSuccessfully = event.record.fileAvailable && event.record.downloadedBytes > 0L && _state.value is UpdateState.Downloaded
                            finishUpdaterRequest(
                                token = activeDownloadDiagnosticsToken,
                                successful = downloadedSuccessfully,
                                code = if (downloadedSuccessfully) "downloaded" else "artifact_missing",
                                state = updateStateName(_state.value),
                                resultCount = if (downloadedSuccessfully) 1 else 0,
                            )
                            activeDownloadDiagnosticsToken = null
                        }
                        is UpdateDownloadEvent.Failed -> {
                            if (event.queryFailed) {
                                downloadTelemetry.recordQueryFailure(id, event.queryErrorType ?: "Unknown")
                            }
                            if (event.record == null && !event.queryFailed) {
                                downloadTelemetry.recordMissing(id)
                                finishUpdaterRequest(
                                    token = activeDownloadDiagnosticsToken,
                                    successful = false,
                                    code = "download_missing",
                                    state = "missing",
                                )
                                activeDownloadDiagnosticsToken = null
                                reconcileDownload(release)
                                return@withLock
                            }
                            val error = UpdateErrorMapper.fromDownloadReason(event.reason)
                            event.record?.let {
                                downloadTelemetry.recordObservation(
                                    id,
                                    it,
                                    DownloadProgress(it.downloadedBytes, it.totalBytes),
                                )
                            }
                            downloadTelemetry.recordFailed(id, event.reason, event.queryErrorType)
                            clearDownloadReference()
                            _state.value = UpdateState.Error(
                                UpdateStage.DOWNLOAD,
                                error,
                                UpdatePolicy.isRetryable(UpdateStage.DOWNLOAD, error),
                                release,
                                downloadManagerReason = event.reason,
                            )
                            finishUpdaterRequest(
                                token = activeDownloadDiagnosticsToken,
                                successful = false,
                                code = if (event.queryFailed) "download_query_failed" else "download_failed",
                                state = updateStateName(_state.value),
                            )
                            activeDownloadDiagnosticsToken = null
                        }
                        UpdateDownloadEvent.Cancelled -> Unit
                    }
                }
            },
            onStopped = { stoppedId, reason ->
                downloadTelemetry.recordMonitorStopped(stoppedId, reason)
                if (stoppedId == activeDownloadId && activeDownloadDiagnosticsToken != null) {
                    finishUpdaterRequest(
                        token = activeDownloadDiagnosticsToken,
                        successful = false,
                        code = "monitor_stopped",
                        state = reason.lowercase(),
                    )
                    activeDownloadDiagnosticsToken = null
                }
            },
        )
        if (started == true) downloadTelemetry.recordMonitorStarted(id)
    }

    private fun replacePersistedRelease(release: UpdateRelease, asset: UpdateAsset) {
        val oldId = preferences.getString(C.UPDATE_AVAILABLE_VERSION, null)
        val oldDownloadId = activeDownloadId
        val editor = preferences.edit()
            .putString(C.UPDATE_AVAILABLE_VERSION, release.id)
            .putString(C.UPDATE_AVAILABLE_TITLE, release.title)
            .putString(C.UPDATE_AVAILABLE_BODY, release.rawBody)
            .putString(C.UPDATE_AVAILABLE_URL, release.releaseUrl)
            .putString(C.UPDATE_AVAILABLE_DOWNLOAD_URL, asset.downloadUrl)
            .putString(C.UPDATE_AVAILABLE_ASSET_NAME, asset.name)
            .putLong(C.UPDATE_AVAILABLE_SIZE, asset.size ?: -1L)
        release.expectedVersionCode?.let { editor.putLong(C.UPDATE_AVAILABLE_EXPECTED_VERSION_CODE, it) }
            ?: editor.remove(C.UPDATE_AVAILABLE_EXPECTED_VERSION_CODE)
        release.expectedSha256For(asset)?.let { editor.putString(C.UPDATE_AVAILABLE_EXPECTED_SHA256, it) }
            ?: editor.remove(C.UPDATE_AVAILABLE_EXPECTED_SHA256)
        release.publishedAt?.let { editor.putString(C.UPDATE_AVAILABLE_PUBLISHED_AT, it) }
            ?: editor.remove(C.UPDATE_AVAILABLE_PUBLISHED_AT)
        if (oldId != release.id) {
            // Commit the new metadata and unlink the old DownloadManager row as one
            // preference transition. A process restart can then only recover the
            // candidate, never install an old artifact under its metadata.
            editor.remove(C.UPDATE_DOWNLOAD_ID)
            editor.remove(C.UPDATE_DOWNLOAD_FILE)
            editor.remove(C.UPDATE_DOWNLOADED_VERSION)
        }
        if (!editor.commit()) {
            throw UpdateException(UpdateError.DownloadFailed, stage = UpdateStage.DOWNLOAD)
        }
        if (oldId != release.id) {
            activeDownloadId = null
            cancelDownloadMonitor()
            oldDownloadId?.let { oldDownload ->
                runCatching { downloadStore?.remove(oldDownload) }
                    .onFailure { android.util.Log.w(TAG, "Could not remove stale update download", it) }
            }
        }
    }

    private fun loadPersistedRelease(): UpdateRelease? {
        val tag = preferences.getString(C.UPDATE_AVAILABLE_VERSION, null) ?: return null
        val assetUrl = preferences.getString(C.UPDATE_AVAILABLE_DOWNLOAD_URL, null) ?: return null
        val assetName = preferences.getString(C.UPDATE_AVAILABLE_ASSET_NAME, "app-release.apk") ?: "app-release.apk"
        val response = buildJsonObject {
            put("tag_name", tag)
            put("name", preferences.getString(C.UPDATE_AVAILABLE_TITLE, tag) ?: tag)
            put("body", preferences.getString(C.UPDATE_AVAILABLE_BODY, "") ?: "")
            put("html_url", preferences.getString(C.UPDATE_AVAILABLE_URL, C.DEFAULT_UPDATE_URL) ?: C.DEFAULT_UPDATE_URL)
            preferences.getString(C.UPDATE_AVAILABLE_PUBLISHED_AT, null)?.let { put("published_at", it) }
            val expectedVersionCode = preferences.getLong(C.UPDATE_AVAILABLE_EXPECTED_VERSION_CODE, -1L).takeIf { it > 0L }
            val expectedSha256 = preferences.getString(C.UPDATE_AVAILABLE_EXPECTED_SHA256, null)
            if (expectedVersionCode != null) {
                    put(RELEASE_METADATA_RESPONSE_KEY, buildJsonObject {
                        put("versionCode", expectedVersionCode)
                        if (assetName == "app-release.apk") {
                            expectedSha256?.let { put("sha256", it) }
                        }
                        expectedSha256?.let { digest ->
                            put("artifacts", kotlinx.serialization.json.buildJsonArray {
                                add(buildJsonObject {
                                    put("name", assetName)
                                    put("sha256", digest)
                                })
                            })
                        }
                    })
            }
            put("draft", false)
            put("prerelease", false)
            put("assets", kotlinx.serialization.json.buildJsonArray {
                add(buildJsonObject {
                    put("name", assetName)
                    put("browser_download_url", assetUrl)
                    put("content_type", APK_MIME_TYPE)
                    put("size", preferences.getLong(C.UPDATE_AVAILABLE_SIZE, -1L))
                })
            })
        }
        val parsed = (ReleaseParser.parse(response, C.DEFAULT_UPDATE_URL) as? ReleaseParseResult.Success)?.release
            ?: return null
        return parsed.copy(
            expectedSha256 = parsed.assets.singleOrNull()?.let(parsed::expectedSha256For),
        )
    }

    private fun currentArtifact(): DownloadedArtifact? {
        val id = activeDownloadId ?: return null
        // DownloadManager state can disappear while a PackageInstaller callback is
        // being delivered. Treat that as a missing artifact rather than letting a
        // receiver coroutine die before it can publish a terminal/retryable state.
        val record = runCatching { downloadStore?.query(id) }.getOrNull() ?: return null
        val uri = record.uri ?: return null
        val size = record.downloadedBytes.takeIf { it > 0L } ?: return null
        val name = preferences.getString(C.UPDATE_DOWNLOAD_FILE, "xtra-update.apk") ?: "xtra-update.apk"
        return DownloadedArtifact(id, uri, name, size)
    }

    private fun clearInstallReference() {
        cancelInstallNotification()
        installGate.finish(activeInstallSessionId)
        activeInstallSessionId = null
        activeInstallReleaseId = null
        installCommitStarted = false
        pendingInstallIntent = null
        pendingInstallLaunchAttempted = false
        preferences.edit()
            .remove(C.UPDATE_INSTALL_SESSION_ID)
            .remove(C.UPDATE_INSTALL_RELEASE_ID)
            .remove(C.UPDATE_INSTALL_COMMIT_STARTED)
            .remove(C.UPDATE_INSTALL_PENDING_INTENT)
            .commit()
    }

    private fun cancelInstallNotification() {
        runCatching {
            context.getSystemService(NotificationManager::class.java)?.cancel(INSTALL_NOTIFICATION_ID)
        }
    }

    private fun persistInstallOwnership(sessionId: Int, releaseId: String): Boolean =
        preferences.edit()
            .putInt(C.UPDATE_INSTALL_SESSION_ID, sessionId)
            .putString(C.UPDATE_INSTALL_RELEASE_ID, releaseId)
            .putBoolean(C.UPDATE_INSTALL_COMMIT_STARTED, false)
            .commit()
            .also { if (it) installCommitStarted = false }

    private fun persistInstallCommitStarted(): Boolean = preferences.edit()
        .putBoolean(C.UPDATE_INSTALL_COMMIT_STARTED, true)
        .commit()
        .also { if (it) installCommitStarted = true }

    private fun ensureCurrentCheck(generation: Long) {
        if (generation != resetGeneration.get()) {
            throw CancellationException("Updater reset superseded this check")
        }
    }

    private fun clearSuppressionForExplicitDownload(release: UpdateRelease) {
        val ignored = ignoredReleaseId
        val notNow = preferences.getString(C.UPDATE_NOT_NOW_VERSION, null)
        val ignoredMatches = ignored == release.id || ignored == release.displayVersion
        val notNowMatches = notNow == release.id || notNow == release.displayVersion
        if (!ignoredMatches && !notNowMatches) return
        val editor = preferences.edit()
        if (ignoredMatches) editor.remove(C.UPDATE_IGNORED_VERSION)
        if (notNowMatches) {
            editor.remove(C.UPDATE_NOT_NOW_VERSION)
            editor.remove(C.UPDATE_NOT_NOW_UNTIL)
        }
        editor.commit()
    }

    private fun ensureCheckCanPublish(generation: Long, expectedInstallSessionId: Int?) {
        ensureCurrentCheck(generation)
        if (activeInstallSessionId != expectedInstallSessionId ||
            activeInstallSessionId != null ||
            _state.value is UpdateState.Installing ||
            _state.value is UpdateState.AwaitingUserAction
        ) {
            throw CancellationException("Install superseded this check")
        }
    }

    private fun abandonActiveInstallSession() {
        activeInstallSessionId?.let { sessionId ->
            runCatching { installSessionStore.abandon(sessionId) }
        }
        clearInstallReference()
    }

    private fun persistPendingInstallIntent(): Boolean {
        val encoded = pendingInstallIntent?.let { intent ->
            runCatching { intent.toUri(Intent.URI_INTENT_SCHEME) }.getOrNull()
        }
        val editor = preferences.edit()
        encoded?.let { editor.putString(C.UPDATE_INSTALL_PENDING_INTENT, it) }
            ?: editor.remove(C.UPDATE_INSTALL_PENDING_INTENT)
        return editor.commit()
    }

    private fun installState(release: UpdateRelease): UpdateState = pendingInstallIntent?.let {
        UpdateState.AwaitingUserAction(release, currentArtifact(), activeInstallSessionId!!)
    } ?: UpdateState.Installing(release, currentArtifact(), activeInstallSessionId)

    private fun restoreInstallState(release: UpdateRelease) {
        _state.value = installState(release)
        if (_state.value is UpdateState.AwaitingUserAction) {
            if (foregroundChecker()) resumePendingInstallInternal() else postInstallNotification(release)
        }
    }

    private fun UpdateState?.isLongRunningUpdateOperation(): Boolean = this is UpdateState.Downloading ||
        this is UpdateState.Installing ||
        this is UpdateState.AwaitingUserAction

    private fun pendingInstallIsCurrent(): Boolean {
        val sessionId = activeInstallSessionId ?: return false
        val release = loadPersistedRelease() ?: return false
        val state = _state.value as? UpdateState.AwaitingUserAction ?: return false
        return activeInstallReleaseId == release.id &&
            state.release.id == release.id &&
            state.sessionId == sessionId
    }

    private fun canInstallPackages(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

    private fun startPendingInstall(intent: Intent) {
        try {
            // Launching the authoritative action from the app should retire the notification
            // just as tapping its content intent would; terminal cleanup remains centralized in
            // clearInstallReference().
            cancelInstallNotification()
            pendingInstallStarter(intent)
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            val release = loadPersistedRelease()
            val artifact = currentArtifact()
            abandonActiveInstallSession()
            _state.value = if (release != null && artifact != null) {
                UpdateState.Downloaded(release, artifact)
            } else {
                UpdateState.Error(UpdateStage.INSTALL, UpdateError.DownloadedFileMissing, false, release, artifact)
            }
            android.util.Log.e(TAG, "Could not start the package installer", error)
        }
    }

    private fun postUpdateAvailableNotification(release: UpdateRelease) {
        runCatching {
            if (isUpdateNotificationSuppressed(preferences, release.id, System.currentTimeMillis())) return@runCatching
            val notificationManager = context.getSystemService(NotificationManager::class.java) ?: return@runCatching
            val notifications = NotificationManagerCompat.from(context)
            if (!notifications.areNotificationsEnabled()) return@runCatching
            val channelId = context.getString(R.string.notification_updates_channel_id)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = notificationManager.getNotificationChannel(channelId)
                if (channel?.importance == NotificationManager.IMPORTANCE_NONE) return@runCatching
                if (channel == null) {
                    notificationManager.createNotificationChannel(
                        NotificationChannel(
                            channelId,
                            context.getString(R.string.notification_updates_channel_title),
                            NotificationManager.IMPORTANCE_DEFAULT,
                        )
                    )
                }
            }
            val contentIntent = PendingIntent.getActivity(
                context,
                C.UPDATE_NOTIFICATION_REQUEST_CODE,
                Intent()
                    .setComponent(ComponentName(context, MainActivity::class.java))
                    .setPackage(context.packageName)
                    .putExtra(MainActivity.EXTRA_OPEN_UPDATE_DETAILS, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            notifications.notify(
                UPDATE_NOTIFICATION_ID,
                NotificationCompat.Builder(context, channelId)
                    .setSmallIcon(R.drawable.notification_icon)
                    .setContentTitle(context.getString(R.string.update_available_title, release.displayVersion))
                    .setContentText(context.getString(R.string.update_notification_text))
                    .setContentIntent(contentIntent)
                    .setAutoCancel(true)
                    .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                    .build(),
            )
            preferences.edit {
                putString(C.UPDATE_NOTIFIED_VERSION, release.id)
                putLong(
                    C.UPDATE_NOTIFICATION_SUPPRESSED_UNTIL,
                    System.currentTimeMillis() + NOT_NOW_MILLIS,
                )
            }
        }.onFailure { error ->
            runCatching { android.util.Log.w(TAG, "Could not post update notification", error) }
        }
    }

    private fun postInstallNotification(release: UpdateRelease) {
        val intent = pendingInstallIntent ?: return
        val notificationManager = context.getSystemService(NotificationManager::class.java)
        val channelId = context.getString(R.string.notification_updates_channel_id)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
            notificationManager.getNotificationChannel(channelId) == null
        ) {
            notificationManager.createNotificationChannel(
                NotificationChannel(
                    channelId,
                    context.getString(R.string.notification_updates_channel_title),
                    NotificationManager.IMPORTANCE_DEFAULT,
                )
            )
        }
        val contentIntent = PendingIntent.getActivity(
            context,
            activeInstallSessionId ?: C.UPDATE_INSTALL_REQUEST_CODE,
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        notificationManager.notify(
            INSTALL_NOTIFICATION_ID,
            NotificationCompat.Builder(context, channelId)
                .setSmallIcon(R.drawable.notification_icon)
                .setContentTitle(context.getString(R.string.update_install_notification_title))
                .setContentText(context.getString(R.string.update_ready_to_install, release.displayVersion))
                .setContentIntent(contentIntent)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .build(),
        )
    }

    private fun clearReleaseAndDownload() {
        dismissUpdateNotification()
        removeDownload(activeDownloadId)
        clearDownloadReference()
        preferences.edit()
            .remove(C.UPDATE_AVAILABLE_VERSION)
            .remove(C.UPDATE_AVAILABLE_TITLE)
            .remove(C.UPDATE_AVAILABLE_BODY)
            .remove(C.UPDATE_AVAILABLE_URL)
            .remove(C.UPDATE_AVAILABLE_PUBLISHED_AT)
            .remove(C.UPDATE_AVAILABLE_DOWNLOAD_URL)
            .remove(C.UPDATE_AVAILABLE_ASSET_NAME)
            .remove(C.UPDATE_AVAILABLE_SIZE)
            .remove(C.UPDATE_AVAILABLE_EXPECTED_VERSION_CODE)
            .remove(C.UPDATE_AVAILABLE_EXPECTED_SHA256)
            .remove(C.UPDATE_NOTIFIED_VERSION)
            .remove(C.UPDATE_NOTIFICATION_SUPPRESSED_UNTIL)
            .remove(C.UPDATE_AUTOMATIC_PROMPT_VERSION)
            .remove(C.UPDATE_DOWNLOADED_VERSION)
            .commit()
        clearInstallReference()
    }

    private fun removeDownload(id: Long?) {
        id ?: return
        runCatching { downloadStore?.remove(id) }
            .onFailure { android.util.Log.w(TAG, "Could not remove update download $id", it) }
    }

    private fun clearDownloadReference() {
        cancelDownloadMonitor()
        activeDownloadId = null
        preferences.edit()
            .remove(C.UPDATE_DOWNLOAD_ID)
            .remove(C.UPDATE_DOWNLOAD_FILE)
            .commit()
    }

    private fun cancelDownloadMonitor() {
        downloadMonitor?.cancel()
    }

    private fun fileNameFor(release: UpdateRelease, asset: UpdateAsset): String {
        val suffix = release.id.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return "xtra-update-$suffix-${asset.name.substringAfterLast('/')}"
    }

    private fun markAttempted() {
        preferences.edit { putLong(C.UPDATE_LAST_ATTEMPTED, System.currentTimeMillis()) }
    }

    private fun markSuccessful(now: Long) {
        val rateLimitedUntil = preferences.getLong(C.UPDATE_RATE_LIMITED_UNTIL, 0L)
        preferences.edit {
            putLong(C.UPDATE_LAST_CHECKED, now)
            if (rateLimitedUntil <= now) remove(C.UPDATE_RATE_LIMITED_UNTIL)
        }
    }

    private fun markRateLimited(retryAtMillis: Long?) {
        val now = System.currentTimeMillis()
        preferences.edit {
            putLong(
                C.UPDATE_RATE_LIMITED_UNTIL,
                retryAtMillis ?: now + RATE_LIMIT_COOLDOWN_MILLIS,
            )
        }
    }

    private fun isRateLimitCooldownActive(now: Long = System.currentTimeMillis()): Boolean =
        preferences.getLong(C.UPDATE_RATE_LIMITED_UNTIL, 0L) > now

    companion object {
        const val APK_MIME_TYPE = "application/vnd.android.package-archive"
        private const val UPDATE_NOTIFICATION_ID = 4201
        private const val INSTALL_NOTIFICATION_ID = 4202
        private const val TAG = "UpdateRepository"
        // Used only when GitHub omits both Retry-After and X-RateLimit-Reset.
        private const val RATE_LIMIT_COOLDOWN_MILLIS = 60L * 60L * 1_000L
        private const val DAY_MILLIS = 86_400_000L
        private const val NOT_NOW_MILLIS = DAY_MILLIS
        private const val MAX_RELEASE_HISTORY_PAGES = 20
        private const val RELEASE_HISTORY_NOTES_VERSION = 2
    }
}
