package com.github.andreyasadchy.xtra.repository

import android.annotation.SuppressLint
import android.content.Context
import android.net.http.HttpEngine
import com.github.andreyasadchy.xtra.model.ui.Bookmark
import com.github.andreyasadchy.xtra.model.ui.User
import com.github.andreyasadchy.xtra.model.ui.Video
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.NetworkUtils
import com.github.andreyasadchy.xtra.util.NetworkUtils.executeAsync
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.prefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ExecutorService

class VideoBookmarks(
    private val context: Context,
    private val bookmarksRepository: BookmarksRepository,
    private val graphQLRepository: GraphQLRepository,
    private val helixRepository: HelixRepository,
    private val httpEngine: Lazy<HttpEngine?>,
    private val httpExecutor: Lazy<ExecutorService>,
    private val okHttpClient: Lazy<OkHttpClient>,
) {
    fun videoIds() = bookmarksRepository.videoIds()

    fun toggle(scope: CoroutineScope, video: Video) {
        val networkLibrary = context.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP)
        val gqlHeaders = TwitchApiHelper.getGQLHeaders(context)
        val helixHeaders = TwitchApiHelper.getHelixHeaders(context)
        scope.launch {
            val item = video.id?.let { bookmarksRepository.getByVideoId(it) }
            if (item != null) {
                bookmarksRepository.delete(item)
                return@launch
            }

            val downloadedThumbnail = downloadArtwork(scope, networkLibrary, "thumbnails", video.id, video.thumbnail)
            val downloadedLogo = downloadArtwork(scope, networkLibrary, "profile_pics", video.channelId, video.channelImage)
            val userTypes = video.channelId?.let {
                try {
                    val response = graphQLRepository.loadQueryUsersType(networkLibrary, gqlHeaders, listOf(it))
                    response.data!!.users?.firstOrNull()?.let {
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
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    if (!helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                        try {
                            helixRepository.getUsers(
                                networkLibrary = networkLibrary,
                                headers = helixHeaders,
                                ids = listOf(it)
                            ).data.firstOrNull()?.let {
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
            bookmarksRepository.save(
                Bookmark(
                    videoId = video.id,
                    userId = video.channelId,
                    userLogin = video.channelLogin,
                    userName = video.channelName,
                    userType = userTypes?.type,
                    userBroadcasterType = userTypes?.broadcasterType,
                    userLogo = downloadedLogo,
                    gameId = video.gameId,
                    gameSlug = video.gameSlug,
                    gameName = video.gameName,
                    title = video.title,
                    createdAt = video.createdAt,
                    thumbnail = downloadedThumbnail,
                    type = video.type,
                    duration = video.durationSeconds?.toString(),
                    animatedPreviewURL = video.animatedPreviewURL
                )
            )
        }
    }

    // Artwork is best effort. It belongs to the screen and does not delay the database write.
    private fun downloadArtwork(
        scope: CoroutineScope,
        networkLibrary: String?,
        folder: String,
        id: String?,
        url: String?,
    ): String? {
        if (id.isNullOrBlank() || url.isNullOrBlank()) return null
        val directory = File(context.filesDir, folder)
        directory.mkdir()
        val path = File(directory, id).path
        scope.launch(Dispatchers.IO) {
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
        return path
    }
}
