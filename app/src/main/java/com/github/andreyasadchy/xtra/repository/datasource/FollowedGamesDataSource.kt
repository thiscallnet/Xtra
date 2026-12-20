package com.github.andreyasadchy.xtra.repository.datasource

import kotlinx.coroutines.CancellationException

import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.github.andreyasadchy.xtra.model.ui.Game
import com.github.andreyasadchy.xtra.model.ui.Tag
import com.github.andreyasadchy.xtra.repository.GraphQLRepository
import com.github.andreyasadchy.xtra.repository.LocalGameFollowsRepository
import com.github.andreyasadchy.xtra.util.C

class FollowedGamesDataSource(
    private val localGameFollowsRepository: LocalGameFollowsRepository,
    private val gqlHeaders: Map<String, String>,
    private val graphQLRepository: GraphQLRepository,
    private val networkLibrary: String?,
) : PagingSource<Int, Game>() {

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Game> {
        val list = mutableListOf<Game>()
        localGameFollowsRepository.getAll().forEach {
            list.add(Game(
                id = it.gameId,
                slug = it.gameSlug,
                name = it.gameName,
                boxArtURL = it.boxArt,
                localFollow = true
            ))
        }
        if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
            try {
                if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                    gqlQueryLoad()
                } else {
                    throw Exception()
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                try {
                    if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                        gqlLoad()
                    } else {
                        throw Exception()
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    null
                }
            }?.let {
                it as? LoadResult.Page
            }?.data?.let { games -> mergeFollowedGames(list, games) }
        }
        list.sortBy { it.name }
        return LoadResult.Page(
            data = list,
            prevKey = null,
            nextKey = null
        )
    }

    private suspend fun gqlQueryLoad(): LoadResult<Int, Game> {
        val response = graphQLRepository.loadQueryUserFollowedGames(networkLibrary, gqlHeaders, 100)
        val list = response.data!!.user!!.followedGames!!.nodes!!.mapNotNull { item ->
            item?.let {
                Game(
                    id = it.id,
                    slug = it.slug,
                    name = it.displayName,
                    boxArtURL = it.boxArtURL,
                    viewerCount = it.viewersCount,
                    broadcasterCount = it.broadcastersCount,
                    tags = it.tags?.map { tag ->
                        Tag(
                            id = tag.id,
                            name = tag.localizedName
                        )
                    }
                )
            }
        }
        return LoadResult.Page(
            data = list,
            prevKey = null,
            nextKey = null
        )
    }

    private suspend fun gqlLoad(): LoadResult<Int, Game> {
        val response = graphQLRepository.loadFollowedGames(networkLibrary, gqlHeaders, 100)
        val list = response.data!!.currentUser.followedGames.nodes.map { item ->
            item.let {
                Game(
                    id = it.id,
                    name = it.displayName,
                    boxArtURL = it.boxArtURL,
                    viewerCount = it.viewersCount ?: 0,
                    tags = it.tags?.map { tag ->
                        Tag(
                            id = tag.id,
                            name = tag.localizedName
                        )
                    }
                )
            }
        }
        return LoadResult.Page(
            data = list,
            prevKey = null,
            nextKey = null
        )
    }

    override fun getRefreshKey(state: PagingState<Int, Game>): Int? {
        return state.anchorPosition?.let { anchorPosition ->
            val anchorPage = state.closestPageToPosition(anchorPosition)
            anchorPage?.prevKey?.plus(1) ?: anchorPage?.nextKey?.minus(1)
        }
    }
}

internal fun mergeFollowedGames(list: MutableList<Game>, games: List<Game>) {
    if (games.isEmpty()) return
    val firstById = list.asReversed().associateByTo(HashMap()) { it.id }
    for (game in games) {
        val item = firstById[game.id]
        if (item == null) {
            game.accountFollow = true
            list.add(game)
            firstById[game.id] = game
        } else {
            item.accountFollow = true
            item.viewerCount = game.viewerCount
            item.broadcasterCount = game.broadcasterCount
            item.tags = game.tags
        }
    }
}
