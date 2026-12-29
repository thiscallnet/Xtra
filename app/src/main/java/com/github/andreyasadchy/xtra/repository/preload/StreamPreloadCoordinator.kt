package com.github.andreyasadchy.xtra.repository.preload

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.github.andreyasadchy.xtra.BuildConfig
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.repository.PlayerRepository
import com.github.andreyasadchy.xtra.repository.streamfeed.StreamFeedRefreshCoordinator
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.util.concurrent.ConcurrentHashMap

/** Main-thread viewport and playback updates always reconcile, even with unchanged eligibility.
 * Capability callbacks can repeat for unrelated changes such as bandwidth. */
internal class StreamPreloadPolicyGate {
    private var lastEligibility: Boolean? = null

    fun shouldReconcile(eligible: Boolean, policyChangeOnly: Boolean): Boolean {
        if (policyChangeOnly && eligible == lastEligibility) return false
        lastEligibility = eligible
        return true
    }
}

/** Publish before a cache hit can complete, and never let a cancelled job remove its replacement. */
internal fun ConcurrentHashMap<String, Job>.schedulePreload(
    key: String,
    scope: CoroutineScope,
    work: suspend () -> Unit,
) {
    val job = scope.launch(start = CoroutineStart.LAZY) { work() }
    if (putIfAbsent(key, job) != null) {
        job.cancel()
        return
    }
    // Completion also runs when the scope was cancelled before the body could start.
    job.invokeOnCompletion { remove(key, job) }
    job.start()
}

/** Cancels speculative work while preserving a promoted flight for the current configuration. */
internal fun cancelBrowsingFlights(
    resolver: StreamPreloadResolver,
    configurationFingerprint: String?,
) {
    configurationFingerprint?.let {
        resolver.cancelObsolete(configurationFingerprint = it, activeLogins = emptySet())
    } ?: resolver.cancelAll()
}

/**
 * App-scoped owner of stream resolve preloads. UI code only reports visible
 * candidates. This class owns dwell timing, request limits, cache lifetime and
 * cancellation so recycled view holders cannot create request storms.
 */
@OptIn(UnstableApi::class)
class StreamPreloadCoordinator(
    context: Context,
    private val playerRepository: PlayerRepository,
    private val streamFeedRefreshCoordinator: StreamFeedRefreshCoordinator,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val elapsedRealtimeMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val mediaPreloadRuntime: StreamMedia3Runtime? = null,
    private val configurationStore: StreamPlaybackConfigurationStore = StreamPlaybackConfigurationStore(context),
) {
    private val context = context.applicationContext
    private val preferences = context.prefs()
    private val cache = StreamPreloadUrlCache(elapsedRealtimeMs = elapsedRealtimeMs)
    private val vodPreviewUrls = StreamPreloadUrlCache(
        maxEntries = StreamPreloadPolicy.MAX_VOD_PREVIEW_URLS,
        elapsedRealtimeMs = elapsedRealtimeMs,
    )
    private val urlOwnership = StreamPreloadUrlOwnership(cache)
    private val scheduledJobs = ConcurrentHashMap<String, Job>()
    private val dwellStarts = ConcurrentHashMap<String, Long>()
    private val viewports = ConcurrentHashMap<String, ViewportState>()
    private val mediaOperationLock = Any()
    private val mediaOperationGate = StreamMediaPreloadOperationGate()
    private var mediaReconcileJob: Job? = null

    @Volatile
    private var mediaPreloadKeepChannelLogin: String? = null

    @Volatile
    private var mediaPreloadsKnownCleared = false

    @Volatile
    private var configuration: StreamPlaybackConfiguration? = null

    @Volatile
    private var selectedChannelLogin: String? = null

    @Volatile
    private var minimizedLogin: String? = null

    @Volatile
    private var previewActive = false

    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key != C.STREAM_PREVIEW_MODE && key != C.STREAM_PRELOAD_MODE) return@OnSharedPreferenceChangeListener
        Handler(Looper.getMainLooper()).post(::handlePreloadPreferenceChanged)
    }

    private val resolver = StreamPreloadResolver(
        scope = scope,
        elapsedRealtimeMs = elapsedRealtimeMs,
        canStart = ::canPreload,
        isEligible = ::isEligible,
        isPreviewEligible = { streamKey -> isEligible(streamKey, forPreview = true) },
        onResolved = ::onResolverSuccess,
        onFailed = { key, error -> debug("failed:${error::class.simpleName}", key.channelLogin) },
    )

    init {
        preferences.registerOnSharedPreferenceChangeListener(preferenceListener)
    }

    fun updateViewport(viewportKey: String, candidates: Collection<StreamPreloadCandidate>, scrolling: Boolean) {
        val wasScrolling = viewports.values.any { it.scrolling }
        mediaPreloadKeepChannelLogin = null
        val now = elapsedRealtimeMs()
        val normalized = candidates
            .filter { it.channelLogin.isNotBlank() }
            .associateBy { it.streamKey.ifBlank { it.channelLogin.trim().lowercase() } }
        viewports[viewportKey] = ViewportState(normalized, scrolling)
        val isScrolling = viewports.values.any { it.scrolling }
        // Stream preloading is a speculative optimization for in-feed previews;
        // it must not resolve or register media when previews are disabled.
        if (previewMode() == StreamPreviewMode.OFF) {
            stopSpeculativePreloads()
            return
        }
        if (isScrolling) {
            if (!wasScrolling) enterScrolling()
            return
        }
        normalized.keys.forEach { dwellStarts.putIfAbsent(it, now) }
        pruneDwellStarts(now)
        if (preloadMode() != StreamPreloadMode.OFF) {
            reconcilePreloads(refreshConfiguration())
        } else {
            stopStreamPreloads()
        }
    }

    fun detachViewport(viewportKey: String) {
        val wasScrolling = viewports.values.any { it.scrolling }
        if (viewports.remove(viewportKey) == null) return
        val isScrolling = viewports.values.any { it.scrolling }
        val activeKeys = viewports.values.flatMap { it.candidates.keys }.toSet()
        scheduledJobs.keys.filter { it !in activeKeys }.forEach { key ->
            scheduledJobs.remove(key)?.cancel()
            dwellStarts.remove(key)
        }
        if (previewMode() == StreamPreviewMode.OFF) {
            stopSpeculativePreloads()
            return
        }
        if (isScrolling) {
            if (!wasScrolling) enterScrolling()
            return
        }
        if (viewports.isEmpty() || preloadMode() == StreamPreloadMode.OFF) {
            stopStreamPreloads()
        } else {
            reconcilePreloads(refreshConfiguration())
        }
    }

    fun setViewportScrolling(viewportKey: String, scrolling: Boolean) {
        val state = viewports[viewportKey] ?: return
        if (state.scrolling == scrolling) return
        val wasScrolling = viewports.values.any { it.scrolling }
        viewports[viewportKey] = state.copy(scrolling = scrolling)
        if (previewMode() == StreamPreviewMode.OFF) {
            stopSpeculativePreloads()
            return
        }
        val isScrolling = viewports.values.any { it.scrolling }
        if (isScrolling) {
            val now = elapsedRealtimeMs()
            state.candidates.keys.forEach { dwellStarts[it] = now }
            if (!wasScrolling) enterScrolling()
        } else if (wasScrolling && preloadMode() != StreamPreloadMode.OFF) {
            reconcilePreloads(refreshConfiguration())
        } else if (wasScrolling) {
            clearMediaPreloads()
        }
    }

    fun onAppBackground() {
        viewports.clear()
        dwellStarts.clear()
        cancelScheduledJobs()
        cancelBrowsingFlights()
        clearMediaPreloads()
    }

    fun onAppForeground() {
        refreshConfiguration()
    }

    /** Keeps speculative sample loading out of the way while a preview is decoding. */
    fun setPreviewActive(active: Boolean) {
        if (previewActive == active) return
        previewActive = active
        if (active) {
            clearMediaPreloads()
        } else if (previewMode() != StreamPreviewMode.OFF && preloadMode() != StreamPreloadMode.OFF) {
            requestMediaPreloadReconcile()
        }
    }

    /** Stop browsing work when playback takes ownership, retaining only the selected flight. */
    fun onPlaybackEntered() {
        // Keep only card metadata. A stationary list won't send another scroll event
        // on minimize. Detach, pause and app background still drop the viewport.
        dwellStarts.clear()
        cancelScheduledJobs()
        val selected = selectedChannelLogin
        selectedChannelLogin = null
        val config = refreshConfiguration()
        resolver.cancelAll(
            keepLogins = selected?.let(::setOf).orEmpty(),
            configurationFingerprint = config.fingerprint,
        )
        clearMediaPreloads(selected)
    }

    fun onPlayerVisibilityChanged(minimizedChannel: String?, playerStillOpen: Boolean) {
        val wasMinimized = minimizedLogin != null
        minimizedLogin = minimizedChannel?.trim()?.takeIf { it.isNotEmpty() }
        if (minimizedLogin == null) {
            if (wasMinimized) {
                cancelScheduledJobs()
                cancelBrowsingFlights()
            }
            // Closing the player can leave the same cards visible without another scroll.
            if (playerStillOpen) return
        }
        if (viewports.isEmpty() || !allowsSpeculativeStreamPreload(previewMode(), preloadMode())) return
        dwellStarts.clear()
        reconcilePreloads(refreshConfiguration())
    }

    fun onStreamSelected(stream: Stream) {
        selectedChannelLogin = stream.channelLogin?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        selectedChannelLogin?.let { login ->
            val config = refreshConfiguration()
            if (resolver.promoteForPlayback(login, config.fingerprint)) debug("promoted", login)
        }
        debug("selected", stream.channelLogin)
    }

    internal val playbackConfiguration get() = configurationStore.refresh().configuration

    // Warm master callbacks run on main. A cold URL may already be available
    // on IO while main is still creating the player view.
    internal class SelectedMasterStart {
        @Volatile var resolvedColdUrl: PlaybackUrl? = null
        private var inflated = false
        private var pending: (() -> Unit)? = null

        fun whenInflated(start: () -> Unit) {
            if (inflated) start() else pending = start
        }

        fun onInflated() {
            inflated = true
            val start = pending
            pending = null
            start?.invoke()
        }
    }

    internal class PlaybackUrl(val url: String, val warm: Boolean, val availableMs: Long)

    internal class SelectedUrl(
        val login: String,
        val fingerprint: String,
        val startedMs: Long,
        val request: Deferred<PlaybackUrl>,
        val master: SelectedMasterStart = SelectedMasterStart(),
    ) {
        fun matches(channelLogin: String, configuration: String, nowMs: Long) =
            login == channelLogin && configuration == fingerprint &&
                nowMs - startedMs in 0 until StreamPreloadPolicy.URL_TTL_MS

        fun coldUrlForPreparation(configuration: String, nowMs: Long): PlaybackUrl? =
            master.resolvedColdUrl?.takeIf {
                !it.warm && !request.isCancelled && matches(login, configuration, nowMs)
            }
    }

    /** Explicit playback only. Join a promoted preview or start the cold request at tap time. */
    internal fun prepareSelectedUrl(login: String): SelectedUrl? {
        if (login.isBlank()) return null
        val config = playbackConfiguration
        if (config.customStreamProxyEnabled) return null
        val startedMs = elapsedRealtimeMs()
        val master = SelectedMasterStart()
        val miniPlayer = minimizedLogin != null
        val request = scope.async(Dispatchers.Main.immediate) {
            playbackUrl(login, config, master, miniPlayer)
        }
        return SelectedUrl(login, config.fingerprint, startedMs, request, master)
    }

    internal suspend fun playbackUrl(
        login: String,
        config: StreamPlaybackConfiguration,
        selected: SelectedMasterStart? = null,
        miniPlayer: Boolean = false,
    ): PlaybackUrl {
        refreshConfiguration(config)
        val warm = resolveForPlayback(login, config)
        if (warm != null) {
            val result = PlaybackUrl(warm, true, elapsedRealtimeMs())
            if (selected != null && miniPlayer) {
                mediaPreloadRuntime?.prepareSelectedPlaylist(scope, warm, config)
            } else if (selected != null) {
                selected.whenInflated {
                    if (configurationStore.current.fingerprint == config.fingerprint) {
                        mediaPreloadRuntime?.prepareSelectedMasterIfNeeded(scope, login, warm, config)
                    }
                }
            }
            return result
        }
        // Resume on IO so the playlist can start even during a long first layout on main.
        return withContext(Dispatchers.IO) {
            val url = requestStreamUrl(login, config)
            // Capture resolution on the worker, before main can be blocked inflating the player.
            val result = PlaybackUrl(url, false, elapsedRealtimeMs())
            if (selected != null) mediaPreloadRuntime?.prepareSelectedPlaylist(scope, url, config)
            if (!miniPlayer) selected?.resolvedColdUrl = result
            result
        }
    }

    private suspend fun resolveForPlayback(login: String, config: StreamPlaybackConfiguration): String? {
        urlOwnership.forPlayback(login, config.fingerprint)?.let {
            debug("playback_hit_url", login)
            return it
        }
        resolver.joinForPlayback(login, config.fingerprint)?.let {
            debug("playback_join_url", login)
            return it
        }
        urlOwnership.forPlayback(login, config.fingerprint)?.let {
            debug("playback_hit_url", login)
            return it
        }
        debug("playback_miss", login)
        return null
    }

    /** Resolves only through the shared URL flight/cache. It never creates a second request. */
    suspend fun resolveForPreview(channelLogin: String?): String? {
        val login = channelLogin?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val config = refreshConfiguration()
        // Preview is a reader, not the owner of the URL. Fullscreen playback must
        // still be able to consume this exact signed URL for Media3 handoff.
        urlOwnership.forPreview(login, config.fingerprint)?.let { return it }
        resolver.join(login, config.fingerprint, forPreview = true)?.let { return it }
        if (!canResolvePreview()) return null
        val key = currentCandidates().firstOrNull { it.channelLogin.equals(login, true) }
            ?.streamKey
            ?: login
        return preloadUrl(login, key, forPreview = true)
    }

    /** Resolves a VOD playlist for a visible preview without consuming live URL ownership. */
    suspend fun resolveVodForPreview(videoId: String?): String? {
        val id = videoId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val config = refreshConfiguration()
        if (!canResolvePreview()) return null
        vodPreviewUrls.get(id, config.fingerprint)?.let { return it }
        val url = runCatching {
            playerRepository.loadVideoPlaylistUrl(
                networkLibrary = config.networkLibrary,
                gqlHeaders = config.gqlHeaders,
                videoId = id,
                playerType = config.playerType,
                supportedCodecs = config.supportedCodecs,
            ).first
        }.getOrNull() ?: return null
        if (refreshConfiguration().fingerprint != config.fingerprint) return null
        vodPreviewUrls.put(id, url, config.fingerprint)
        return url
    }

    private val preloadPolicy = StreamPreloadPolicyGate()

    internal fun onNetworkOrPowerChanged() {
        if (viewports.isEmpty() || viewports.values.any { it.scrolling }) return
        if (streamFeedRefreshCoordinator.isPlayerFullscreen ||
            (streamFeedRefreshCoordinator.isPlayerActive && minimizedLogin == null)
        ) return
        if (!allowsSpeculativeStreamPreload(previewMode(), preloadMode())) return
        reconcilePreloads(configuration ?: return, policyChangeOnly = true)
    }

    private fun reconcilePreloads(config: StreamPlaybackConfiguration, policyChangeOnly: Boolean = false) {
        if (previewMode() == StreamPreviewMode.OFF) {
            stopSpeculativePreloads()
            return
        }
        val eligible = canPreload() && canResolveStream() && viewports.values.none { it.scrolling }
        if (!preloadPolicy.shouldReconcile(eligible, policyChangeOnly)) return
        if (policyChangeOnly) debug("policy_preload_eligible=$eligible", null)
        val ranked = if (eligible) {
            StreamPreloadPolicy.urlCandidates(currentCandidates(), minimizedLogin)
        } else {
            emptyList()
        }
        val activeKeys = ranked.map { it.streamKey.ifBlank { it.channelLogin.trim().lowercase() } }.toSet()
        scheduledJobs.keys
            .filter { it !in activeKeys }
            .forEach { key -> scheduledJobs.remove(key)?.cancel() }
        resolver.cancelObsolete(
            configurationFingerprint = config.fingerprint,
            activeLogins = ranked.map { it.channelLogin.trim().lowercase() }.toSet(),
        )
        requestMediaPreloadReconcile()
        if (ranked.isEmpty()) {
            cancelScheduledJobs()
        } else {
            scheduleRankedCandidates(ranked, config)
        }
    }

    private fun scheduleRankedCandidates(
        ranked: List<StreamPreloadCandidate>,
        config: StreamPlaybackConfiguration,
    ) {
        ranked.forEach { candidate ->
            val key = candidate.streamKey.ifBlank { candidate.channelLogin.trim().lowercase() }
            if (scheduledJobs.containsKey(key) || cache.get(candidate.channelLogin, config.fingerprint) != null) return@forEach
            scheduledJobs.schedulePreload(key, scope) {
                val dwellStart = dwellStarts[key] ?: elapsedRealtimeMs()
                val remaining = StreamPreloadPolicy.URL_DWELL_MS - (elapsedRealtimeMs() - dwellStart)
                if (remaining > 0) delay(remaining)
                if (isEligible(key)) preloadUrl(candidate.channelLogin, key)
            }
        }
    }

    private suspend fun preloadUrl(channelLogin: String, streamKey: String, forPreview: Boolean = false): String? {
        if (!forPreview && previewMode() == StreamPreviewMode.OFF) return null
        if (!(if (forPreview) canResolvePreview() else canResolveStream()) || !isEligible(streamKey, forPreview)) return null
        val config = refreshConfiguration()
        cache.get(channelLogin, config.fingerprint)?.let {
            debug("url_cache_hit", channelLogin)
            return it
        }
        if (config.customStreamProxyEnabled) {
            val directUrl = StreamPreloadPolicy.customStreamProxyUrl(config.customStreamProxyUrl, channelLogin)
            if (directUrl != null) {
                cache.put(channelLogin, directUrl, config.fingerprint)
                debug("custom_proxy_url_ready", channelLogin)
                return directUrl
            }
            return null
        }
        return resolver.preload(channelLogin, streamKey, config.fingerprint, forPreview = forPreview) {
            debug("url_start", channelLogin)
            requestStreamUrl(channelLogin, config)
        }
    }

    private suspend fun requestStreamUrl(channelLogin: String, config: StreamPlaybackConfiguration) =
        playerRepository.loadStreamPlaylistUrl(
            context = context,
            networkLibrary = config.networkLibrary,
            gqlHeaders = config.gqlHeaders,
            channelLogin = channelLogin,
            randomDeviceId = config.randomDeviceId,
            xDeviceId = config.xDeviceId,
            playerType = config.playerType,
            supportedCodecs = config.supportedCodecs,
            proxyPlaybackAccessToken = config.proxyPlaybackAccessToken,
            proxyHost = config.proxyHost,
            proxyPort = config.proxyPort,
            proxyUser = config.proxyUser,
            proxyPassword = config.proxyPassword,
            lowLatency = config.lowLatency,
        )

    private fun onResolverSuccess(key: StreamPreloadFlightKey, url: String) {
        if (refreshConfiguration().fingerprint == key.configurationFingerprint) {
            cache.put(key.channelLogin, url, key.configurationFingerprint)
            debug("url_ready", key.channelLogin)
            if (previewMode() != StreamPreviewMode.OFF && preloadMode() != StreamPreloadMode.OFF) {
                requestMediaPreloadReconcile()
            }
        } else {
            debug("url_discarded_configuration_changed", key.channelLogin)
        }
    }

    private fun currentCandidates(): List<StreamPreloadCandidate> =
        viewports.values.flatMap { it.candidates.values }

    private fun requestMediaPreloadReconcile() {
        scheduleMediaOperation("media_reconcile") { runtime ->
            if (!mediaPreloadEligible()) {
                mediaPreloadsKnownCleared = true
                runtime.clearPreloads(mediaPreloadKeepChannelLogin)
                return@scheduleMediaOperation
            }

            val currentConfig = configurationStore.current
            if (configuration?.fingerprint != currentConfig.fingerprint) {
                refreshConfiguration()
                return@scheduleMediaOperation
            }

            // Read the viewport and URL cache on Main immediately before handing
            // candidates to Media3. The resolver callback may have captured an
            // obsolete ranking while a scroll/background transition was queued.
            val ranked = StreamPreloadPolicy.rank(currentCandidates())
                .take(StreamPreloadPolicy.MAX_URL_CANDIDATES)
            val candidates = ranked.mapIndexedNotNull { rank, candidate ->
                cache.get(candidate.channelLogin, currentConfig.fingerprint)?.let { url ->
                    LiveMediaPreloadCandidate(
                        channelLogin = candidate.channelLogin,
                        url = url,
                        rank = rank,
                        title = candidate.title,
                        channelName = candidate.channelName,
                        channelLogo = candidate.channelLogo,
                    )
                }
            }
            if (!mediaPreloadEligible()) {
                mediaPreloadsKnownCleared = true
                runtime.clearPreloads(mediaPreloadKeepChannelLogin)
                return@scheduleMediaOperation
            }
            runtime.reconcile(candidates)
            mediaPreloadsKnownCleared = false
            mediaPreloadKeepChannelLogin = null
        }
    }

    private fun clearMediaPreloads(keepChannelLogin: String? = null) {
        val normalizedKeep = keepChannelLogin?.trim()?.lowercase()
        if (mediaPreloadsKnownCleared && mediaPreloadKeepChannelLogin == normalizedKeep) return
        mediaPreloadKeepChannelLogin = normalizedKeep
        mediaPreloadsKnownCleared = true
        debug("media_clear", mediaPreloadKeepChannelLogin)
        scheduleMediaOperation("media_clear") { runtime ->
            runtime.clearPreloads(mediaPreloadKeepChannelLogin)
        }
    }

    private fun mediaPreloadEligible(): Boolean =
        !streamFeedRefreshCoordinator.isPlayerActive &&
            allowsSpeculativeStreamPreload(previewMode(), preloadMode()) &&
            !previewActive &&
            viewports.isNotEmpty() &&
            viewports.values.none { it.scrolling } &&
            canPreload() &&
            canResolveStream()

    private fun scheduleMediaOperation(
        event: String,
        operation: (StreamMedia3Runtime) -> Unit,
    ) {
        val runtime = mediaPreloadRuntime ?: return
        synchronized(mediaOperationLock) {
            val epoch = mediaOperationGate.begin()
            mediaReconcileJob?.cancel()
            mediaReconcileJob = scope.launch(Dispatchers.Main) {
                yield()
                mediaOperationGate.runIfCurrent(epoch) {
                    runCatching { operation(runtime) }
                        .onFailure { debug("${event}_failed", it::class.simpleName) }
                }
            }
        }
    }

    private fun invalidateMediaOperations() {
        synchronized(mediaOperationLock) {
            mediaOperationGate.invalidate()
            mediaReconcileJob?.cancel()
            mediaReconcileJob = null
        }
    }

    private fun isEligible(streamKey: String): Boolean {
        return isEligible(streamKey, forPreview = false)
    }

    private fun isEligible(streamKey: String, forPreview: Boolean): Boolean {
        if (!forPreview && previewMode() == StreamPreviewMode.OFF) return false
        if (!(if (forPreview) canResolvePreview() else canPreload()) || viewports.values.any { it.scrolling }) return false
        // Speculative preloading is intentionally bounded, but visible previews are not.
        // Every selected preview gets a shared resolver flight; the resolver semaphore still
        // limits network work while allowing the remaining visible cards to queue behind it.
        val rankedCandidates = if (forPreview) StreamPreloadPolicy.rank(currentCandidates())
            else StreamPreloadPolicy.urlCandidates(currentCandidates(), minimizedLogin)
        val rankedKeys = rankedCandidates
            .map { it.streamKey.ifBlank { it.channelLogin.trim().lowercase() } }
        return streamKey in rankedKeys
    }

    private fun pruneDwellStarts(now: Long) {
        val visible = currentCandidates().map { it.streamKey.ifBlank { it.channelLogin.trim().lowercase() } }.toSet()
        dwellStarts.entries.toList().forEach { (key, startedAt) ->
            if (key !in visible && now - startedAt > StreamPreloadPolicy.EVICTION_GRACE_MS) {
                dwellStarts.remove(key)
            }
        }
    }

    private fun cancelScheduledJobs() {
        scheduledJobs.entries.forEach { (key, job) ->
            if (scheduledJobs.remove(key, job)) job.cancel()
        }
    }

    private fun cancelBrowsingFlights() {
        // Keep a playback-promoted flight even before the coordinator has cached
        // its configuration object. The store is the authoritative fingerprint.
        val fingerprint = configuration?.fingerprint ?: configurationStore.current.fingerprint
        cancelBrowsingFlights(resolver, fingerprint)
    }

    private fun handlePreloadPreferenceChanged() {
        if (previewMode() == StreamPreviewMode.OFF) {
            stopSpeculativePreloads()
        } else if (preloadMode() == StreamPreloadMode.OFF) {
            stopStreamPreloads()
        } else {
            reconcilePreloads(refreshConfiguration())
        }
    }

    private fun stopSpeculativePreloads() {
        cancelScheduledJobs()
        resolver.cancelSpeculative(configurationStore.current.fingerprint)
        clearMediaPreloads()
    }

    private fun stopStreamPreloads() {
        cancelScheduledJobs()
        cancelBrowsingFlights()
        clearMediaPreloads()
    }

    private fun enterScrolling() {
        debug("scroll_enter", null)
        cancelScheduledJobs()
        cancelBrowsingFlights()
        clearMediaPreloads()
    }

    private fun refreshConfiguration(next: StreamPlaybackConfiguration = configurationStore.current): StreamPlaybackConfiguration {
        if (configuration?.fingerprint != next.fingerprint) {
            cache.setConfiguration(next.fingerprint)
            vodPreviewUrls.clear()
            resolver.cancelAll()
            invalidateMediaOperations()
            mediaPreloadRuntime?.let { runtime ->
                scheduleMediaOperation("media_configuration_invalidation") { runtime.invalidateConfiguration() }
            }
            debug("configuration_changed", null)
        }
        configuration = next
        return next
    }

    private fun preloadMode(): StreamPreloadMode =
        StreamPreloadMode.fromPreference(context.prefs().getString(C.STREAM_PRELOAD_MODE, StreamPreloadMode.WIFI_ONLY.preferenceValue))

    private fun previewMode(): StreamPreviewMode =
        StreamPreviewPolicy.mode(context)

    private fun canPreload(): Boolean {
        val prefs = context.prefs()
        if (prefs.getBoolean(C.PLAYER_STREAM_PROXY, false) && prefs.getString(C.PLAYER_PROXY_URL, null).isNullOrBlank()) return false
        if ((context as? XtraApp)?.isInForeground == false) return false
        if (streamFeedRefreshCoordinator.isPlayerFullscreen) return false
        val powerManager = context.getSystemService(PowerManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP && powerManager?.isPowerSaveMode == true) return false
        if (streamFeedRefreshCoordinator.isPlayerActive) {
            return minimizedLogin != null && canResolvePreview() && canResolveStream()
        }
        return canResolveStream() || canResolvePreview()
    }

    private fun canResolveStream(): Boolean =
        canResolveNetwork(preloadMode())

    private fun canResolvePreview(): Boolean =
        canResolveNetwork(
            when (previewMode()) {
                StreamPreviewMode.OFF -> StreamPreloadMode.OFF
                StreamPreviewMode.WIFI_ONLY -> StreamPreloadMode.WIFI_ONLY
                StreamPreviewMode.WIFI_AND_MOBILE -> StreamPreloadMode.WIFI_AND_MOBILE
            }
        )

    private fun canResolveNetwork(mode: StreamPreloadMode): Boolean {
        if (mode == StreamPreloadMode.OFF) return false
        val connectivityManager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val capabilities = connectivityManager.getNetworkCapabilities(connectivityManager.activeNetwork) ?: return false
        if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return false
        return when (mode) {
            StreamPreloadMode.OFF -> false
            StreamPreloadMode.WIFI_ONLY -> capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            StreamPreloadMode.WIFI_AND_MOBILE -> capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        }
    }

    private fun debug(event: String, channelLogin: String?) {
        if (BuildConfig.DEBUG) Log.d("StreamPreload", "$event${channelLogin?.let { " channel=$it" }.orEmpty()}")
    }

    private data class ViewportState(
        val candidates: Map<String, StreamPreloadCandidate>,
        val scrolling: Boolean,
    )

}
