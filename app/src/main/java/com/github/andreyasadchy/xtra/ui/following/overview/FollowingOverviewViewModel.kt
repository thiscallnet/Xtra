package com.github.andreyasadchy.xtra.ui.following.overview

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.graphql.type.BroadcastType
import com.github.andreyasadchy.xtra.graphql.type.VideoSort
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.model.ui.UpcomingStream
import com.github.andreyasadchy.xtra.model.ui.Video
import com.github.andreyasadchy.xtra.model.VideoHistory
import com.github.andreyasadchy.xtra.repository.ChannelStreamStartsRepository
import com.github.andreyasadchy.xtra.repository.GraphQLRepository
import com.github.andreyasadchy.xtra.repository.HelixRepository
import com.github.andreyasadchy.xtra.repository.LocalChannelFollowsRepository
import com.github.andreyasadchy.xtra.repository.FollowingOverviewCacheSnapshot
import com.github.andreyasadchy.xtra.repository.MetadataCache
import com.github.andreyasadchy.xtra.repository.RecommendationAuthMode
import com.github.andreyasadchy.xtra.repository.RecommendationMenu
import com.github.andreyasadchy.xtra.repository.RecommendationsRepository
import com.github.andreyasadchy.xtra.repository.RecommendationSource
import com.github.andreyasadchy.xtra.repository.datasource.withHelixBroadcasterTypes
import com.github.andreyasadchy.xtra.repository.PlayerRepository
import com.github.andreyasadchy.xtra.repository.streamfeed.RefreshReason
import com.github.andreyasadchy.xtra.db.StreamFeedState
import com.github.andreyasadchy.xtra.repository.streamfeed.StreamFeedFreshnessPolicy
import com.github.andreyasadchy.xtra.repository.streamfeed.StreamFeedCache
import com.github.andreyasadchy.xtra.repository.streamfeed.StreamFeedRefreshCoordinator
import com.github.andreyasadchy.xtra.repository.streamfeed.StreamFeedSpec
import com.github.andreyasadchy.xtra.repository.streamfeed.StreamFeedSpecs
import com.github.andreyasadchy.xtra.repository.streamfeed.StreamFeedKey
import com.github.andreyasadchy.xtra.ui.common.StreamsSortDialog
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.prefs
import com.github.andreyasadchy.xtra.util.tokenPrefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.time.ZoneId
import kotlin.time.Clock
import kotlin.time.Instant

private const val OVERVIEW_REQUEST_CONCURRENCY = 6
private const val LIVE_SHELF_LIMIT = 12

internal enum class LiveStatus { CURRENT, CHECKING, CACHED }

internal fun liveStatus(state: StreamFeedState?, now: Long, refreshing: Boolean): LiveStatus = when {
    StreamFeedFreshnessPolicy.isFresh(now, state?.lastSuccessAt) -> LiveStatus.CURRENT
    refreshing -> LiveStatus.CHECKING
    else -> LiveStatus.CACHED
}

private fun observeLiveStatus(state: StreamFeedState?, refreshing: Boolean) = flow {
    val now = System.currentTimeMillis()
    val status = liveStatus(state, now, refreshing)
    emit(status)
    if (status == LiveStatus.CURRENT) {
        val expiresAt = requireNotNull(state?.lastSuccessAt) + StreamFeedFreshnessPolicy.LIVE_STREAM_SOFT_TTL_MS
        delay(expiresAt - now)
        emit(liveStatus(state, System.currentTimeMillis(), refreshing))
    }
}

internal class OverviewFeed(
    val keys: List<String>,
    val live: List<Stream>,
    val liveIds: Set<String>,
    val status: LiveStatus,
) {
    constructor(keys: List<String>, streams: List<Stream>) : this(
        keys,
        streams.take(LIVE_SHELF_LIMIT),
        if (overviewFeedLimit(keys) == Int.MAX_VALUE) {
            streams.mapNotNullTo(hashSetOf()) { it.channelId }
        } else emptySet(),
        LiveStatus.CURRENT,
    )

    fun withStatus(status: LiveStatus) =
        if (this.status == status) this else OverviewFeed(keys, live, liveIds, status)
}

internal fun overviewFeedLimit(keys: List<String>): Int = when {
    FollowingOverviewSections.RECOMMENDED in keys || FollowingOverviewSections.RECENTLY_OFFLINE in keys ||
        FollowingOverviewSections.EXPECTED_SOON in keys -> Int.MAX_VALUE
    FollowingOverviewSections.LIVE in keys -> LIVE_SHELF_LIMIT
    else -> 0
}

// Acquire the schedule quota first, so even a hundred schedules cannot queue
// ahead of a late Helix fallback or a local supplement for Continue.
internal class UpcomingRequests(private val shared: Semaphore, recentVideos: Job?) {
    private val reserved = if (recentVideos == null) 0 else OVERVIEW_REQUEST_CONCURRENCY / 2
    private val quota = Semaphore(OVERVIEW_REQUEST_CONCURRENCY, acquiredPermits = reserved)

    init {
        recentVideos?.invokeOnCompletion { repeat(reserved) { quota.release() } }
    }

    suspend fun <T> withPermit(request: suspend () -> T): T =
        quota.withPermit { shared.withPermit { request() } }
}

@OptIn(ExperimentalCoroutinesApi::class)
class FollowingOverviewViewModel(
    applicationContext: Context,
    private val localChannelFollowsRepository: LocalChannelFollowsRepository,
    private val graphQLRepository: GraphQLRepository,
    private val helixRepository: HelixRepository,
    private val streamFeedCache: StreamFeedCache,
    val refreshCoordinator: StreamFeedRefreshCoordinator,
    private val metadataCache: MetadataCache,
    private val recommendationsRepository: RecommendationsRepository,
    private val playerRepository: PlayerRepository,
    private val channelStreamStartsRepository: ChannelStreamStartsRepository,
) : ViewModel() {

    private val applicationContext = applicationContext
    private val accountId = MutableStateFlow(readCurrentUserId())
    private val streamSort = MutableStateFlow(readStreamSort())
    private var recommendationsJob: Job? = null
    private var recommendationsGeneration = 0L
    private var overviewContentJob: Job? = null
    private var overviewContentGeneration = 0L
    private var lastRecommendationsRefreshAt = 0L
    private var lastRecentVideosRefreshAt = 0L
    private var lastUpcomingStreamsRefreshAt = 0L
    private var lastChannelVodsRefreshAt = 0L
    private var lastOfflineWindowMs = 0L
    private var channelVodsJob: Job? = null
    private var channelVodsGeneration = 0L

    private val _overviewSectionKeys = MutableStateFlow(readOverviewSectionKeys())
    private val feedKey = combine(accountId, streamSort) { userId, sort -> StreamFeedKey.followed(userId, sort) }
    private suspend fun allLiveChannelIds() = feedKey.flatMapLatest { key ->
        flow { emit(streamFeedCache.activeChannelIds(key)) }
    }.first()

    // One snapshot supplies the visible strip and the exclusions for all other shelves.
    internal val overviewFeed = combine(feedKey, _overviewSectionKeys, ::Pair).flatMapLatest { (key, keys) ->
        val limit = overviewFeedLimit(keys)
        if (limit == 0) flowOf(OverviewFeed(keys, emptyList()))
        else combine(
            if (key.byWatchTime && limit == Int.MAX_VALUE) {
                streamFeedCache.rankedOverview(key, LIVE_SHELF_LIMIT).map { (live, ids) ->
                    OverviewFeed(keys, live, ids, LiveStatus.CURRENT)
                }
            } else {
                streamFeedCache.activeItemsFlow(key, limit).map { OverviewFeed(keys, it) }
            },
            combine(streamFeedCache.observeState(key), refreshCoordinator.isRefreshing(key), ::Pair)
                .flatMapLatest { (state, refreshing) -> observeLiveStatus(state, refreshing) }
                .distinctUntilChanged(),
        ) { feed, status -> feed.withStatus(status) }
    }

    private val recentFollowedVideos = MutableStateFlow<List<Video>>(emptyList())
    val continueWatching: Flow<List<VideoHistory>> = _overviewSectionKeys
        .map { FollowingOverviewSections.CONTINUE in it }
        .distinctUntilChanged()
        .flatMapLatest { visible ->
            if (!visible) flowOf(emptyList())
            else combine(playerRepository.loadContinueWatching(CONTINUE_WATCHING_LIMIT), recentFollowedVideos) { history, videos ->
                mergeContinueWatching(history, videos, CONTINUE_WATCHING_LIMIT)
            }
        }

    private val _recentVideosLoading = MutableStateFlow(false)
    val recentVideosLoading: StateFlow<Boolean> = _recentVideosLoading

    private val _recentVideosResolved = MutableStateFlow(false)
    val recentVideosResolved: StateFlow<Boolean> = _recentVideosResolved

    private val _upcomingStreams = MutableStateFlow<List<UpcomingStream>>(emptyList())
    val upcomingStreams: StateFlow<List<UpcomingStream>> = _upcomingStreams

    private val _upcomingStreamsLoading = MutableStateFlow(false)
    val upcomingStreamsLoading: StateFlow<Boolean> = _upcomingStreamsLoading

    private val _upcomingStreamsResolved = MutableStateFlow(false)
    val upcomingStreamsResolved: StateFlow<Boolean> = _upcomingStreamsResolved

    private val _recentlyOfflineVideos = MutableStateFlow<List<Video>>(emptyList())
    val recentlyOfflineVideos: StateFlow<List<Video>> = _recentlyOfflineVideos

    private val _expectedStreams = MutableStateFlow<List<UpcomingStream>>(emptyList())
    val expectedStreams: StateFlow<List<UpcomingStream>> = _expectedStreams

    private val _channelVodsLoading = MutableStateFlow(false)
    val channelVodsLoading: StateFlow<Boolean> = _channelVodsLoading

    private val _channelVodsResolved = MutableStateFlow(false)
    val channelVodsResolved: StateFlow<Boolean> = _channelVodsResolved

    private val _recommendedStreams = MutableStateFlow<List<Stream>>(emptyList())
    val recommendedStreams: StateFlow<List<Stream>> = _recommendedStreams

    private val _recommendationsLoading = MutableStateFlow(false)
    val recommendationsLoading: StateFlow<Boolean> = _recommendationsLoading

    private val _recommendationsResolved = MutableStateFlow(false)
    val recommendationsResolved: StateFlow<Boolean> = _recommendationsResolved

    private val _recommendationsFailed = MutableStateFlow(false)
    val recommendationsFailed: StateFlow<Boolean> = _recommendationsFailed

    private val _recommendationSource = MutableStateFlow(RecommendationSource.UNAVAILABLE)
    val recommendationSource: StateFlow<RecommendationSource> = _recommendationSource

    private val _recommendationAuthMode = MutableStateFlow(RecommendationAuthMode.ANONYMOUS)
    val recommendationAuthMode: StateFlow<RecommendationAuthMode> = _recommendationAuthMode

    init {
        viewModelScope.launch {
            channelStreamStartsRepository.cleared.collect {
                lastChannelVodsRefreshAt = 0L
                _expectedStreams.value = emptyList()
            }
        }
    }

    fun syncCurrentAccount() {
        val newAccountId = readCurrentUserId()
        if (accountId.value != newAccountId) {
            accountId.value = newAccountId
            cancelRecommendations(clearData = true)
            cancelOverviewContent()
            lastRecommendationsRefreshAt = 0L
            lastRecentVideosRefreshAt = 0L
            lastUpcomingStreamsRefreshAt = 0L
            lastChannelVodsRefreshAt = 0L
            cancelChannelVods()
        }
        streamSort.value = readStreamSort()
    }

    fun refreshOverviewSections(force: Boolean = false) {
        val keys = readOverviewSectionKeys()
        val now = System.currentTimeMillis()
        val keysChanged = keys != _overviewSectionKeys.value
        val recommendationsInterval = if (_recommendationsFailed.value) {
            RECOMMENDATIONS_RETRY_MS
        } else RECOMMENDATIONS_TTL_MS
        val recommendationsDue = FollowingOverviewSections.RECOMMENDED in keys &&
            (force || now - lastRecommendationsRefreshAt >= recommendationsInterval)
        val recentVideosDue = FollowingOverviewSections.CONTINUE in keys &&
            (force || now - lastRecentVideosRefreshAt >= RECENT_VIDEOS_TTL_MS)
        val upcomingStreamsDue = FollowingOverviewSections.UPCOMING in keys &&
            (force || now - lastUpcomingStreamsRefreshAt >= UPCOMING_STREAMS_TTL_MS)
        val channelVodsVisible = FollowingOverviewSections.RECENTLY_OFFLINE in keys ||
                FollowingOverviewSections.EXPECTED_SOON in keys
        val channelVodsDue = channelVodsVisible &&
            (force || keysChanged || readRecentlyOfflineWindowMs() != lastOfflineWindowMs ||
                now - lastChannelVodsRefreshAt >= CHANNEL_VODS_TTL_MS)
        if (!force && !keysChanged && !recommendationsDue && !recentVideosDue && !upcomingStreamsDue && !channelVodsDue) {
            return
        }
        _overviewSectionKeys.value = keys
        if (FollowingOverviewSections.RECOMMENDED !in keys) {
            cancelRecommendations(clearData = false)
        } else if (force || recommendationsDue) {
            lastRecommendationsRefreshAt = now
            refreshRecommendations()
        }
        if (recentVideosDue) lastRecentVideosRefreshAt = now
        if (upcomingStreamsDue) lastUpcomingStreamsRefreshAt = now
        val inputs = RefreshInputs(if (channelVodsDue) CHANNEL_VODS_LIMIT else RECENT_VOD_LIMIT)
        if (!channelVodsVisible) {
            cancelChannelVods()
        } else if (channelVodsDue) {
            lastChannelVodsRefreshAt = now
            refreshChannelVods(inputs)
        }
        refreshOverviewContent(
            inputs,
            reloadRecentVideos = recentVideosDue,
            reloadUpcomingStreams = upcomingStreamsDue,
            force = force,
        )
    }

    private inner class RefreshInputs(limit: Int) {
        val requests = Semaphore(OVERVIEW_REQUEST_CONCURRENCY)
        val channels = RefreshRead { loadFollowedChannels() }
        val videos = RefreshRead { loadRecentFollowedVideos(limit, requests) { channels.get() } }
    }

    private fun refreshOverviewContent(
        inputs: RefreshInputs,
        reloadRecentVideos: Boolean,
        reloadUpcomingStreams: Boolean,
        force: Boolean,
    ) {
        val keys = _overviewSectionKeys.value
        val shouldLoadRecentVideos = FollowingOverviewSections.CONTINUE in keys
        val shouldLoadUpcomingStreams = FollowingOverviewSections.UPCOMING in keys
        val loadRecentVideos = shouldLoadRecentVideos && reloadRecentVideos
        val loadUpcomingStreams = shouldLoadUpcomingStreams && reloadUpcomingStreams

        if (!shouldLoadRecentVideos) {
            _recentVideosLoading.value = false
        } else if (loadRecentVideos) {
            _recentVideosLoading.value = true
        }
        if (!shouldLoadUpcomingStreams) {
            _upcomingStreamsLoading.value = false
        } else if (loadUpcomingStreams) {
            _upcomingStreamsLoading.value = true
        }
        if (!loadRecentVideos && !loadUpcomingStreams) {
            if (!shouldLoadRecentVideos && !shouldLoadUpcomingStreams) {
                overviewContentGeneration++
                overviewContentJob?.cancel()
                overviewContentJob = null
            }
            return
        }

        val generation = ++overviewContentGeneration
        overviewContentJob?.cancel()
        val requestAccountId = accountId.value

        overviewContentJob = viewModelScope.launch {
            try {
                val needsSnapshot = (loadRecentVideos && !_recentVideosResolved.value) ||
                    (loadUpcomingStreams && (!_upcomingStreamsResolved.value || !force))
                val cachedOverview = if (needsSnapshot) tryNetworkRequest {
                    metadataCache.readFollowingOverview(requestAccountId)
                } else null
                if (isCurrentOverviewRequest(generation, requestAccountId)) {
                    cachedOverview?.let { cache ->
                        if (loadRecentVideos && !_recentVideosResolved.value) {
                            recentFollowedVideos.value = cache.recentVideos
                            _recentVideosResolved.value = true
                        }
                        if (loadUpcomingStreams && !_upcomingStreamsResolved.value) {
                            _upcomingStreams.value = cache.upcomingStreams
                            _upcomingStreamsResolved.value = true
                        }
                    }
                }
                coroutineScope {
                    val followedChannels = if (loadUpcomingStreams) {
                        async(Dispatchers.IO) { inputs.channels.get() }
                    } else null
                    // Both shelves can finish independently, but their per-channel
                    // requests still share the same six network slots.
                    val requests = inputs.requests
                    val recentVideos = if (loadRecentVideos) async {
                        val videos = withContext(Dispatchers.IO) {
                            inputs.videos.get()?.take(RECENT_VOD_LIMIT)
                        }
                        if (isCurrentOverviewRequest(generation, requestAccountId)) {
                            if (videos != null) recentFollowedVideos.value = videos
                            _recentVideosResolved.value = true
                            _recentVideosLoading.value = false
                        }
                        videos
                    } else null
                    val channels = followedChannels?.await()
                    val channelIds = channels?.mapTo(mutableSetOf(), FollowedChannel::id).orEmpty()
                    val now = System.currentTimeMillis()
                    val validatedAt = if (force || channels == null) null else {
                        cachedOverview?.validScheduleTimestamp(channelIds, now, UPCOMING_STREAMS_TTL_MS)
                    }
                    val loadedUpcomingStreams = when {
                        channels == null -> null
                        validatedAt != null -> {
                            if (isCurrentOverviewRequest(generation, requestAccountId)) {
                                lastUpcomingStreamsRefreshAt = validatedAt
                            }
                            null
                        }
                        else -> withContext(Dispatchers.IO) {
                            loadUpcomingStreams(channels, _upcomingStreams.value, UpcomingRequests(requests, recentVideos))
                        }
                    }
                    if (loadUpcomingStreams && isCurrentOverviewRequest(generation, requestAccountId)) {
                        if (loadedUpcomingStreams != null) _upcomingStreams.value = loadedUpcomingStreams.streams
                        _upcomingStreamsResolved.value = true
                        _upcomingStreamsLoading.value = false
                    }
                    val loadedRecentVideos = recentVideos?.await()
                    if (isCurrentOverviewRequest(generation, requestAccountId)) {
                        if (loadedRecentVideos != null || loadedUpcomingStreams != null) {
                            tryNetworkRequest {
                                metadataCache.writeFollowingOverview(
                                    userId = requestAccountId,
                                    snapshot = FollowingOverviewCacheSnapshot(
                                        recentVideos = recentFollowedVideos.value,
                                        upcomingStreams = _upcomingStreams.value,
                                        scheduleChannelIds = channelIds,
                                        schedulesValidatedAt = now.takeIf { loadedUpcomingStreams?.complete == true },
                                    ),
                                    replaceRecentVideos = loadedRecentVideos != null,
                                    replaceUpcomingStreams = loadedUpcomingStreams != null,
                                )
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } finally {
                if (isCurrentOverviewRequest(generation, requestAccountId)) {
                    _recentVideosLoading.value = false
                    _upcomingStreamsLoading.value = false
                    if (loadRecentVideos) _recentVideosResolved.value = true
                    if (loadUpcomingStreams) _upcomingStreamsResolved.value = true
                }
            }
        }
    }

    private fun refreshChannelVods(inputs: RefreshInputs) {
        val keys = _overviewSectionKeys.value
        val showRecentlyOffline = FollowingOverviewSections.RECENTLY_OFFLINE in keys
        val showExpectedSoon = FollowingOverviewSections.EXPECTED_SOON in keys
        val generation = ++channelVodsGeneration
        channelVodsJob?.cancel()
        val requestAccountId = accountId.value
        val offlineWindowMs = readRecentlyOfflineWindowMs()
        lastOfflineWindowMs = offlineWindowMs
        _channelVodsLoading.value = true
        channelVodsJob = viewModelScope.launch {
            try {
                val (channels, vods) = withContext(Dispatchers.IO) {
                    val channels = if (showExpectedSoon) inputs.channels.get() else null
                    channels to inputs.videos.get()
                }
                if (vods == null) return@launch
                val nowMs = System.currentTimeMillis()
                val liveChannelIds = allLiveChannelIds()
                val recentlyOffline = if (showRecentlyOffline) {
                    recentlyOfflineVideos(vods, liveChannelIds, nowMs, offlineWindowMs, RECENTLY_OFFLINE_LIMIT)
                } else null
                val expectedStreams = if (showExpectedSoon) {
                    channelStreamStartsRepository.recordStartTimes(vods.mapNotNull { video ->
                        val channelId = video.channelId ?: return@mapNotNull null
                        val startedAt = video.createdAt?.let(Instant::parseOrNull)?.toEpochMilliseconds()
                            ?: return@mapNotNull null
                        channelId to startedAt
                    })
                    // Without the followed list the previous predictions stay in place.
                    channels?.let {
                        val followedChannelIds = it.mapTo(hashSetOf()) { channel -> channel.id }
                        val starts = channelStreamStartsRepository
                            .startsSince(nowMs - EXPECTED_LOOKBACK_MS)
                            .filter { start -> start.channelId in followedChannelIds }
                        val channelsById = it.associateBy { channel -> channel.id }
                        predictExpectedStarts(starts, liveChannelIds, nowMs, EXPECTED_HORIZON_MS, ZoneId.systemDefault())
                            .mapNotNull { expected ->
                                val channel = channelsById[expected.channelId] ?: return@mapNotNull null
                                UpcomingStream(
                                    id = "expected:${channel.id}",
                                    channelId = channel.id,
                                    channelLogin = channel.login,
                                    channelName = channel.name,
                                    channelImageURL = channel.imageURL,
                                    title = null,
                                    gameName = null,
                                    startTimeMillis = expected.expectedAtMs,
                                    endTimeMillis = null,
                                    isRecurring = false,
                                    isPredicted = true,
                                )
                            }
                    }
                } else null
                if (isCurrentChannelVodsRequest(generation, requestAccountId)) {
                    recentlyOffline?.let { _recentlyOfflineVideos.value = it }
                    expectedStreams?.let { _expectedStreams.value = it }
                }
            } catch (e: CancellationException) {
                throw e
            } finally {
                // A failed fetch keeps the last published shelves and still resolves the loading state.
                if (isCurrentChannelVodsRequest(generation, requestAccountId)) {
                    _channelVodsLoading.value = false
                    _channelVodsResolved.value = true
                }
            }
        }
    }

    private fun cancelChannelVods() {
        channelVodsGeneration++
        channelVodsJob?.cancel()
        channelVodsJob = null
        _recentlyOfflineVideos.value = emptyList()
        _expectedStreams.value = emptyList()
        _channelVodsLoading.value = false
        _channelVodsResolved.value = false
    }

    private fun isCurrentChannelVodsRequest(generation: Long, requestAccountId: String?): Boolean {
        return channelVodsGeneration == generation && accountId.value == requestAccountId
    }

    private fun readRecentlyOfflineWindowMs(): Long {
        val hours = applicationContext.prefs()
            .getString(C.UI_RECENTLY_OFFLINE_WINDOW_HOURS, null)
            ?.toLongOrNull()
            ?: DEFAULT_RECENTLY_OFFLINE_WINDOW_HOURS
        return hours * 3_600_000L
    }

    private fun cancelOverviewContent() {
        overviewContentGeneration++
        overviewContentJob?.cancel()
        overviewContentJob = null
        recentFollowedVideos.value = emptyList()
        _upcomingStreams.value = emptyList()
        _recentVideosLoading.value = false
        _upcomingStreamsLoading.value = false
        _recentVideosResolved.value = false
        _upcomingStreamsResolved.value = false
    }

    private fun isCurrentOverviewRequest(generation: Long, requestAccountId: String?): Boolean {
        return overviewContentGeneration == generation && accountId.value == requestAccountId
    }

    private suspend fun loadRecentFollowedVideos(
        limit: Int,
        requests: Semaphore,
        followedChannelsLoader: suspend () -> List<FollowedChannel>?,
    ): List<Video>? {
        val networkLibrary = applicationContext.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP)
        val gqlHeaders = TwitchApiHelper.getGQLHeaders(applicationContext, true)
        val localChannels = loadLocalChannels()
        if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
            tryNetworkRequest {
                val response = graphQLRepository.loadQueryUserFollowedVideos(
                    networkLibrary = networkLibrary,
                    headers = gqlHeaders,
                    sort = VideoSort.TIME,
                    type = listOf(BroadcastType.ARCHIVE),
                    first = limit,
                    after = null,
                )
                response.data?.user?.followedVideos?.edges
                    ?.mapNotNull { edge -> edge?.node?.let(::toVideo) }
                    ?: throw IllegalStateException("Missing followed video data")
            }?.let { remoteVideos ->
                return mergeRecentVideosWithSupplement(
                    remoteVideos,
                    loadLocalFollowedVideos(remoteVideos, localChannels, networkLibrary, requests),
                    limit,
                ) ?: return null
            }

            tryNetworkRequest {
                val response = graphQLRepository.loadFollowedVideos(
                    networkLibrary = networkLibrary,
                    headers = gqlHeaders,
                    limit = limit,
                    cursor = null,
                )
                response.data?.currentUser?.followedVideos?.edges
                    ?.map { item -> toVideo(item.node) }
                    ?: throw IllegalStateException("Missing followed video data")
            }?.let { remoteVideos ->
                return mergeRecentVideosWithSupplement(
                    remoteVideos,
                    loadLocalFollowedVideos(remoteVideos, localChannels, networkLibrary, requests),
                    limit,
                ) ?: return null
            }
        }

        val channels = followedChannelsLoader() ?: return null
        val helixHeaders = TwitchApiHelper.getHelixHeaders(applicationContext)
        val videos = loadHelixVideos(
            requestSemaphore = requests,
            channels = channels.take(RECENT_VOD_CHANNEL_LIMIT),
            networkLibrary = networkLibrary,
            headers = helixHeaders,
        ) ?: return null
        return mergeRecentVideos(emptyList(), videos, limit)
    }

    private suspend fun loadLocalFollowedVideos(
        remoteVideos: List<Video>,
        localChannels: List<FollowedChannel>,
        networkLibrary: String?,
        requests: Semaphore,
    ): List<Video>? {
        val remoteChannelIds = remoteVideos.mapNotNull { it.channelId }.toSet()
        return loadHelixVideos(
            requestSemaphore = requests,
            channels = localChannels.filterNot { it.id in remoteChannelIds },
            networkLibrary = networkLibrary,
            headers = TwitchApiHelper.getHelixHeaders(applicationContext),
        )
    }

    private suspend fun loadHelixVideos(
        requestSemaphore: Semaphore,
        channels: List<FollowedChannel>,
        networkLibrary: String?,
        headers: Map<String, String>,
    ): List<Video>? = coroutineScope {
        if (channels.isEmpty()) return@coroutineScope emptyList()
        val results = channels.map { channel ->
            async {
                requestSemaphore.withPermit {
                    loadChannelItems(
                        request = {
                            helixRepository.getVideos(
                                networkLibrary = networkLibrary,
                                headers = headers,
                                channelId = channel.id,
                                broadcastType = "archive",
                                sort = "time",
                                limit = RECENT_VODS_PER_CHANNEL,
                            ).data.mapNotNull { item ->
                                item.id?.let { id ->
                                    Video(
                                        id = id,
                                        channelId = item.channelId ?: channel.id,
                                        channelLogin = item.channelLogin ?: channel.login,
                                        channelName = item.channelName ?: channel.name,
                                        channelImageURL = channel.imageURL,
                                        title = item.title,
                                        thumbnailURL = item.thumbnailURL,
                                        createdAt = item.createdAt,
                                        viewCount = item.viewCount,
                                        durationSeconds = item.duration?.let(TwitchApiHelper::getDuration),
                                    )
                                }
                            }
                        },
                    )
                }
            }
        }.awaitAll()
        combineChannelItems(results)
    }

    private data class ScheduleResult(val streams: List<UpcomingStream>, val complete: Boolean)

    private suspend fun loadUpcomingStreams(
        channels: List<FollowedChannel>,
        cachedStreams: List<UpcomingStream>,
        requestSemaphore: UpcomingRequests,
    ): ScheduleResult? {
        val networkLibrary = applicationContext.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP)
        val gqlHeaders = TwitchApiHelper.getGQLHeaders(applicationContext, true)
        val helixHeaders = TwitchApiHelper.getHelixHeaders(applicationContext)
        val nowMs = Clock.System.now().toEpochMilliseconds()
        return coroutineScope {
            if (channels.isEmpty()) return@coroutineScope ScheduleResult(emptyList(), complete = true)
            val results = channels.map { channel ->
                async {
                    requestSemaphore.withPermit {
                        loadChannelItems(
                            request = {
                                loadUpcomingChannel(
                                    channel = channel,
                                    networkLibrary = networkLibrary,
                                    gqlHeaders = gqlHeaders,
                                    helixHeaders = helixHeaders,
                                    nowMs = nowMs,
                                )
                            },
                            notFoundItems = emptyList(),
                        )
                    }
                }
            }.awaitAll()
            mergeUpcomingStreams(
                channelIds = channels.map(FollowedChannel::id),
                results = results,
                cachedStreams = cachedStreams,
                nowMs = nowMs,
            )
                ?.let { streams ->
                    ScheduleResult(
                        streams.take(UPCOMING_STREAM_LIMIT),
                        complete = results.none { it is ChannelItemsResult.Failure },
                    )
                }
        }
    }

    private suspend fun loadUpcomingChannel(
        channel: FollowedChannel,
        networkLibrary: String?,
        gqlHeaders: Map<String, String>,
        helixHeaders: Map<String, String>,
        nowMs: Long,
    ): List<UpcomingStream> {
        channel.login?.takeIf(String::isNotBlank)?.let { login ->
            try {
                val response = graphQLRepository.loadStreamSchedule(
                    networkLibrary = networkLibrary,
                    headers = gqlHeaders,
                    login = login,
                )
                val scheduleUser = response.data?.user
                    ?: throw IllegalStateException("Missing schedule user")
                val scheduleChannel = scheduleUser.channel
                    ?: throw IllegalStateException("Missing schedule channel")
                val segment = selectUpcomingScheduleSegment(scheduleChannel.schedule, nowMs)
                    ?: return emptyList()
                val startTime = segment.startAt?.let(Instant::parseOrNull)
                    ?.toEpochMilliseconds()
                    ?.takeIf { it > nowMs }
                    ?: return emptyList()
                return listOf(
                    UpcomingStream(
                        id = "${channel.id}:${segment.id ?: startTime}",
                        channelId = scheduleChannel.id ?: channel.id,
                        channelLogin = channel.login,
                        channelName = channel.name,
                        channelImageURL = channel.imageURL,
                        previewImageURL = scheduleUser.bannerImageURL,
                        title = segment.title,
                        gameName = segment.categories?.firstOrNull()?.name,
                        startTimeMillis = startTime,
                        endTimeMillis = segment.endAt?.let(Instant::parseOrNull)?.toEpochMilliseconds(),
                        isRecurring = (segment.repeatEndsAfterCount ?: 1) > 1,
                    ),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Fall back to Helix when Twitch changes or rejects the website query.
            }
        }

        val schedule = helixRepository.getStreamSchedule(
            networkLibrary = networkLibrary,
            headers = helixHeaders,
            broadcasterId = channel.id,
            limit = UPCOMING_SEGMENTS_PER_CHANNEL,
        ).data ?: throw IllegalStateException("Missing schedule data")
        return schedule.segments.mapNotNull { segment ->
            if (!segment.canceledUntil.isNullOrBlank()) return@mapNotNull null
            val startTime = segment.startTime?.let(Instant::parseOrNull)
                ?.toEpochMilliseconds()
                ?.takeIf { it > nowMs }
                ?: return@mapNotNull null
            UpcomingStream(
                id = "${channel.id}:${segment.id ?: startTime}",
                channelId = schedule.broadcasterId ?: channel.id,
                channelLogin = schedule.broadcasterLogin ?: channel.login,
                channelName = schedule.broadcasterName ?: channel.name,
                channelImageURL = channel.imageURL,
                title = segment.title,
                gameName = segment.category?.name,
                startTimeMillis = startTime,
                endTimeMillis = segment.endTime?.let(Instant::parseOrNull)?.toEpochMilliseconds(),
                isRecurring = segment.isRecurring,
            )
        }
    }

    private suspend fun loadFollowedChannels(): List<FollowedChannel>? {
        val networkLibrary = applicationContext.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP)
        val hasAuthenticatedRemoteIdentity = !accountId.value.isNullOrBlank() ||
                !applicationContext.tokenPrefs().getString(C.GQL_TOKEN_WEB, null).isNullOrBlank()
        val remoteFollowLookupAttempted = hasAuthenticatedRemoteIdentity
        val gqlHeaders = TwitchApiHelper.getGQLHeaders(applicationContext, true)
        if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
            tryNetworkRequest {
                val response = graphQLRepository.loadQueryUserFollowedUsers(
                    networkLibrary = networkLibrary,
                    headers = gqlHeaders,
                    first = FOLLOWED_CHANNEL_LIMIT,
                    after = null,
                )
                response.data?.user?.follows?.edges
                    ?.mapNotNull { edge -> edge?.node?.let { node ->
                        node.id?.let { id -> FollowedChannel(id, node.login, node.displayName, node.profileImageURL) }
                    } }
                    ?: throw IllegalStateException("Missing followed channel data")
            }?.let { return mergeLocalChannels(it) }

            tryNetworkRequest {
                val response = graphQLRepository.loadFollowedChannels(
                    networkLibrary = networkLibrary,
                    headers = gqlHeaders,
                    limit = FOLLOWED_CHANNEL_LIMIT,
                    cursor = null,
                )
                response.data?.user?.follows?.edges
                    ?.mapNotNull { edge -> edge.node.let { node ->
                        node.id?.let { id -> FollowedChannel(id, node.login, node.displayName, node.profileImageURL) }
                    } }
                    ?: throw IllegalStateException("Missing followed channel data")
            }?.let { return mergeLocalChannels(it) }
        }

        val helixHeaders = TwitchApiHelper.getHelixHeaders(applicationContext)
        if (!accountId.value.isNullOrBlank() && !helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
            tryNetworkRequest {
                val follows = helixRepository.getUserFollows(
                    networkLibrary = networkLibrary,
                    headers = helixHeaders,
                    userId = accountId.value,
                    limit = FOLLOWED_CHANNEL_LIMIT,
                ).data
                val profiles = follows.mapNotNull { it.id }
                    .chunked(100)
                    .flatMap { ids -> helixRepository.getUsers(networkLibrary, helixHeaders, ids = ids).data }
                    .associateBy { it.id }
                follows.mapNotNull { follow ->
                    follow.id?.let { id ->
                        FollowedChannel(
                            id = id,
                            login = follow.login,
                            name = follow.displayName,
                            imageURL = profiles[id]?.profileImageURL,
                        )
                    }
                }
            }?.let { return mergeLocalChannels(it) }
        }

        return fallbackToLocalChannels(remoteFollowLookupAttempted, loadLocalChannels())
    }

    private suspend fun mergeLocalChannels(remote: List<FollowedChannel>): List<FollowedChannel> {
        return (remote + loadLocalChannels()).distinctBy { it.id }
    }

    private suspend fun loadLocalChannels(): List<FollowedChannel> {
        return localChannelFollowsRepository.getAll().mapNotNull { follow ->
            follow.userId?.let { id ->
                FollowedChannel(id, follow.userLogin, follow.userName, follow.channelLogo)
            }
        }
    }

    private fun toVideo(node: com.github.andreyasadchy.xtra.graphql.UserFollowedVideosQuery.Node): Video = Video(
        id = node.id,
        channelId = node.owner?.id,
        channelLogin = node.owner?.login,
        channelName = node.owner?.displayName,
        channelImageURL = node.owner?.profileImageURL,
        gameId = node.game?.id,
        gameSlug = node.game?.slug,
        gameName = node.game?.displayName,
        title = node.title,
        thumbnailURL = node.previewThumbnailURL,
        createdAt = node.createdAt?.toString(),
        viewCount = node.viewCount,
        durationSeconds = node.lengthSeconds,
        type = node.broadcastType?.toString(),
        animatedPreviewURL = node.animatedPreviewURL,
    )

    private fun toVideo(node: com.github.andreyasadchy.xtra.model.gql.followed.FollowedVideosResponse.Video): Video = Video(
        id = node.id,
        channelId = node.owner?.id,
        channelLogin = node.owner?.login,
        channelName = node.owner?.displayName,
        channelImageURL = node.owner?.profileImageURL,
        gameId = node.game?.id,
        gameSlug = node.game?.slug,
        gameName = node.game?.displayName,
        title = node.title,
        thumbnailURL = node.previewThumbnailURL,
        createdAt = node.publishedAt,
        viewCount = node.viewCount,
        durationSeconds = node.lengthSeconds,
        animatedPreviewURL = node.animatedPreviewURL,
    )

    private data class FollowedChannel(
        val id: String,
        val login: String?,
        val name: String?,
        val imageURL: String?,
    )

    fun refreshRecommendations() {
        syncCurrentAccount()
        val generation = ++recommendationsGeneration
        recommendationsJob?.cancel()
        val requestAccountId = accountId.value
        recommendationsJob = viewModelScope.launch {
            _recommendationsLoading.value = true
            try {
                val liveChannelIds = allLiveChannelIds()
                val result = recommendationsRepository.getLiveRecommendations(
                    RECOMMENDED_LIMIT, liveChannelIds, RecommendationMenu.OVERVIEW,
                    onBootstrap = if (_recommendationsResolved.value) null else { snapshot ->
                        if (isCurrentRecommendationRequest(generation, requestAccountId)) {
                            _recommendationSource.value = snapshot.source
                            _recommendationAuthMode.value = snapshot.authMode
                            _recommendedStreams.value = snapshot.streams
                        }
                    },
                )
                if (result.isFailure) {
                    if (isCurrentRecommendationRequest(generation, requestAccountId)) {
                        _recommendationsFailed.value = true
                    }
                    return@launch
                }
                fun publish(streams: List<Stream>) {
                    if (!isCurrentRecommendationRequest(generation, requestAccountId)) return
                    _recommendedStreams.value = streams
                    _recommendationSource.value = result.source
                    _recommendationAuthMode.value = result.authMode
                    _recommendationsFailed.value = false
                    _recommendationsLoading.value = false
                    _recommendationsResolved.value = true
                }
                val streams = result.streams.withHelixBroadcasterTypes(
                    networkLibrary = applicationContext.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                    headers = TwitchApiHelper.getHelixHeaders(applicationContext),
                    helixRepository = helixRepository,
                    onLookupPending = ::publish,
                )
                publish(streams)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (isCurrentRecommendationRequest(generation, requestAccountId)) {
                    _recommendationsFailed.value = true
                }
            } finally {
                if (isCurrentRecommendationRequest(generation, requestAccountId)) {
                    _recommendationsLoading.value = false
                    _recommendationsResolved.value = true
                }
            }
        }
    }

    private fun cancelRecommendations(clearData: Boolean) {
        recommendationsGeneration++
        recommendationsJob?.cancel()
        recommendationsJob = null
        _recommendationsLoading.value = false
        if (clearData) {
            _recommendedStreams.value = emptyList()
            _recommendationSource.value = RecommendationSource.UNAVAILABLE
            _recommendationAuthMode.value = RecommendationAuthMode.ANONYMOUS
            _recommendationsResolved.value = false
            _recommendationsFailed.value = false
        }
    }

    private fun isCurrentRecommendationRequest(generation: Long, requestAccountId: String?): Boolean {
        return recommendationsGeneration == generation && accountId.value == requestAccountId
    }

    private suspend fun <T> tryNetworkRequest(block: suspend () -> T): T? {
        return try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    fun currentFeedSpec(): StreamFeedSpec {
        syncCurrentAccount()
        return createSpec(accountId.value)
    }

    fun refreshCurrent(reason: RefreshReason, force: Boolean = false) {
        val spec = currentFeedSpec()
        viewModelScope.launch {
            tryNetworkRequest {
                if (force) refreshCoordinator.forceRefresh(spec, reason)
                else refreshCoordinator.maybeRefresh(spec, reason)
            }
        }
    }

    private fun readCurrentUserId(): String? = applicationContext.tokenPrefs().getString(C.USER_ID, null)

    private fun readStreamSort(): String = StreamsSortDialog.defaultSort(applicationContext)

    private fun readOverviewSectionKeys(): List<String> = FollowingOverviewSections.visibleKeys(
        applicationContext.prefs().getString(C.UI_FOLLOWING_OVERVIEW_SECTIONS, null),
    )

    private fun createSpec(userId: String?): StreamFeedSpec {
        return StreamFeedSpecs.followed(
            context = applicationContext,
            userId = userId,
            sort = streamSort.value,
            localChannelFollowsRepository = localChannelFollowsRepository,
            graphQLRepository = graphQLRepository,
            helixRepository = helixRepository,
        )
    }

    companion object {
        private const val RECOMMENDED_LIMIT = 12
        private const val CONTINUE_WATCHING_LIMIT = 20
        private const val RECENT_VOD_LIMIT = 20
        private const val RECENT_VOD_CHANNEL_LIMIT = 30
        private const val RECENT_VODS_PER_CHANNEL = 3
        private const val RECOMMENDATIONS_TTL_MS = 5 * 60_000L
        private const val RECOMMENDATIONS_RETRY_MS = 45_000L
        private const val RECENT_VIDEOS_TTL_MS = 5 * 60_000L
        private const val FOLLOWED_CHANNEL_LIMIT = 100
        private const val UPCOMING_SEGMENTS_PER_CHANNEL = 3
        private const val UPCOMING_STREAM_LIMIT = 20
        private const val UPCOMING_STREAMS_TTL_MS = 15 * 60_000L
        private const val RECENTLY_OFFLINE_LIMIT = 20
        private const val CHANNEL_VODS_LIMIT = 100
        private const val CHANNEL_VODS_TTL_MS = 10 * 60_000L
        private const val EXPECTED_LOOKBACK_MS = 28L * 24 * 60 * 60_000L
        private const val EXPECTED_HORIZON_MS = 12L * 60 * 60_000L
        private const val DEFAULT_RECENTLY_OFFLINE_WINDOW_HOURS = 24L

        val FollowingOverviewViewModelFactory = viewModelFactory {
            initializer {
                val application = (this[APPLICATION_KEY] as XtraApp)
                val xtraModule = application.xtraModule
                FollowingOverviewViewModel(
                    application.applicationContext,
                    xtraModule.localChannelFollowsRepository,
                    xtraModule.graphQLRepository,
                    xtraModule.helixRepository,
                    xtraModule.streamFeedCache,
                    xtraModule.streamFeedRefreshCoordinator,
                    xtraModule.metadataCache,
                    xtraModule.recommendationsRepository,
                    xtraModule.playerRepository,
                    xtraModule.channelStreamStartsRepository,
                )
            }
        }
    }
}
