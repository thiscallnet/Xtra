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
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ExecutorService

class BookmarksViewModel(
    private val applicationContext: Context,
    private val graphQLRepository: GraphQLRepository,
    private val helixRepository: HelixRepository,
    private val bookmarksRepository: BookmarksRepository,
    private val channelSortRepository: ChannelSortRepository,
    playerRepository: PlayerRepository,
    private val httpEngine: Lazy<HttpEngine?>,
    private val httpExecutor: Lazy<ExecutorService>,
    private val okHttpClient: Lazy<OkHttpClient>,
) : ViewModel() {

    val positions = graphQLRepository.observeVideoPositions(playerRepository.loadVideoPositions())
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
                refreshBookmarkUsers(bookmarks, ignored, update = { bookmarksRepository.update(it) }) { ids ->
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

    fun updateVideo(filesDir: String, videoId: String?, networkLibrary: String?, gqlHeaders: Map<String, String>, helixHeaders: Map<String, String>) {
        viewModelScope.launch {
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
                            ).data.firstOrNull()?.let {
                                Video(
                                    id = it.id,
                                    channelId = it.channelId,
                                    channelLogin = it.channelLogin,
                                    channelName = it.channelName,
                                    title = it.title,
                                    thumbnailURL = it.thumbnailURL,
                                    createdAt = it.createdAt,
                                    viewCount = it.viewCount,
                                    durationSeconds = it.duration?.let { duration -> TwitchApiHelper.getDuration(duration) },
                                )
                            }
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            null
                        }
                    } else null
                }
                val bookmark = bookmarksRepository.getByVideoId(videoId)
                if (video != null && bookmark != null) {
                    val downloadedThumbnail = video.id.takeIf { !it.isNullOrBlank() }?.let { id ->
                        video.thumbnail.takeIf { !it.isNullOrBlank() }?.let { url ->
                            File(filesDir, "thumbnails").mkdir()
                            val path = filesDir + File.separator + "thumbnails" + File.separator + id
                            viewModelScope.launch(Dispatchers.IO) {
                                try {
                                    when {
                                        networkLibrary == C.HTTP_ENGINE && httpEngine.value != null -> @SuppressLint("NewApi") {
                                            val response = suspendCancellableCoroutine { continuation ->
                                                val timeout = NetworkUtils.HttpEngineTimeout()
                                                val request = httpEngine.value!!.newUrlRequestBuilder(
                                                    url,
                                                    httpExecutor.value,
                                                    NetworkUtils.ByteArrayUrlCallback(continuation, timeout)
                                                ).build()
                                                timeout.start(request, continuation)
                                                request.start()
                                                continuation.invokeOnCancellation {
                                                    request.cancel()
                                                    timeout.stop()
                                                }
                                            }
                                            if (response.info.httpStatusCode in 200..299) {
                                                FileOutputStream(path).use {
                                                    it.write(response.body)
                                                }
                                            }
                                        }
                                        else -> {
                                            okHttpClient.value.newCall(Request.Builder().url(url).build()).executeAsync().use { response ->
                                                if (response.isSuccessful) {
                                                    FileOutputStream(path).use { outputStream ->
                                                        response.body.byteStream().use { inputStream ->
                                                            inputStream.copyTo(outputStream)
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                } catch (e: Exception) {
                                    if (e is CancellationException) throw e

                                }
                            }
                            path
                        }
                    }
                    bookmarksRepository.update(
                        Bookmark(
                            videoId = bookmark.videoId,
                            userId = video.channelId ?: bookmark.userId,
                            userLogin = video.channelLogin ?: bookmark.userLogin,
                            userName = video.channelName ?: bookmark.userName,
                            userType = bookmark.userType,
                            userBroadcasterType = bookmark.userBroadcasterType,
                            userLogo = bookmark.userLogo,
                            gameId = video.gameId ?: bookmark.gameId,
                            gameSlug = video.gameSlug ?: bookmark.gameSlug,
                            gameName = video.gameName ?: bookmark.gameName,
                            title = video.title ?: bookmark.title,
                            createdAt = video.createdAt ?: bookmark.createdAt,
                            thumbnail = downloadedThumbnail,
                            type = video.type ?: bookmark.type,
                            duration = video.durationSeconds?.toString() ?: bookmark.duration,
                            animatedPreviewURL = video.animatedPreviewURL ?: bookmark.animatedPreviewURL
                        )
                    )
                }
            }
        }
    }

    fun updateVideos(filesDir: String, networkLibrary: String?, helixHeaders: Map<String, String>) {
        if (!updatedVideos) {
            viewModelScope.launch {
                val bookmarks = bookmarksRepository.getAll()
                val firstByVideo = bookmarks.firstByVideoId()
                bookmarks.mapNotNull { it.videoId }.chunked(100).forEach { ids ->
                    helixRepository.getVideos(
                        networkLibrary = networkLibrary,
                        headers = helixHeaders,
                        ids = ids,
                    ).data.map {
                        Video(
                            id = it.id,
                            channelId = it.channelId,
                            channelLogin = it.channelLogin,
                            channelName = it.channelName,
                            title = it.title,
                            thumbnailURL = it.thumbnailURL,
                            createdAt = it.createdAt,
                            viewCount = it.viewCount,
                            durationSeconds = it.duration?.let { duration -> TwitchApiHelper.getDuration(duration) },
                        )
                    }.forEach { video ->
                        video.id.takeIf { !it.isNullOrBlank() }?.let { id ->
                            firstByVideo[id]
                        }?.let { bookmark ->
                            if (bookmark.userId != video.channelId ||
                                bookmark.userLogin != video.channelLogin ||
                                bookmark.userName != video.channelName ||
                                bookmark.title != video.title ||
                                bookmark.createdAt != video.createdAt ||
                                bookmark.type != video.type ||
                                bookmark.duration != video.durationSeconds?.toString()
                            ) {
                                val downloadedThumbnail = video.thumbnail.takeIf { !it.isNullOrBlank() }?.let { url ->
                                    File(filesDir, "thumbnails").mkdir()
                                    val path = filesDir + File.separator + "thumbnails" + File.separator + video.id
                                    viewModelScope.launch(Dispatchers.IO) {
                                        try {
                                            when {
                                                networkLibrary == C.HTTP_ENGINE && httpEngine.value != null -> @SuppressLint("NewApi") {
                                                    val response = suspendCancellableCoroutine { continuation ->
                                                        val timeout = NetworkUtils.HttpEngineTimeout()
                                                        val request = httpEngine.value!!.newUrlRequestBuilder(
                                                            url,
                                                            httpExecutor.value,
                                                            NetworkUtils.ByteArrayUrlCallback(continuation, timeout)
                                                        ).build()
                                                        timeout.start(request, continuation)
                                                        request.start()
                                                        continuation.invokeOnCancellation {
                                                            request.cancel()
                                                            timeout.stop()
                                                        }
                                                    }
                                                    if (response.info.httpStatusCode in 200..299) {
                                                        FileOutputStream(path).use {
                                                            it.write(response.body)
                                                        }
                                                    }
                                                }
                                                else -> {
                                                    okHttpClient.value.newCall(Request.Builder().url(url).build()).executeAsync().use { response ->
                                                        if (response.isSuccessful) {
                                                            FileOutputStream(path).use { outputStream ->
                                                                response.body.byteStream().use { inputStream ->
                                                                    inputStream.copyTo(outputStream)
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        } catch (e: Exception) {
                                            if (e is CancellationException) throw e

                                        }
                                    }
                                    path
                                }
                                bookmarksRepository.update(
                                    Bookmark(
                                        videoId = bookmark.videoId,
                                        userId = video.channelId ?: bookmark.userId,
                                        userLogin = video.channelLogin ?: bookmark.userLogin,
                                        userName = video.channelName ?: bookmark.userName,
                                        userType = bookmark.userType,
                                        userBroadcasterType = bookmark.userBroadcasterType,
                                        userLogo = bookmark.userLogo,
                                        gameId = bookmark.gameId,
                                        gameSlug = bookmark.gameSlug,
                                        gameName = bookmark.gameName,
                                        title = video.title ?: bookmark.title,
                                        createdAt = video.createdAt ?: bookmark.createdAt,
                                        thumbnail = downloadedThumbnail,
                                        type = video.type ?: bookmark.type,
                                        duration = video.durationSeconds?.toString() ?: bookmark.duration,
                                        animatedPreviewURL = video.animatedPreviewURL ?: bookmark.animatedPreviewURL
                                    )
                                )
                            }
                        }
                    }
                }
                updatedVideos = true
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
    val first = HashMap<String, Bookmark>()
    for (bookmark in this) {
        bookmark.videoId?.let { first.getOrPut(it) { bookmark } }
    }
    return first
}
