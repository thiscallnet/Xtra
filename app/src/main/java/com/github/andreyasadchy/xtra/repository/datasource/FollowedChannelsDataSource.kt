package com.github.andreyasadchy.xtra.repository.datasource

import kotlinx.coroutines.CancellationException

import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.github.andreyasadchy.xtra.model.ui.User
import com.github.andreyasadchy.xtra.repository.BookmarksRepository
import com.github.andreyasadchy.xtra.repository.GraphQLRepository
import com.github.andreyasadchy.xtra.repository.HelixRepository
import com.github.andreyasadchy.xtra.repository.LocalChannelFollowsRepository
import com.github.andreyasadchy.xtra.repository.OfflineVideosRepository
import com.github.andreyasadchy.xtra.util.C

class FollowedChannelsDataSource(
    private val sort: String,
    private val order: String,
    private val userId: String?,
    private val localChannelFollowsRepository: LocalChannelFollowsRepository,
    private val offlineVideosRepository: OfflineVideosRepository,
    private val bookmarksRepository: BookmarksRepository,
    private val gqlHeaders: Map<String, String>,
    private val graphQLRepository: GraphQLRepository,
    private val helixHeaders: Map<String, String>,
    private val helixRepository: HelixRepository,
    private val networkLibrary: String?,
    internal val pageLoaderForTest: (suspend (LoadParams<Int>) -> LoadResult<Int, User>)? = null,
    internal val initialOffsetForTest: String? = null,
) : PagingSource<Int, User>() {
    private var api: String? = null
    private var offset: String? = initialOffsetForTest

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, User> {
        return if (!offset.isNullOrBlank()) {
            val result = try {
                loadFromApi(params)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                return LoadResult.Error(e)
            }
            if (result !is LoadResult.Page) {
                return result
            }
            // Keep the data returned by the API for every page. Previously this
            // branch created an empty list and only used the result for nextKey,
            // which made followed channels after the first 100 disappear.
            val page = followedChannelsPage(result) ?: return result
            val list = page.data
            val firstById by lazy(LazyThreadSafetyMode.NONE) { list.firstFollowedById() }
            list.filter { it.lastBroadcast == null || it.profileImageURL == null }.mapNotNull { it.id }.chunked(100).forEach { ids ->
                val response = graphQLRepository.loadQueryUsersLastBroadcast(networkLibrary, gqlHeaders, ids)
                response.data?.users?.forEach { user ->
                    firstById[user?.id]?.let { item ->
                        if (item.profileImageURL == null) {
                            item.profileImageURL = user?.profileImageURL
                        }
                        item.lastBroadcast = user?.lastBroadcast?.startedAt?.toString()
                    }
                }
            }
            LoadResult.Page(
                data = list,
                prevKey = null,
                nextKey = page.nextKey
            )
        } else {
            val channels = OrderedFollowedChannels()
            localChannelFollowsRepository.getAll().let { if (order == "asc") it.asReversed() else it }.forEach {
                channels.add(User(
                    id = it.userId,
                    login = it.userLogin,
                    name = it.userName,
                    localFollow = true,
                ))
            }
            var remoteError: Throwable? = null
            val page = if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank() || !helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                var loadedPage: LoadResult.Page<Int, User>? = null
                for (candidate in listOf(C.GQL, C.GQL_PERSISTED_QUERY, C.HELIX)) {
                    api = candidate
                    try {
                        val response = loadFromApi(params)
                        if (response is LoadResult.Page) {
                            loadedPage = response
                            break
                        }
                        if (response is LoadResult.Error) {
                            remoteError = response.throwable
                        } else {
                            return response
                        }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        remoteError = e
                    }
                }
                loadedPage
            } else null
            if (page == null && channels.rows.isEmpty() && remoteError != null) {
                return LoadResult.Error(remoteError)
            }
            page?.data?.forEach { user ->
                val item = channels.removeFirst(user.id)
                if (item == null) {
                    user.accountFollow = true
                    channels.add(user)
                } else {
                    channels.add(
                        User(
                            id = item.id,
                            login = user.login ?: item.login,
                            name = user.name ?: item.name,
                            profileImageURL = user.profileImageURL,
                            lastBroadcast = user.lastBroadcast,
                            followedAt = user.followedAt,
                            accountFollow = true,
                            localFollow = item.localFollow,
                        )
                    )
                    if (item.localFollow && item.id != null && user.login != null && user.name != null
                        && (item.login != user.login || item.name != user.name)) {
                        localChannelFollowsRepository.getById(item.id)?.let {
                            localChannelFollowsRepository.update(it.apply {
                                userLogin = user.login
                                userName = user.name
                            })
                        }
                        offlineVideosRepository.getByUserId(item.id).forEach {
                            offlineVideosRepository.update(it.apply {
                                channelLogin = user.login
                                channelName = user.name
                            })
                        }
                        bookmarksRepository.getByUserId(item.id).forEach {
                            bookmarksRepository.update(it.apply {
                                userLogin = user.login
                                userName = user.name
                            })
                        }
                    }
                }
            }
            channels.rows.filter {
                it.lastBroadcast == null || it.profileImageURL == null
            }.mapNotNull { it.id }.chunked(100).forEach { ids ->
                val response = graphQLRepository.loadQueryUsersLastBroadcast(networkLibrary, gqlHeaders, ids)
                response.data?.users?.forEach { user ->
                    channels.removeFirst(user?.id)?.let { item ->
                        channels.add(
                            User(
                                id = item.id,
                                login = user?.login ?: item.login,
                                name = user?.displayName ?: item.name,
                                profileImageURL = user?.profileImageURL,
                                lastBroadcast = user?.lastBroadcast?.startedAt?.toString(),
                                followedAt = item.followedAt,
                                accountFollow = item.accountFollow,
                                localFollow = item.localFollow,
                            )
                        )
                        if (item.localFollow && item.id != null && user?.login != null && user.displayName != null
                            && (item.login != user.login || item.name != user.displayName)) {
                            localChannelFollowsRepository.getById(item.id)?.let {
                                localChannelFollowsRepository.update(it.apply {
                                    userLogin = user.login
                                    userName = user.displayName
                                })
                            }
                            offlineVideosRepository.getByUserId(item.id).forEach {
                                offlineVideosRepository.update(it.apply {
                                    channelLogin = user.login
                                    channelName = user.displayName
                                })
                            }
                            bookmarksRepository.getByUserId(item.id).forEach {
                                bookmarksRepository.update(it.apply {
                                    userLogin = user.login
                                    userName = user.displayName
                                })
                            }
                        }
                    }
                }
            }
            val list = channels.rows
            val sorted = if (order == "asc") {
                when (sort) {
                    "created_at" -> list.sortedWith(compareBy(nullsLast()) { it.followedAt })
                    "login" -> list.sortedWith(compareBy(nullsLast()) { it.login })
                    else -> list.sortedWith(compareBy(nullsLast()) { it.lastBroadcast })
                }
            } else {
                when (sort) {
                    "created_at" -> list.sortedWith(compareByDescending(nullsFirst()) { it.followedAt })
                    "login" -> list.sortedWith(compareByDescending(nullsFirst()) { it.login })
                    else -> list.sortedWith(compareByDescending(nullsFirst()) { it.lastBroadcast })
                }
            }
            LoadResult.Page(
                data = sorted,
                prevKey = null,
                nextKey = page?.nextKey
            )
        }
    }

    private suspend fun loadFromApi(params: LoadParams<Int>): LoadResult<Int, User> {
        return pageLoaderForTest?.invoke(params) ?: when (api) {
            C.GQL -> if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank()) gqlQueryLoad(params) else throw Exception()
            C.GQL_PERSISTED_QUERY -> if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank()) gqlLoad(params) else throw Exception()
            C.HELIX -> if (!helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) helixLoad(params) else throw Exception()
            else -> throw Exception()
        }
    }

    private suspend fun gqlQueryLoad(params: LoadParams<Int>): LoadResult<Int, User> {
        val response = graphQLRepository.loadQueryUserFollowedUsers(networkLibrary, gqlHeaders, 100, offset)
        val data = response.data!!.user!!.follows!!
        val items = data.edges!!
        val list = items.mapNotNull { item ->
            item?.node?.let {
                User(
                    id = it.id,
                    login = it.login,
                    name = it.displayName,
                    profileImageURL = it.profileImageURL,
                    lastBroadcast = it.lastBroadcast?.startedAt?.toString(),
                    followedAt = item.followedAt?.toString(),
                )
            }
        }
        offset = items.lastOrNull()?.cursor
        val nextPage = data.pageInfo?.hasNextPage != false
        return LoadResult.Page(
            data = list,
            prevKey = null,
            nextKey = if (!offset.isNullOrBlank() && nextPage) {
                (params.key ?: 1) + 1
            } else null
        )
    }

    private suspend fun gqlLoad(params: LoadParams<Int>): LoadResult<Int, User> {
        val response = graphQLRepository.loadFollowedChannels(networkLibrary, gqlHeaders, 100, offset)
        val data = response.data!!.user.follows
        val items = data.edges
        val list = items.map { item ->
            item.node.let {
                User(
                    id = it.id,
                    login = it.login,
                    name = it.displayName,
                    profileImageURL = it.profileImageURL,
                    followedAt = it.self?.follower?.followedAt,
                )
            }
        }
        offset = items.lastOrNull()?.cursor
        val nextPage = data.pageInfo?.hasNextPage != false
        return LoadResult.Page(
            data = list,
            prevKey = null,
            nextKey = if (!offset.isNullOrBlank() && nextPage) {
                (params.key ?: 1) + 1
            } else null
        )
    }

    private suspend fun helixLoad(params: LoadParams<Int>): LoadResult<Int, User> {
        val response = helixRepository.getUserFollows(
            networkLibrary = networkLibrary,
            headers = helixHeaders,
            userId = userId,
            limit = 100,
            offset = offset,
        )
        val list = response.data.map {
            User(
                id = it.id,
                login = it.login,
                name = it.displayName,
                followedAt = it.followedAt,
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

    override fun getRefreshKey(state: PagingState<Int, User>): Int? {
        return state.anchorPosition?.let { anchorPosition ->
            val anchorPage = state.closestPageToPosition(anchorPosition)
            anchorPage?.prevKey?.plus(1) ?: anchorPage?.nextKey?.minus(1)
        }
    }
}

internal data class FollowedChannelsPage<T : Any>(
    val data: MutableList<T>,
    val nextKey: Int?,
)

internal fun <T : Any> followedChannelsPage(
    result: PagingSource.LoadResult<Int, T>,
): FollowedChannelsPage<T>? {
    return (result as? PagingSource.LoadResult.Page)?.let {
        FollowedChannelsPage(
            data = it.data.toMutableList(),
            nextKey = it.nextKey,
        )
    }
}

// Later pages enrich in place, so repeated responses always target the same first row.
internal fun List<User>.firstFollowedById(): Map<String?, User> {
    val first = HashMap<String?, User>()
    for (user in this) first.getOrPut(user.id) { user }
    return first
}

// First-page replacements move to the tail, including within a group of duplicate IDs.
internal class OrderedFollowedChannels {
    private val queue = ArrayDeque<User>()
    private var index: LinkedHashMap<String?, User>? = null
    private var hasDuplicates = false
    val rows: Collection<User> get() = index?.values ?: queue

    fun add(user: User) {
        val indexed = index
        if (indexed != null) {
            if (indexed.putIfAbsent(user.id, user) == null) return
            queue.addAll(indexed.values)
            index = null
            hasDuplicates = true
        }
        queue.addLast(user)
    }

    fun removeFirst(id: String?): User? {
        index?.let { return it.remove(id) }
        if (queue.isEmpty()) return null
        // Metadata commonly arrives in request order. Keep that path allocation-free.
        if (queue.first().id == id) return queue.removeFirst()
        // Only pay for a map on larger, out-of-order batches. Duplicate IDs need
        // the original first-match semantics and must never collapse into one row.
        if (queue.size > 64 && !hasDuplicates) {
            val byId = queue.associateByTo(LinkedHashMap(queue.size), User::id)
            if (byId.size == queue.size) {
                index = byId
                queue.clear()
                return byId.remove(id)
            }
            hasDuplicates = true
        }
        val position = queue.indexOfFirst { it.id == id }
        return if (position == -1) null else queue.removeAt(position)
    }
}
