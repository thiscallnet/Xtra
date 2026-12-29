package com.github.andreyasadchy.xtra.ui.following.streams

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.paging.PagingConfig
import androidx.paging.cachedIn
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.repository.GraphQLRepository
import com.github.andreyasadchy.xtra.repository.HelixRepository
import com.github.andreyasadchy.xtra.repository.LocalChannelFollowsRepository
import com.github.andreyasadchy.xtra.repository.streamfeed.StreamFeedCache
import com.github.andreyasadchy.xtra.repository.streamfeed.RefreshReason
import com.github.andreyasadchy.xtra.repository.streamfeed.StreamFeedPager
import com.github.andreyasadchy.xtra.repository.streamfeed.StreamFeedRefreshCoordinator
import com.github.andreyasadchy.xtra.repository.streamfeed.StreamFeedSpec
import com.github.andreyasadchy.xtra.repository.streamfeed.StreamFeedSpecs
import com.github.andreyasadchy.xtra.ui.common.StreamsSortDialog
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import com.github.andreyasadchy.xtra.util.tokenPrefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class)
class FollowedStreamsViewModel(
    applicationContext: Context,
    private val localChannelFollowsRepository: LocalChannelFollowsRepository,
    private val graphQLRepository: GraphQLRepository,
    private val helixRepository: HelixRepository,
    private val streamFeedCache: StreamFeedCache,
    private val streamFeedPager: StreamFeedPager,
    val refreshCoordinator: StreamFeedRefreshCoordinator,
) : ViewModel() {

    private val applicationContext = applicationContext
    private val selection = MutableStateFlow(FollowedSelection(readCurrentUserId(), readStreamSort()))
    private var cachedFeedSpec = createSpec(selection.value.accountId, selection.value.sort)
    private val accountPagerGeneration = FollowedAccountPagerGeneration()
    private var appendJob: Job? = null
    private val pagingConfig = if (applicationContext.prefs().getString(C.COMPACT_STREAMS, "disabled") != "disabled") {
        PagingConfig(pageSize = 30, prefetchDistance = 10, initialLoadSize = 30)
    } else {
        PagingConfig(pageSize = 30, prefetchDistance = 3, initialLoadSize = 30)
    }

    val sort: String
        get() = selection.value.sort

    val sortText = selection.map { applicationContext.getText(StreamsSortDialog.labelRes(it.sort)) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, applicationContext.getText(StreamsSortDialog.labelRes(sort)))

    fun setSort(sort: String) {
        updateSelection(selection.value.applySort(sort, readStreamSort()))
    }

    private val feed = selection.map { it.accountId to it.sort }.distinctUntilChanged()

    internal val flow = feed.flatMapLatest { (userId, sort) ->
        val key = createSpec(userId, sort).key
        flow {
            if (accountPagerGeneration.switchTo(userId)) {
                emit(FollowedSnapshot(emptyList(), FollowedStatus.LOADING))
            }
            val localOnly = userId.isNullOrBlank() && !TwitchApiHelper.hasLoginToken(applicationContext)
            val hasFollows = if (localOnly) localChannelFollowsRepository.observeHasFollows() else flowOf(true)
            emitAll(combine(
                streamFeedCache.activeItemsFlow(key, MAX_VISIBLE_STREAMS),
                streamFeedCache.observeState(key),
                refreshCoordinator.isRefreshing(key),
                hasFollows,
            ) { streams, state, refreshing, hasChannels ->
                FollowedSnapshot(streams, followedStatus(streams.isNotEmpty(), state, refreshing, hasChannels))
            })
        }
    }

    /** Used only by the multiview picker, not by the Following Live list. */
    val pagingFlow = feed.flatMapLatest { (userId, sort) ->
        streamFeedPager.flow(spec = createSpec(userId, sort), config = pagingConfig)
    }.cachedIn(viewModelScope)

    fun syncCurrentAccount() {
        updateSelection(selection.value.sync(readCurrentUserId(), readStreamSort()))
    }

    private fun updateSelection(next: FollowedSelection) {
        cachedFeedSpec = createSpec(next.accountId, next.sort)
        selection.value = next
    }

    /** Cached because RecyclerView may call this from its end-of-scroll callback. */
    fun currentFeedSpec(): StreamFeedSpec = cachedFeedSpec

    fun refreshCurrent(reason: RefreshReason, force: Boolean = false): Job {
        syncCurrentAccount()
        val spec = cachedFeedSpec
        return viewModelScope.launch {
            runCatching {
                if (force) refreshCoordinator.forceRefresh(spec, reason)
                else refreshCoordinator.maybeRefresh(spec, reason)
            }
        }
    }

    fun appendNextPage() {
        if (appendJob?.isActive == true) return
        val spec = currentFeedSpec()
        appendJob = viewModelScope.launch {
            try {
                refreshCoordinator.append(spec)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                // Keep the current snapshot visible; reaching the end again
                // can retry a transient pagination failure.
            } finally {
                appendJob = null
            }
        }
    }

    private fun readCurrentUserId(): String? = applicationContext.tokenPrefs().getString(C.USER_ID, null)

    private fun readStreamSort(): String = StreamsSortDialog.defaultSort(applicationContext)

    private fun createSpec(userId: String?, sort: String): StreamFeedSpec {
        return StreamFeedSpecs.followed(
            context = applicationContext,
            userId = userId,
            sort = sort,
            localChannelFollowsRepository = localChannelFollowsRepository,
            graphQLRepository = graphQLRepository,
            helixRepository = helixRepository,
        )
    }

    companion object {
        private const val MAX_VISIBLE_STREAMS = 600

        val FollowedStreamsViewModelFactory = viewModelFactory {
            initializer {
                val application = (this[APPLICATION_KEY] as XtraApp)
                val xtraModule = application.xtraModule
                FollowedStreamsViewModel(
                    application.applicationContext,
                    xtraModule.localChannelFollowsRepository,
                    xtraModule.graphQLRepository,
                    xtraModule.helixRepository,
                    xtraModule.streamFeedCache,
                    xtraModule.streamFeedPager,
                    xtraModule.streamFeedRefreshCoordinator,
                )
            }
        }
    }
}
