package com.github.andreyasadchy.xtra.repository

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsCategory
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsField
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsFieldKey
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsLogger
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsSeverity
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsTransport
import com.github.andreyasadchy.xtra.model.ui.TwitchChannelDropCampaign
import com.github.andreyasadchy.xtra.model.ui.TwitchChannelDrop
import com.github.andreyasadchy.xtra.model.ui.TwitchDrop
import com.github.andreyasadchy.xtra.model.ui.TwitchDropCampaign
import com.github.andreyasadchy.xtra.model.ui.TwitchDropImageSource
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.chat.CurrentDropSessionResult
import com.github.andreyasadchy.xtra.util.chat.DropProgressUpdate
import com.github.andreyasadchy.xtra.util.chat.GqlDropsParser
import com.github.andreyasadchy.xtra.util.prefs
import com.github.andreyasadchy.xtra.util.tokenPrefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap
import java.io.IOException

data class DropsInventoryState(
    val drops: List<TwitchDrop> = emptyList(),
    val loaded: Boolean = false,
    val refreshing: Boolean = false,
    val error: Throwable? = null,
    val authenticated: Boolean = false,
    val autoClaiming: Boolean = false,
    val autoClaimFailed: Boolean = false,
)

interface DropsPageRepository {
    val inventory: StateFlow<DropsInventoryState>
    val dashboard: StateFlow<List<TwitchDropCampaign>>
    val dashboardError: StateFlow<Throwable?>

    suspend fun refreshInventory(force: Boolean = false): DropsInventoryState
    suspend fun refreshDashboard(force: Boolean = false): List<TwitchDropCampaign>
    suspend fun autoClaimCompletedDropsIfEnabled(): Int
    suspend fun claim(drop: TwitchDrop): Boolean
    suspend fun loadCampaignDetails(campaignId: String): TwitchDropCampaign?
}

class DropsRepository(
    private val context: Context,
    private val graphQLRepository: GraphQLRepository,
    private val metadataCache: MetadataCache,
    private val diagnosticsLogger: DiagnosticsLogger? = null,
) : DropsPageRepository {
    private val inventoryRefreshMutex = Mutex()
    private val dashboardRefreshMutex = Mutex()
    private val claimMutex = Mutex()
    private val progressMutex = Mutex()
    private val cacheMutex = Mutex()
    private val cacheWriteMutex = Mutex()
    private val completedClaims = ConcurrentHashMap.newKeySet<String>()
    private val channelDropScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO,
    )
    private val channelDropSemaphore = Semaphore(MAX_CHANNEL_DROP_REQUESTS)
    private val campaignDetailsSemaphore = Semaphore(1)
    private val channelDropCatalog = ExpiringSingleFlightCache<String, List<TwitchChannelDropCampaign>>(
        ttlMillis = CHANNEL_CATALOG_CACHE_MILLIS,
        scope = channelDropScope,
        loadSemaphore = channelDropSemaphore,
    )
    private val campaignDetails = ExpiringSingleFlightCache<CampaignDetailsCacheKey, TwitchDropCampaign>(
        ttlMillis = CAMPAIGN_DETAILS_CACHE_MILLIS,
        scope = channelDropScope,
        loadSemaphore = campaignDetailsSemaphore,
        maxEntries = MAX_CAMPAIGN_DETAILS_CACHE_ENTRIES,
    )
    private val channelCatalogReconcileAttempts = ConcurrentHashMap<String, String>()
    private val _inventory = MutableStateFlow(DropsInventoryState())
    private val _dashboard = MutableStateFlow<List<TwitchDropCampaign>>(emptyList())
    private val _dashboardError = MutableStateFlow<Throwable?>(null)

    private inline fun logDiagnostics(block: DiagnosticsLogger.() -> Unit) {
        val logger = diagnosticsLogger ?: return
        if (logger.isEnabled) logger.block()
    }

    @Volatile
    private var lastInventoryRefreshElapsed = 0L

    @Volatile
    private var lastDashboardRefreshElapsed = 0L

    private var dashboardLoaded = false
    private var cacheAccountId: String? = null

    override val inventory: StateFlow<DropsInventoryState> = _inventory.asStateFlow()
    override val dashboard: StateFlow<List<TwitchDropCampaign>> = _dashboard.asStateFlow()
    override val dashboardError: StateFlow<Throwable?> = _dashboardError.asStateFlow()

    override suspend fun refreshInventory(force: Boolean): DropsInventoryState =
        inventoryRefreshMutex.withLock {
            val headers = TwitchApiHelper.getGQLHeaders(context, true)
            if (headers[C.HEADER_TOKEN].isNullOrBlank()) {
                clearUnauthenticatedState()
                return@withLock _inventory.value
            }

            val userId = currentUserId()
            loadCachedState(userId)

            val now = SystemClock.elapsedRealtime()
            if (!force &&
                lastInventoryRefreshElapsed != 0L &&
                _inventory.value.loaded &&
                now - lastInventoryRefreshElapsed < INVENTORY_CACHE_MILLIS
            ) {
                return@withLock _inventory.value
            }

            _inventory.value = _inventory.value.copy(
                refreshing = true,
                authenticated = true,
            )
            try {
                val body = graphQLRepository.loadDropsInventory(
                    context.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                    headers,
                )
                val drops = GqlDropsParser.parseInventory(body)
                    ?: error("Twitch Drops inventory response changed or failed")
                if (userId != currentUserId()) return@withLock _inventory.value
                lastInventoryRefreshElapsed = SystemClock.elapsedRealtime()
                _inventory.update { current ->
                    current.copy(
                        drops = drops.map { drop ->
                            // Inventory can lag a successful mutation by one or more refreshes.
                            if (drop.dropInstanceId != null && drop.dropInstanceId in completedClaims) {
                                drop.copy(isClaimed = true, dropInstanceId = null)
                            } else drop
                        },
                        loaded = true,
                        refreshing = false,
                        error = null,
                        authenticated = true,
                    )
                }
                logDiagnostics {
                    event(
                    category = DiagnosticsCategory.DROPS,
                    transport = DiagnosticsTransport.LOCAL,
                    operation = "DropsRepository",
                    event = "inventory_updated",
                    fields = listOf(DiagnosticsField(DiagnosticsFieldKey.COUNT, drops.size.toString())),
                    )
                }
                persistCachedState(userId)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                logDiagnostics {
                    event(
                    category = DiagnosticsCategory.DROPS,
                    severity = DiagnosticsSeverity.ERROR,
                    transport = DiagnosticsTransport.LOCAL,
                    operation = "DropsRepository",
                    event = "inventory_refresh_failed",
                    code = "refresh_failed",
                    )
                }
                _inventory.value = _inventory.value.copy(
                    refreshing = false,
                    error = error,
                    authenticated = true,
                )
            } finally {
                // A timeout or lifecycle cancellation can interrupt the request before the
                // normal success/error state is written. Never leave the UI stuck loading.
                if (_inventory.value.refreshing) {
                    _inventory.value = _inventory.value.copy(refreshing = false)
                }
            }
            _inventory.value
        }

    override suspend fun refreshDashboard(force: Boolean): List<TwitchDropCampaign> =
        dashboardRefreshMutex.withLock {
            val headers = TwitchApiHelper.getGQLHeaders(context, true)
            if (headers[C.HEADER_TOKEN].isNullOrBlank()) {
                clearUnauthenticatedState()
                return@withLock emptyList()
            }
            val userId = currentUserId()
            loadCachedState(userId)
            val now = SystemClock.elapsedRealtime()
            if (!force &&
                dashboardLoaded &&
                now - lastDashboardRefreshElapsed < INVENTORY_CACHE_MILLIS
            ) {
                return@withLock _dashboard.value
            }
            try {
                val body = graphQLRepository.loadDropsDashboard(
                    context.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                    headers,
                )
                GqlDropsParser.parseDashboard(body)
                    ?.also {
                        logDiagnostics {
                            event(
                            category = DiagnosticsCategory.DROPS,
                            transport = DiagnosticsTransport.LOCAL,
                            operation = "DropsRepository",
                            event = "dashboard_updated",
                            fields = listOf(DiagnosticsField(DiagnosticsFieldKey.COUNT, it.size.toString())),
                            )
                        }
                        if (currentUserId() != userId) return@withLock _dashboard.value
                        _dashboard.value = it
                        _dashboardError.value = null
                        dashboardLoaded = true
                        lastDashboardRefreshElapsed = SystemClock.elapsedRealtime()
                        persistCachedState(userId)
                    }
                    ?: error("Twitch Drops dashboard response changed or failed")
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                logDiagnostics {
                    event(
                        category = DiagnosticsCategory.DROPS,
                        severity = DiagnosticsSeverity.ERROR,
                        transport = DiagnosticsTransport.LOCAL,
                        operation = "DropsRepository",
                        event = "dashboard_refresh_failed",
                        code = "refresh_failed",
                    )
                }
                _dashboardError.value = error
                _dashboard.value
            }
        }

    override suspend fun loadCampaignDetails(campaignId: String): TwitchDropCampaign? {
        if (campaignId.isBlank()) return null

        val account = currentUserId() ?: return null
        val headers = TwitchApiHelper.getGQLHeaders(context, true)
        if (headers[C.HEADER_TOKEN].isNullOrBlank() || currentUserId() != account) return null

        val details = campaignDetails.get(CampaignDetailsCacheKey(account, campaignId)) {
            try {
                val body = graphQLRepository.loadDropCampaignDetails(
                    context.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                    headers,
                    account,
                    campaignId,
                )
                if (currentUserId() == account) {
                    GqlDropsParser.parseCampaignDetails(body, campaignId)
                } else {
                    null
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            }
        }
        return details?.takeIf { currentUserId() == account }
    }

    suspend fun refreshChannelDropCatalog(
        channelId: String?,
        force: Boolean = false,
    ): List<TwitchChannelDropCampaign>? {
        val id = channelId?.takeIf { it.isNotBlank() } ?: return null
        val headers = TwitchApiHelper.getGQLHeaders(context, true)
        if (headers[C.HEADER_TOKEN].isNullOrBlank()) return null

        val cacheKey = channelCacheKey(id)
        val networkLibrary = context.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP)
        return channelDropCatalog.get(cacheKey, force) {
            val body = try {
                graphQLRepository.loadAvailableDrops(networkLibrary, headers, id)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "Unable to load channel Drops (${error::class.simpleName})")
                return@get null
            }
            if (body.contains("PersistedQueryNotFound", ignoreCase = true) ||
                body.contains("Persisted query not found", ignoreCase = true)
            ) {
                Log.w(TAG, "Twitch AvailableDrops persisted query was not found")
            }
            val result = GqlDropsParser.parseAvailableDrops(body)
            if (result != null) {
                logDiagnostics {
                    event(
                        category = DiagnosticsCategory.DROPS,
                        transport = DiagnosticsTransport.LOCAL,
                        operation = "DropsRepository",
                        event = "channel_catalog_updated",
                        fields = listOf(
                            DiagnosticsField(DiagnosticsFieldKey.CHANNEL_ID, id),
                            DiagnosticsField(DiagnosticsFieldKey.COUNT, result.sumOf { it.drops.size }.toString()),
                        ),
                    )
                }
            } else {
                logDiagnostics {
                    event(
                        category = DiagnosticsCategory.DROPS,
                        severity = DiagnosticsSeverity.ERROR,
                        transport = DiagnosticsTransport.LOCAL,
                        operation = "DropsRepository",
                        event = "channel_catalog_parse_failed",
                        code = "schema_changed",
                    )
                }
                Log.w(TAG, "Twitch AvailableDrops response schema changed")
            }
            result
        }
    }

    suspend fun refreshChannelDrops(
        channelId: String?,
        currentSession: CurrentDropSessionResult? = null,
        currentSessionKey: String? = null,
        isSessionCurrent: () -> Boolean = { true },
        channelGameId: String? = null,
    ): List<TwitchDrop> {
        val id = channelId?.takeIf { it.isNotBlank() } ?: return emptyList()
        val gameId = channelGameId?.takeIf { it.isNotBlank() } ?: return emptyList()
        val headers = TwitchApiHelper.getGQLHeaders(context, true)
        if (headers[C.HEADER_TOKEN].isNullOrBlank()) return emptyList()

        var available = refreshChannelDropCatalog(id)
            ?: throw IOException("Channel Drops are temporarily unavailable")
        val matchingGameCampaigns = available.filter { campaign -> campaign.gameId == gameId }
        val availableIds = matchingGameCampaigns
            .flatMap { campaign -> campaign.drops.filter(TwitchChannelDrop::isWatchTimeDrop) }
            .mapTo(mutableSetOf(), TwitchChannelDrop::id)
        val effectiveSession = currentSession.takeIf { currentSession == null || isSessionCurrent() }
        val sessionProgress = (effectiveSession as? CurrentDropSessionResult.Present)?.progress
        // CurrentDropSessionContext is account scoped: Twitch ignores its channel variables.
        // Use it only to update a drop the channel catalog independently confirms as a
        // watch-time drop. Never let a session ID expand the channel's eligible drops.
        val projected = projectDropsForChannel(inventory.value.drops, availableIds)
        val progress = sessionProgress ?: return projected
        val inventoryDrop = projected.firstOrNull { it.id == progress.dropId }
        if (inventoryDrop != null) {
            if (!isSessionCurrent()) return projected
            return projected.map { drop ->
                if (drop.id == progress.dropId) {
                    drop.copy(
                        currentMinutesWatched = maxOf(
                            drop.currentMinutesWatched,
                            progress.currentMinutesWatched,
                        ),
                    )
                } else {
                    drop
                }
            }
        }

        fun matchingCatalogDrops(campaigns: List<TwitchChannelDropCampaign>): List<Pair<TwitchChannelDropCampaign, TwitchChannelDrop>> =
            campaigns.flatMap { campaign ->
                campaign.drops
                    .filter { it.id == progress.dropId && it.isWatchTimeDrop }
                    .map { campaign to it }
            }

        var catalogMatches = matchingCatalogDrops(matchingGameCampaigns)
        val reconciliationKey = "${channelCacheKey(id)}:${progress.dropId}"
        val sessionKey = currentSessionKey.orEmpty()
        var shouldReconcileCatalog = false
        if (catalogMatches.isEmpty()) {
            channelCatalogReconcileAttempts.compute(reconciliationKey) { _, previousSession ->
                if (previousSession == sessionKey) {
                    previousSession
                } else {
                    shouldReconcileCatalog = true
                    sessionKey
                }
            }
        }
        if (shouldReconcileCatalog) {
            logDiagnostics {
                event(
                    category = DiagnosticsCategory.DROPS,
                    transport = DiagnosticsTransport.LOCAL,
                    operation = "DropsRepository",
                    event = "session_drop_catalog_refreshed",
                    fields = listOf(
                        DiagnosticsField(DiagnosticsFieldKey.CHANNEL_ID, id),
                        DiagnosticsField(DiagnosticsFieldKey.DROP_ID, progress.dropId),
                    ),
                )
            }
            refreshChannelDropCatalog(id, force = true)?.let { refreshed ->
                available = refreshed
                catalogMatches = matchingCatalogDrops(refreshed.filter { campaign -> campaign.gameId == gameId })
            }
        }

        if (!isSessionCurrent()) return projected

        if (catalogMatches.isEmpty()) {
            logDiagnostics {
                event(
                    category = DiagnosticsCategory.DROPS,
                    transport = DiagnosticsTransport.LOCAL,
                    operation = "DropsRepository",
                    event = "session_drop_unmatched",
                    fields = listOf(
                        DiagnosticsField(DiagnosticsFieldKey.CHANNEL_ID, id),
                        DiagnosticsField(DiagnosticsFieldKey.DROP_ID, progress.dropId),
                        DiagnosticsField(DiagnosticsFieldKey.COUNT, available.sumOf { it.drops.size }.toString()),
                    ),
                )
            }
            return projected
        }

        val distinctMatches = catalogMatches.distinct()
        if (distinctMatches.size != 1) {
            logDiagnostics {
                event(
                    category = DiagnosticsCategory.DROPS,
                    severity = DiagnosticsSeverity.WARN,
                    transport = DiagnosticsTransport.LOCAL,
                    operation = "DropsRepository",
                    event = "session_drop_ambiguous",
                    fields = listOf(
                        DiagnosticsField(DiagnosticsFieldKey.CHANNEL_ID, id),
                        DiagnosticsField(DiagnosticsFieldKey.DROP_ID, progress.dropId),
                        DiagnosticsField(DiagnosticsFieldKey.COUNT, distinctMatches.size.toString()),
                    ),
                )
            }
            return projected
        }

        val (campaign, catalogDrop) = distinctMatches.single()
        val benefit = catalogDrop.benefits.firstOrNull()
        if (progress.requiredMinutesWatched != null &&
            progress.requiredMinutesWatched != catalogDrop.requiredMinutesWatched
        ) {
            logDiagnostics {
                event(
                    category = DiagnosticsCategory.DROPS,
                    severity = DiagnosticsSeverity.WARN,
                    transport = DiagnosticsTransport.LOCAL,
                    operation = "DropsRepository",
                    event = "session_drop_requirement_mismatch",
                    fields = listOf(
                        DiagnosticsField(DiagnosticsFieldKey.DROP_ID, progress.dropId),
                        DiagnosticsField(
                            DiagnosticsFieldKey.PROGRESS,
                            "${progress.currentMinutesWatched}/${progress.requiredMinutesWatched}",
                        ),
                        DiagnosticsField(DiagnosticsFieldKey.COUNT, catalogDrop.requiredMinutesWatched.toString()),
                    ),
                )
            }
        }
        val sessionDrop = TwitchDrop(
            id = catalogDrop.id,
            campaignId = campaign.id,
            campaignName = campaign.name ?: campaign.localizedTitle,
            gameName = campaign.gameName,
            name = catalogDrop.name,
            rewardName = benefit?.name,
            imageUrl = benefit?.imageUrl ?: campaign.imageUrl,
            dropInstanceId = null,
            sessionOnly = true,
            currentMinutesWatched = progress.currentMinutesWatched,
            requiredMinutesWatched = catalogDrop.requiredMinutesWatched,
            isClaimed = false,
            benefits = catalogDrop.benefits,
            campaignStartTime = catalogDrop.startTime ?: campaign.startTime,
            campaignEndTime = catalogDrop.endTime ?: campaign.endTime,
            imageSource = TwitchDropImageSource.ORIGINAL,
        )
        logDiagnostics {
            event(
                category = DiagnosticsCategory.DROPS,
                transport = DiagnosticsTransport.LOCAL,
                operation = "DropsRepository",
                event = "session_drop_projected",
                fields = listOf(
                    DiagnosticsField(DiagnosticsFieldKey.CHANNEL_ID, id),
                    DiagnosticsField(DiagnosticsFieldKey.DROP_ID, progress.dropId),
                    DiagnosticsField(
                        DiagnosticsFieldKey.PROGRESS,
                        "${progress.currentMinutesWatched}/${catalogDrop.requiredMinutesWatched}",
                    ),
                ),
            )
        }
        return projected + sessionDrop
    }

    suspend fun refreshCurrentDropProgress(
        channelId: String?,
    ): CurrentDropSessionResult {
        val id = channelId?.takeIf { it.isNotBlank() }
            ?: return CurrentDropSessionResult.Unavailable(
                CurrentDropSessionResult.Unavailable.Reason.QUERY_FAILED,
            )
        val headers = TwitchApiHelper.getGQLHeaders(context, true)
        if (headers[C.HEADER_TOKEN].isNullOrBlank()) {
            return CurrentDropSessionResult.Unavailable(
                CurrentDropSessionResult.Unavailable.Reason.QUERY_FAILED,
            )
        }

        logCurrentDropSessionEvent("current_session_poll", id)
        val result = try {
            val body = channelDropSemaphore.withPermit {
                graphQLRepository.loadCurrentDrop(
                    networkLibrary = context.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                    headers = headers,
                    channelId = id,
                )
            }
            GqlDropsParser.parseCurrentDropSession(body)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            CurrentDropSessionResult.Unavailable(
                CurrentDropSessionResult.Unavailable.Reason.QUERY_FAILED,
            )
        }
        when (result) {
            is CurrentDropSessionResult.Present -> logDiagnostics {
                event(
                    category = DiagnosticsCategory.PROGRESSION,
                    transport = DiagnosticsTransport.LOCAL,
                    operation = "DropsRepository",
                    event = "current_session_present",
                    fields = listOf(
                        DiagnosticsField(DiagnosticsFieldKey.CHANNEL_ID, id),
                        DiagnosticsField(DiagnosticsFieldKey.DROP_ID, result.progress.dropId),
                        DiagnosticsField(
                            DiagnosticsFieldKey.PROGRESS,
                            "${result.progress.currentMinutesWatched}/${result.progress.requiredMinutesWatched ?: "?"}",
                        ),
                    ),
                )
            }
            CurrentDropSessionResult.None -> logCurrentDropSessionEvent("current_session_none", id)
            is CurrentDropSessionResult.Unavailable -> logDiagnostics {
                event(
                    category = DiagnosticsCategory.PROGRESSION,
                    severity = DiagnosticsSeverity.WARN,
                    transport = DiagnosticsTransport.LOCAL,
                    operation = "DropsRepository",
                    event = if (result.reason == CurrentDropSessionResult.Unavailable.Reason.SCHEMA_CHANGED) {
                        "current_session_schema_failed"
                    } else {
                        "current_session_request_failed"
                    },
                    code = result.reason.name.lowercase(),
                    fields = listOf(DiagnosticsField(DiagnosticsFieldKey.CHANNEL_ID, id)),
                )
            }
        }
        return result
    }

    suspend fun applyDropProgress(
        update: DropProgressUpdate,
        expectedUserId: String? = currentUserId(),
        isStillCurrent: () -> Boolean = { true },
    ): Boolean = progressMutex.withLock {
        if (currentUserId() != expectedUserId || !isStillCurrent()) return@withLock false
        val current = _inventory.value
        var changed = false
        val drops = current.drops.map { drop ->
            if (drop.id != update.dropId) {
                drop
            } else {
                val currentMinutes = maxOf(drop.currentMinutesWatched, update.currentMinutesWatched)
                val requiredMinutes = drop.requiredMinutesWatched.takeIf { it > 0 }
                    ?: update.requiredMinutesWatched
                    ?: drop.requiredMinutesWatched
                if (currentMinutes != drop.currentMinutesWatched ||
                    requiredMinutes != drop.requiredMinutesWatched
                ) {
                    changed = true
                    drop.copy(
                        currentMinutesWatched = currentMinutes,
                        requiredMinutesWatched = requiredMinutes,
                    )
                } else {
                    drop
                }
            }
        }
        if (changed) {
            if (currentUserId() != expectedUserId || !isStillCurrent()) return@withLock false
            logDiagnostics {
                event(
                category = DiagnosticsCategory.PROGRESSION,
                transport = DiagnosticsTransport.LOCAL,
                operation = "DropsRepository",
                event = "progress_applied",
                fields = listOf(
                    DiagnosticsField(DiagnosticsFieldKey.DROP_ID, update.dropId),
                    DiagnosticsField(
                        DiagnosticsFieldKey.PROGRESS,
                        "${update.currentMinutesWatched}/${update.requiredMinutesWatched ?: "?"}",
                    ),
                ),
                )
            }
            // Session progress does not validate the Inventory claim identifiers or
            // claimed state, so it must not clear an Inventory refresh failure.
            if (!_inventory.compareAndSet(current, current.copy(drops = drops))) return@withLock false
            persistCachedState(expectedUserId)
        }
        changed
    }

    override suspend fun claim(drop: TwitchDrop): Boolean {
        val success = claimMutex.withLock { claimWithoutReconciliation(drop) }
        if (success) refreshInventory(force = true)
        return success
    }

    private suspend fun claimWithoutReconciliation(drop: TwitchDrop): Boolean {
        val userId = currentUserId() ?: return false
        val state = inventory.value
        if (!drop.isClaimable || state.error != null || !state.authenticated ||
            cacheAccountId != userId ||
            state.drops.none { it.id == drop.id && it.dropInstanceId == drop.dropInstanceId && it.isClaimable }
        ) return false
        val claimId = drop.dropInstanceId?.takeIf { it.isNotBlank() }
            ?: return false
        if (claimId in completedClaims) {
            markClaimed(claimId)
            return true
        }

        val headers = TwitchApiHelper.getGQLHeaders(context, true)
        if (headers[C.HEADER_TOKEN].isNullOrBlank()) return false
        logDiagnostics {
            event(
            category = DiagnosticsCategory.DROPS,
            transport = DiagnosticsTransport.LOCAL,
            operation = "DropsRepository",
            event = "claim_request",
            fields = listOf(DiagnosticsField(DiagnosticsFieldKey.DROP_ID, drop.id)),
            )
        }
        val body = graphQLRepository.claimDrop(
            context.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
            headers,
            claimId,
        )
        val success = GqlDropsParser.claimSucceeded(body)
        if (userId != currentUserId() || userId != cacheAccountId) return false
        if (success) {
            completedClaims += claimId
            markClaimed(claimId)
        }
        logDiagnostics {
            event(
            category = DiagnosticsCategory.DROPS,
            severity = if (success) DiagnosticsSeverity.INFO else DiagnosticsSeverity.WARN,
            transport = DiagnosticsTransport.LOCAL,
            operation = "DropsRepository",
            event = "claim_result",
            code = if (success) "success" else "claim_failed",
            fields = listOf(
                DiagnosticsField(DiagnosticsFieldKey.DROP_ID, drop.id),
                DiagnosticsField(DiagnosticsFieldKey.CLAIMED, success.toString()),
            ),
            )
        }
        return success
    }

    override suspend fun autoClaimCompletedDropsIfEnabled(): Int {
        val userId = currentUserId() ?: return 0
        fun enabled(): Boolean = userId == currentUserId() && userId == cacheAccountId &&
            context.prefs().getBoolean(C.CHAT_DROPS_AUTO_CLAIM, false) &&
            inventory.value.run { authenticated && loaded && error == null }

        val claimed = claimMutex.withLock {
            if (!enabled()) return 0
            val ready = inventory.value.drops.filter(TwitchDrop::isClaimable).distinctBy { it.dropInstanceId }
            _inventory.update { it.copy(autoClaiming = ready.isNotEmpty(), autoClaimFailed = false) }
            try {
                claimReadyDrops(ready, ::enabled, ::claimWithoutReconciliation).also { count ->
                    if (enabled() && count < ready.size) {
                        _inventory.update { it.copy(autoClaimFailed = true) }
                    }
                }
            } finally {
                _inventory.update { it.copy(autoClaiming = false) }
            }
        }
        if (claimed > 0 && currentUserId() == userId) refreshInventory(force = true)
        return claimed
    }

    private suspend fun markClaimed(claimId: String) {
        _inventory.update { state ->
            state.copy(drops = state.drops.map {
                if (it.dropInstanceId == claimId) it.copy(isClaimed = true, dropInstanceId = null) else it
            })
        }
        persistCachedState(currentUserId())
    }

    private suspend fun loadCachedState(userId: String?) {
        if (userId.isNullOrBlank()) return
        cacheMutex.withLock {
            if (!dropsCacheMustReload(cacheAccountId, userId)) return@withLock
            completedClaims.clear()
            channelCatalogReconcileAttempts.clear()
            val cached = runCatching { metadataCache.readDrops(userId) }.getOrNull()
            _inventory.value = if (cached == null) {
                DropsInventoryState(authenticated = true)
            } else {
                DropsInventoryState(
                    drops = cached.drops.map { it.copy(dropInstanceId = null) },
                    loaded = true,
                    authenticated = true,
                )
            }
            cacheAccountId = userId
            _dashboardError.value = null
            _dashboard.value = cached?.campaigns.orEmpty()
            dashboardLoaded = false
            lastInventoryRefreshElapsed = 0L
            lastDashboardRefreshElapsed = 0L
        }
    }

    private suspend fun clearUnauthenticatedState() {
        cacheMutex.withLock {
            completedClaims.clear()
            cacheAccountId = null
            _inventory.value = DropsInventoryState()
            _dashboard.value = emptyList()
            _dashboardError.value = null
            dashboardLoaded = false
            channelDropCatalog.clear()
            campaignDetails.clear()
            channelCatalogReconcileAttempts.clear()
            lastInventoryRefreshElapsed = 0L
            lastDashboardRefreshElapsed = 0L
        }
    }

    private suspend fun persistCachedState(userId: String?) {
        if (userId.isNullOrBlank()) return
        val snapshot = DropsCacheSnapshot(
            drops = _inventory.value.drops.map { it.copy(dropInstanceId = null) },
            campaigns = _dashboard.value,
        )
        cacheWriteMutex.withLock {
            runCatching { metadataCache.writeDrops(userId, snapshot) }
        }
    }

    private fun currentUserId(): String? =
        context.tokenPrefs().getString(C.USER_ID, null)?.takeIf { it.isNotBlank() }

    private fun logCurrentDropSessionEvent(eventName: String, channelId: String) {
        logDiagnostics {
            event(
                category = DiagnosticsCategory.PROGRESSION,
                transport = DiagnosticsTransport.LOCAL,
                operation = "DropsRepository",
                event = eventName,
                fields = listOf(DiagnosticsField(DiagnosticsFieldKey.CHANNEL_ID, channelId)),
            )
        }
    }

    private fun channelCacheKey(channelId: String): String =
        "${currentUserId().orEmpty()}:$channelId"

    companion object {
        private const val INVENTORY_CACHE_MILLIS = 45_000L
        private const val CHANNEL_CATALOG_CACHE_MILLIS = 5 * 60_000L
        private const val CAMPAIGN_DETAILS_CACHE_MILLIS = 5 * 60_000L
        private const val MAX_CAMPAIGN_DETAILS_CACHE_ENTRIES = 64
        private const val MAX_CHANNEL_DROP_REQUESTS = 3
        private const val TAG = "DropsRepository"
    }
}

private data class CampaignDetailsCacheKey(
    val userId: String,
    val campaignId: String,
)

internal suspend fun claimReadyDrops(
    ready: List<TwitchDrop>,
    enabled: () -> Boolean,
    claim: suspend (TwitchDrop) -> Boolean,
): Int {
    var claimed = 0
    for (drop in ready) {
        if (!enabled()) break
        try {
            if (claim(drop)) claimed++
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // A failed request must not starve unrelated rewards later in the inventory.
        }
    }
    return claimed
}

internal fun projectDropsForChannel(
    drops: List<TwitchDrop>,
    availableIds: Set<String>,
): List<TwitchDrop> = drops.filter { it.id in availableIds }

internal fun mergeDropsWithDashboard(
    drops: List<TwitchDrop>,
    campaigns: List<TwitchDropCampaign>,
): List<TwitchDrop> {
    if (drops.isEmpty()) return emptyList()
    // Preserve first-match behavior when dashboard pages overlap.
    val byId = campaigns.asReversed().associateBy { it.id }
    return drops.map { drop ->
        val campaign = byId[drop.campaignId]
        val catalog = campaign?.drops?.firstOrNull { it.id == drop.id }
        val catalogImage = catalog?.benefits?.firstNotNullOfOrNull { it.imageUrl }
        val useCatalogImage = drop.imageSource == TwitchDropImageSource.GAME_BOX_ART && catalogImage != null
        val dashboardImage = if (useCatalogImage) catalogImage else drop.imageUrl ?: catalogImage
        drop.copy(
            campaignName = drop.campaignName ?: campaign?.name,
            gameName = drop.gameName ?: campaign?.gameName,
            imageUrl = dashboardImage,
            imageSource = when {
                drop.imageUrl != null && !useCatalogImage -> drop.imageSource
                catalogImage != null -> TwitchDropImageSource.ORIGINAL
                else -> drop.imageSource
            },
            benefits = drop.benefits.ifEmpty { catalog?.benefits.orEmpty() },
            campaignStartTime = drop.campaignStartTime ?: campaign?.startTime,
            campaignEndTime = drop.campaignEndTime ?: campaign?.endTime,
        )
    }
}

internal fun dropsCacheMustReload(
    cachedAccountId: String?,
    userId: String?,
): Boolean = !userId.isNullOrBlank() && cachedAccountId != userId
