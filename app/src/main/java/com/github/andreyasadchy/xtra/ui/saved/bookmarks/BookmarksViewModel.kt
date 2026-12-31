package com.github.andreyasadchy.xtra.ui.saved.bookmarks

import android.annotation.SuppressLint
import android.content.Context
import android.net.http.HttpEngine
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.db.metadata
import com.github.andreyasadchy.xtra.model.helix.video.Video as HelixVideo
import com.github.andreyasadchy.xtra.model.ui.Bookmark
import com.github.andreyasadchy.xtra.model.ui.BookmarkIgnoredUser
import com.github.andreyasadchy.xtra.model.ui.ChannelSort
import com.github.andreyasadchy.xtra.model.ui.User
import com.github.andreyasadchy.xtra.model.ui.Video
import com.github.andreyasadchy.xtra.repository.BookmarksRepository
import com.github.andreyasadchy.xtra.repository.ChannelSortRepository
import com.github.andreyasadchy.xtra.repository.GraphQLRepository
import com.github.andreyasadchy.xtra.repository.HelixRepository
import com.github.andreyasadchy.xtra.repository.PlayerRepository
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.NetworkUtils
import com.github.andreyasadchy.xtra.util.NetworkUtils.executeAsync
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.prefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.ExecutorService

class BookmarksViewModel(
    private val applicationContext: Context,
    private val graphQLRepository: GraphQLRepository,
    private val helixRepository: HelixRepository,
    private val bookmarksRepository: BookmarksRepository,
    private val channelSortRepository: ChannelSortRepository,
    private val playerRepository: PlayerRepository,
    private val httpEngine: Lazy<HttpEngine?>,
    private val httpExecutor: Lazy<ExecutorService>,
    private val okHttpClient: Lazy<OkHttpClient>,
) : ViewModel() {

    fun positions(ids: Flow<Set<Long>>) =
        graphQLRepository.observeVideoPositions(playerRepository.loadVideoPositions(ids))
    val ignoredUsers = bookmarksRepository.getIgnoredUsersFlow()
    private var updatedUsers = false
    private var updatedVideos = false

    init {
        viewModelScope.launch {
            graphQLRepository.refreshViewedVideoPositions(
                applicationContext.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                TwitchApiHelper.getGQLHeaders(applicationContext, includeToken = true),
            )
        }
    }

    val filter = MutableStateFlow<Filter?>(null)
    val sortText = MutableStateFlow<CharSequence?>(null)

    val sort: String
        get() = filter.value?.sort ?: BookmarksSortDialog.SORT_SAVED_AT
    val order: String
        get() = filter.value?.order ?: BookmarksSortDialog.ORDER_DESC

    @OptIn(ExperimentalCoroutinesApi::class)
    val flow = filter.flatMapLatest {
        bookmarksRepository.getAllFlow()
    }

    fun delete(bookmark: Bookmark) {
        viewModelScope.launch {
            bookmarksRepository.delete(bookmark)
        }
    }

    private var bulkDeleteJob: Job? = null
    private val _deleteFailed = MutableStateFlow(false)
    val deleteFailed = _deleteFailed.asStateFlow()
    fun acknowledgeDeleteFailure() { _deleteFailed.value = false }

    fun deleteSelected(ids: Set<String>) {
        if (bulkDeleteJob?.isActive == true) return
        bulkDeleteJob = viewModelScope.launch {
            var failed = false
            try {
                for (bookmark in bookmarksRepository.getAll().filter { it.id.toString() in ids }) {
                    try {
                        bookmarksRepository.delete(bookmark)
                    } catch (error: Exception) {
                        if (error is CancellationException) throw error
                        failed = true
                    }
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                failed = true
            }
            if (failed) _deleteFailed.value = true
        }
    }

    fun vodIgnoreUser(userId: String) {
        viewModelScope.launch {
            if (bookmarksRepository.getIgnoredUser(userId) != null) {
                bookmarksRepository.deleteIgnoredUser(BookmarkIgnoredUser(userId))
            } else {
                bookmarksRepository.saveIgnoredUser(BookmarkIgnoredUser(userId))
            }
        }
    }

    fun updateUsers(networkLibrary: String?, gqlHeaders: Map<String, String>, helixHeaders: Map<String, String>) {
        if (!updatedUsers) {
            viewModelScope.launch {
                val bookmarks = bookmarksRepository.getAll()
                val ignored = bookmarksRepository.getIgnoredUsers()
                refreshBookmarkUsers(bookmarks, ignored, update = bookmarksRepository::updateRoles) { ids ->
                    try {
                        val response = graphQLRepository.loadQueryUsersType(networkLibrary, gqlHeaders, ids)
                        response.data!!.users?.mapNotNull {
                            if (it != null) {
                                User(
                                    id = it.id,
                                    broadcasterType = when {
                                        it.roles?.isPartner == true -> "partner"
                                        it.roles?.isAffiliate == true -> "affiliate"
                                        else -> null
                                    },
                                    type = when {
                                        it.roles?.isStaff == true -> "staff"
                                        else -> null
                                    },
                                )
                            } else null
                        }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        if (!helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                            try {
                                helixRepository.getUsers(
                                    networkLibrary = networkLibrary,
                                    headers = helixHeaders,
                                    ids = ids,
                                ).data.map {
                                    User(
                                        id = it.id,
                                        login = it.login,
                                        name = it.displayName,
                                        profileImageURL = it.profileImageURL,
                                        type = it.type,
                                        broadcasterType = it.broadcasterType,
                                        createdAt = it.createdAt,
                                    )
                                }
                            } catch (e: Exception) {
                                if (e is CancellationException) throw e
                                null
                            }
                        } else null
                    }
                }
                updatedUsers = true
            }
        }
    }

    fun updateVideo(bookmark: Bookmark, networkLibrary: String?, gqlHeaders: Map<String, String>, helixHeaders: Map<String, String>) {
        viewModelScope.launch {
            val videoId = bookmark.videoId
            if (!videoId.isNullOrBlank()) {
                val video = try {
                    val response = graphQLRepository.loadQueryVideo(networkLibrary, gqlHeaders, videoId)
                    response.data!!.let { item ->
                        item.video?.let {
                            Video(
                                id = videoId,
                                channelId = it.owner?.id,
                                channelLogin = it.owner?.login,
                                channelName = it.owner?.displayName,
                                channelImageURL = it.owner?.profileImageURL,
                                title = it.title,
                                thumbnailURL = it.previewThumbnailURL,
                                createdAt = it.createdAt?.toString(),
                                durationSeconds = it.lengthSeconds,
                                type = it.broadcastType?.toString(),
                                animatedPreviewURL = it.animatedPreviewURL,
                            )
                        }
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    if (!helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                        try {
                            helixRepository.getVideos(
                                networkLibrary = networkLibrary,
                                headers = helixHeaders,
                                ids = listOf(videoId),
                            ).data.firstOrNull()?.asBookmarkVideo()
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            null
                        }
                    } else null
                }
                if (video != null) {
                    bookmarksRepository.refreshVideo(bookmark, video, manual = true) { url, output -> fetchThumbnail(networkLibrary, url, output) }
                }
            }
        }
    }

    private var videoRefreshJob: Job? = null

    fun updateVideos(networkLibrary: String?, helixHeaders: Map<String, String>) {
        if (updatedVideos || videoRefreshJob?.isActive == true) return
        videoRefreshJob = viewModelScope.launch {
            updatedVideos = bookmarksRepository.refreshVideos(
                load = { ids -> helixRepository.getVideos(networkLibrary = networkLibrary, headers = helixHeaders, ids = ids).data },
                fetch = { url, output -> fetchThumbnail(networkLibrary, url, output) },
            )
        }
    }

    @SuppressLint("NewApi")
    private suspend fun fetchThumbnail(networkLibrary: String?, url: String, output: OutputStream) {
        val engine = if (networkLibrary == C.HTTP_ENGINE) httpEngine.value else null
        if (engine == null) {
            okHttpClient.value.newCall(Request.Builder().url(url).build()).executeAsync().use { response ->
                if (response.code != 200) throw IOException("Thumbnail request failed")
                val bytes = NetworkUtils.copyToLimited(response.body.byteStream(), output, MAX_THUMBNAIL_BYTES)
                val length = response.body.contentLength()
                if (length >= 0 && bytes != length) throw IOException("Incomplete thumbnail")
            }
            return
        }
        suspendCancellableCoroutine<NetworkUtils.HttpEngineStreamResponse> { continuation ->
            val timeout = NetworkUtils.HttpEngineStreamTimeout()
            val request = engine.newUrlRequestBuilder(
                url, httpExecutor.value,
                NetworkUtils.OutputStreamUrlCallback(continuation, timeout, output, maxBytes = MAX_THUMBNAIL_BYTES,
                    validateStatus = { if (it != 200) throw IOException("Thumbnail request failed") }),
            ).build()
            timeout.start(request, continuation)
            request.start()
            continuation.invokeOnCancellation {
                request.cancel()
                timeout.stop()
            }
        }
    }

    suspend fun getChannelSort(id: String): ChannelSort? {
        return channelSortRepository.getById(id)
    }

    suspend fun saveChannelSort(item: ChannelSort) {
        channelSortRepository.save(item)
    }

    fun setFilter(sort: String?, order: String?) {
        filter.value = Filter(sort, order)
    }

    class Filter(
        val sort: String?,
        val order: String?,
    )

    companion object {
        private const val MAX_THUMBNAIL_BYTES = 64L * 1024 * 1024

        val BookmarksViewModelFactory = viewModelFactory {
            initializer {
                val application = (this[APPLICATION_KEY] as XtraApp)
                val xtraModule = application.xtraModule
                BookmarksViewModel(application.applicationContext, xtraModule.graphQLRepository, xtraModule.helixRepository, xtraModule.bookmarksRepository, xtraModule.channelSortRepository, xtraModule.playerRepository, xtraModule.httpEngine, xtraModule.httpExecutor, xtraModule.okHttpClient)
            }
        }
    }
}

internal suspend fun refreshBookmarkUsers(
    bookmarks: List<Bookmark>,
    ignored: List<BookmarkIgnoredUser>,
    update: suspend (Bookmark) -> Unit,
    load: suspend (List<String>) -> List<User>?,
) {
    val ignoredIds = ignored.mapTo(HashSet()) { it.userId }
    val byUser = bookmarks.groupBy { it.userId }
    // Requests retain duplicates and order. Ignored IDs only filter requests, never responses.
    bookmarks.mapNotNull { it.userId?.takeUnless(ignoredIds::contains) }.chunked(100).forEach { ids ->
        load(ids)?.forEach { user ->
            user.id?.let { byUser[it] }?.forEach { bookmark ->
                if (user.type != bookmark.userType || user.broadcasterType != bookmark.userBroadcasterType) {
                    update(bookmark.apply {
                        userType = user.type
                        userBroadcasterType = user.broadcasterType
                    })
                }
            }
        }
    }
}

internal fun List<Bookmark>.firstByVideoId(): Map<String, Bookmark> {
    val first = linkedMapOf<String, Bookmark>()
    for (bookmark in this) {
        bookmark.videoId?.let { first.getOrPut(it) { bookmark } }
    }
    return first
}

internal suspend fun BookmarksRepository.refreshVideos(
    load: suspend (List<String>) -> List<HelixVideo>,
    fetch: suspend (String, OutputStream) -> Unit,
): Boolean {
    val first = getAll().firstByVideoId()
    for (ids in first.keys.filter { it.isNotBlank() }.chunked(100)) {
        val videos = try {
            load(ids)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            return false
        }
        coroutineScope {
            val transfers = Semaphore(3)
            for (response in videos) {
                val bookmark = first[response.id] ?: continue
                launch(Dispatchers.IO) {
                    transfers.withPermit { refreshVideo(bookmark, response.asBookmarkVideo(), manual = false, fetch) }
                }
            }
        }
    }
    return true
}

private fun HelixVideo.asBookmarkVideo() = Video(
    id = id,
    channelId = channelId,
    channelLogin = channelLogin,
    channelName = channelName,
    title = title,
    thumbnailURL = thumbnailURL,
    createdAt = createdAt,
    durationSeconds = duration?.takeIf { it.isNotBlank() }?.let(TwitchApiHelper::getDuration),
)

internal suspend fun BookmarksRepository.refreshVideo(
    bookmark: Bookmark,
    video: Video,
    manual: Boolean,
    fetch: suspend (String, OutputStream) -> Unit,
): Boolean {
    if (video.id.isNullOrBlank() || video.id != bookmark.videoId) return false
    val current = bookmark.metadata()
    val next = current.copy(
        userId = video.channelId ?: current.userId,
        userLogin = video.channelLogin ?: current.userLogin,
        userName = video.channelName ?: current.userName,
        title = video.title ?: current.title,
        createdAt = video.createdAt ?: current.createdAt,
        type = video.type ?: current.type,
        duration = video.durationSeconds?.toString() ?: current.duration,
        animatedPreviewURL = video.animatedPreviewURL ?: current.animatedPreviewURL,
    )
    // A missing URL maps to a processing placeholder in Video.thumbnail.
    val url = video.thumbnail?.takeUnless {
        video.thumbnailURL.isNullOrBlank() || it.startsWith("https://vod-secure.twitch.tv/_404/")
    }
    if (url == null) return refresh(current, next, manual, null)
    return refresh(current, next, manual) { output -> fetch(url, output) }
}
