package com.github.andreyasadchy.xtra.repository.datasource

import kotlinx.coroutines.CancellationException

import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.github.andreyasadchy.xtra.graphql.type.ClipsPeriod
import com.github.andreyasadchy.xtra.model.ui.Clip
import com.github.andreyasadchy.xtra.repository.GraphQLRepository
import com.github.andreyasadchy.xtra.repository.HelixRepository
import com.github.andreyasadchy.xtra.util.C
import kotlin.math.max

class ChannelClipsDataSource(
    private val channelId: String?,
    private val channelLogin: String?,
    private val gqlQueryPeriod: ClipsPeriod?,
    private val gqlPeriod: String?,
    private val startedAt: String?,
    private val endedAt: String?,
    private val gqlHeaders: Map<String, String>,
    private val graphQLRepository: GraphQLRepository,
    private val helixHeaders: Map<String, String>,
    private val helixRepository: HelixRepository,
    private val networkLibrary: String?,
) : PagingSource<Int, Clip>() {
    private var api: String? = null
    private var offset: String? = null

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Clip> {
        return if (!offset.isNullOrBlank()) {
            try {
                loadFromApi(params)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                LoadResult.Error(e)
            }
        } else {
            try {
                api = C.GQL
                loadFromApi(params)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                try {
                    api = C.HELIX
                    loadFromApi(params)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    try {
                        api = C.GQL_PERSISTED_QUERY
                        loadFromApi(params)
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        LoadResult.Error(e)
                    }
                }
            }
        }
    }

    private suspend fun loadFromApi(params: LoadParams<Int>): LoadResult<Int, Clip> {
        return when (api) {
            C.GQL -> gqlQueryLoad(params)
            C.GQL_PERSISTED_QUERY -> gqlLoad(params)
            C.HELIX -> if (!helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) helixLoad(params) else throw Exception()
            else -> throw Exception()
        }
    }

    private suspend fun gqlQueryLoad(params: LoadParams<Int>): LoadResult<Int, Clip> {
        val response = graphQLRepository.loadQueryUserClips(networkLibrary, gqlHeaders, channelId, channelLogin.takeIf { channelId.isNullOrBlank() }, gqlQueryPeriod, params.loadSize, offset)
        val data = response.data!!.user!!
        val clips = data.clips!!
        val items = clips.edges!!
        val list = items.mapNotNull { item ->
            item?.node?.let {
                val offsetSeconds = it.videoOffsetSeconds
                val durationSeconds = it.durationSeconds
                Clip(
                    id = it.slug,
                    channelId = channelId,
                    channelLogin = data.login,
                    channelName = data.displayName,
                    channelImageURL = data.profileImageURL,
                    gameId = it.game?.id,
                    gameSlug = it.game?.slug,
                    gameName = it.game?.displayName,
                    title = it.title,
                    thumbnailURL = it.thumbnailURL,
                    createdAt = it.createdAt?.toString(),
                    viewCount = it.viewCount,
                    durationSeconds = durationSeconds,
                    videoId = it.video?.id,
                    videoOffsetSeconds = if (offsetSeconds != null && durationSeconds != null) {
                        max(offsetSeconds - durationSeconds, 0) // api is returning wrong offset
                    } else {
                        offsetSeconds
                    },
                    videoCreatedAt = it.video?.createdAt?.toString(),
                    videoAnimatedPreviewURL = it.video?.animatedPreviewURL,
                )
            }
        }
        offset = items.lastOrNull()?.cursor
        val nextPage = clips.pageInfo?.hasNextPage != false
        return LoadResult.Page(
            data = list,
            prevKey = null,
            nextKey = if (!offset.isNullOrBlank() && nextPage) {
                (params.key ?: 1) + 1
            } else null
        )
    }

    private suspend fun gqlLoad(params: LoadParams<Int>): LoadResult<Int, Clip> {
        val response = graphQLRepository.loadChannelClips(networkLibrary, gqlHeaders, channelLogin, gqlPeriod, params.loadSize, offset)
        val data = response.data!!.user
        val items = data.clips!!.edges
        val list = items.map { item ->
            item.node.let {
                Clip(
                    id = it.slug,
                    channelId = channelId,
                    channelLogin = it.broadcaster?.login,
                    channelName = it.broadcaster?.displayName,
                    channelImageURL = it.broadcaster?.profileImageURL,
                    gameId = it.game?.id,
                    gameSlug = it.game?.slug,
                    gameName = it.game?.name,
                    title = it.title,
                    thumbnailURL = it.thumbnailURL,
                    createdAt = it.createdAt,
                    viewCount = it.viewCount,
                    durationSeconds = it.durationSeconds,
                )
            }
        }
        offset = items.lastOrNull()?.cursor
        val nextPage = data.clips.pageInfo?.hasNextPage != false
        return LoadResult.Page(
            data = list,
            prevKey = null,
            nextKey = if (!offset.isNullOrBlank() && nextPage) {
                (params.key ?: 1) + 1
            } else null
        )
    }

    private suspend fun helixLoad(params: LoadParams<Int>): LoadResult<Int, Clip> {
        val response = helixRepository.getClips(
            networkLibrary = networkLibrary,
            headers = helixHeaders,
            channelId = channelId,
            startedAt = startedAt,
            endedAt = endedAt,
            limit = params.loadSize,
            offset = offset,
        )
        val games = response.data.mapNotNull { it.gameId }.let {
            helixRepository.getGames(
                networkLibrary = networkLibrary,
                headers = helixHeaders,
                ids = it,
            ).data
        }
        val list = response.data.map {
            Clip(
                id = it.id,
                channelId = channelId,
                channelLogin = channelLogin,
                channelName = it.channelName,
                gameId = it.gameId,
                gameName = it.gameId?.let { id ->
                    games.find { game -> game.id == id }?.name
                },
                title = it.title,
                thumbnailURL = it.thumbnailURL,
                createdAt = it.createdAt,
                viewCount = it.viewCount,
                durationSeconds = it.duration?.toInt(),
                videoId = it.videoId,
                videoOffsetSeconds = if (it.vodOffset != null && it.duration != null) {
                    max(it.vodOffset - it.duration.toInt(), 0)
                } else {
                    it.vodOffset
                },
            )
        }
        offset = response.pagination?.cursor
        return LoadResult.Page(
            data = list,
            prevKey = null,
            nextKey = if (!offset.isNullOrBlank()) {
                (params.key ?: 1) + 1
            } else null
        )
    }

    override fun getRefreshKey(state: PagingState<Int, Clip>): Int? {
        return state.anchorPosition?.let { anchorPosition ->
            val anchorPage = state.closestPageToPosition(anchorPosition)
            anchorPage?.prevKey?.plus(1) ?: anchorPage?.nextKey?.minus(1)
        }
    }
}
