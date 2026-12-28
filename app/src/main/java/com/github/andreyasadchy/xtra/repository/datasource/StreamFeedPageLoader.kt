package com.github.andreyasadchy.xtra.repository.datasource

import com.github.andreyasadchy.xtra.graphql.type.Language
import com.github.andreyasadchy.xtra.graphql.type.StreamSort
import com.github.andreyasadchy.xtra.model.helix.stream.Stream as HelixStream
import com.github.andreyasadchy.xtra.model.helix.user.User
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.model.gql.Error
import com.github.andreyasadchy.xtra.repository.StreamCreatedAtHydrator
import com.github.andreyasadchy.xtra.repository.GraphQLRepository
import com.github.andreyasadchy.xtra.repository.HelixRepository
import com.github.andreyasadchy.xtra.repository.LocalChannelFollowsRepository
import com.github.andreyasadchy.xtra.ui.common.StreamsSortDialog
import com.github.andreyasadchy.xtra.util.C
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlin.time.Instant

/**
 * A page cursor carries the API that created it. Twitch cursors are not
 * interchangeable between GraphQL, persisted GraphQL, and Helix, so this
 * identity must survive the loader instance and process that created it.
 */
data class StreamFeedCursor(
    val api: String,
    val value: String,
)

data class StreamFeedPage(
    val items: List<Stream>,
    val nextCursor: StreamFeedCursor?,
)

interface StreamFeedPageLoader {
    suspend fun load(cursor: StreamFeedCursor?): StreamFeedPage
}

private suspend fun StreamFeedPage.withHelixBroadcasterTypes(
    networkLibrary: String?,
    headers: Map<String, String>,
    helixRepository: HelixRepository,
): StreamFeedPage = copy(
    items = items.withHelixBroadcasterTypes(networkLibrary, headers, helixRepository),
)

internal fun nextStreamFeedCursor(
    api: String,
    currentCursor: String?,
    candidate: String?,
    hasNextPage: Boolean?,
): StreamFeedCursor? {
    if (hasNextPage != true) {
        return null
    }

    val next = candidate?.takeIf { it.isNotBlank() } ?: return null

    // A repeated cursor would otherwise cause an endless append loop.
    if (next == currentCursor) {
        return null
    }

    return StreamFeedCursor(
        api = api,
        value = next,
    )
}

internal fun followedStreamsFallbackSupportsSort(sort: String): Boolean {
    return sort == StreamsSortDialog.SORT_VIEWERS
}

private fun persistedStreamDataError(
    operation: String,
    errors: List<Error>?,
): IOException {
    val messages = errors.orEmpty().mapNotNull { it.message }.joinToString("; ")
    val notFound = messages.contains("PersistedQueryNotFound", ignoreCase = true)
    return IOException(
        buildString {
            append(operation)
            if (notFound) {
                append(" is unavailable (PersistedQueryNotFound)")
            } else {
                append(" returned no stream data")
            }
            if (messages.isNotEmpty()) {
                append(": ")
                append(messages)
            }
        }
    )
}

/** Only a successful account page can replace a signed-in feed. Local follows are additive. */
internal suspend fun loadFollowedSources(
    signedIn: Boolean,
    local: suspend () -> List<Stream>,
    remote: suspend () -> StreamFeedPage,
): Pair<List<Stream>, StreamFeedPage?> {
    if (!signedIn) return local() to null
    return coroutineScope {
        val account = async { remote() }
        val channels = try {
            local()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            emptyList()
        }
        channels to account.await()
    }
}

private suspend fun HelixRepository.streamProfileImages(
    items: List<HelixStream>,
    networkLibrary: String?,
    headers: () -> Map<String, String>,
): Map<String, String?> {
    val ids = items.mapNotNull { it.channelId }
    if (ids.isEmpty()) return emptyMap()
    return getUsers(networkLibrary, headers(), ids = ids).data.also(::rememberHelixBroadcasterTypes).profileImages()
}

private fun List<User>.profileImages(): Map<String, String?> {
    val result = HashMap<String, String?>(size)
    for (user in this) {
        val id = user.id ?: continue
        if (!result.containsKey(id)) result[id] = user.profileImageURL
    }
    return result
}

private fun HelixStream.toCard(images: Map<String, String?>) = Stream(
    id = id,
    channelId = channelId,
    channelLogin = channelLogin,
    channelName = channelName,
    channelImageURL = channelId?.let(images::get),
    gameId = gameId,
    gameName = gameName,
    title = title,
    thumbnailURL = thumbnailURL,
    createdAt = startedAt,
    viewerCount = viewerCount,
    tags = tags,
)

/** Select a compatible API only for the first page; subsequent cursors stay on it. */
internal suspend fun <T> loadFollowedFirstPageWithFallback(
    sort: String,
    gql: suspend () -> T,
    persistedGql: suspend () -> T,
    helix: suspend () -> T,
): T {
    return try {
        gql()
    } catch (error: Exception) {
        if (error is CancellationException) throw error
        if (!followedStreamsFallbackSupportsSort(sort)) throw error
        try {
            persistedGql()
        } catch (error2: Exception) {
            if (error2 is CancellationException) throw error2
            helix()
        }
    }
}

internal suspend fun <T> loadFollowedPageForCursor(
    cursor: StreamFeedCursor,
    gql: suspend (String) -> T,
    persistedGql: suspend (String) -> T,
    helix: suspend (String) -> T,
): T = when (cursor.api) {
    C.GQL -> gql(cursor.value)
    C.GQL_PERSISTED_QUERY -> persistedGql(cursor.value)
    C.HELIX -> helix(cursor.value)
    else -> throw IOException("Unknown followed-stream cursor API: ${cursor.api}")
}

class TopStreamsPageLoader(
    private val gqlQueryLanguages: List<Language>?,
    private val gqlQuerySort: StreamSort?,
    private val gqlLanguages: List<String>?,
    private val gqlSort: String?,
    private val tags: List<String>?,
    private val gqlHeaders: () -> Map<String, String>,
    private val graphQLRepository: GraphQLRepository,
    private val helixHeaders: () -> Map<String, String>,
    private val helixRepository: HelixRepository,
    private val networkLibrary: String?,
    private val streamCreatedAtHydrator: StreamCreatedAtHydrator,
    private val pageSize: Int = 30,
) : StreamFeedPageLoader {
    private var api: String? = null

    override suspend fun load(cursor: StreamFeedCursor?): StreamFeedPage {
        if (cursor == null) api = null
        val page = if (cursor != null) {
            loadFromApi(cursor)
        } else if (api == null) {
            try {
                api = C.GQL
                loadFromApi(cursor)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                try {
                    api = C.GQL_PERSISTED_QUERY
                    loadFromApi(cursor)
                } catch (error2: Exception) {
                    if (error2 is CancellationException) throw error2
                    api = C.HELIX
                    loadFromApi(cursor)
                }
            }
        } else {
            loadFromApi(cursor)
        }
        return page.withHelixBroadcasterTypes(networkLibrary, helixHeaders(), helixRepository)
    }

    private suspend fun loadFromApi(cursor: StreamFeedCursor?): StreamFeedPage = when (cursor?.api ?: api) {
        C.GQL -> gqlQueryLoad(cursor?.value)
        C.GQL_PERSISTED_QUERY -> gqlLoad(cursor?.value)
        C.HELIX -> if (!helixHeaders()[C.HEADER_TOKEN].isNullOrBlank() && (gqlSort == "VIEWER_COUNT" || gqlSort == null) && tags.isNullOrEmpty() && gqlQueryLanguages.isNullOrEmpty() && gqlLanguages.isNullOrEmpty()) {
            helixLoad(cursor?.value)
        } else {
            throw IOException("Helix cannot represent this stream filter")
        }
        else -> error("No stream API selected")
    }

    private suspend fun gqlQueryLoad(cursor: String?): StreamFeedPage {
        val response = graphQLRepository.loadQueryTopStreams(
            networkLibrary,
            gqlHeaders(),
            gqlQuerySort,
            tags,
            gqlQueryLanguages,
            pageSize,
            cursor,
        )
        val data = response.data?.streams
            ?: throw IOException(
                buildString {
                    append("TopStreamsQuery returned no stream data")
                    response.errors
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { errors ->
                            append(": ")
                            append(errors.joinToString("; ") { it.message })
                        }
                }
            )
        val edges = data.edges.orEmpty()
        val items = edges.mapNotNull { edge ->
            edge?.node?.let { node ->
                Stream(
                    id = node.id,
                    channelId = node.broadcaster?.id,
                    channelLogin = node.broadcaster?.login,
                    channelName = node.broadcaster?.displayName,
                    channelImageURL = node.broadcaster?.profileImageURL,
                    gameId = node.game?.id,
                    gameSlug = node.game?.slug,
                    gameName = node.game?.displayName,
                    title = node.broadcaster?.broadcastSettings?.title,
                    thumbnailURL = node.previewImageURL,
                    createdAt = node.createdAt?.toString(),
                    viewerCount = node.viewersCount,
                    tags = node.freeformTags?.mapNotNull { tag -> tag.name },
                ).takeIf { it.channelId != null || it.channelLogin != null }
            }
        }
        return StreamFeedPage(
            items = items,
            nextCursor = nextStreamFeedCursor(
                api = C.GQL,
                currentCursor = cursor,
                candidate = edges.lastOrNull()?.cursor,
                hasNextPage = data.pageInfo?.hasNextPage,
            ),
        )
    }

    private suspend fun gqlLoad(cursor: String?): StreamFeedPage {
        val headers = gqlHeaders()
        val response = graphQLRepository.loadTopStreams(
            networkLibrary,
            headers,
            gqlSort,
            tags,
            gqlLanguages,
            pageSize,
            cursor,
        )
        val data = response.data?.streams
            ?: throw persistedStreamDataError("TopStreams persisted query", response.errors)
        val edges = data.edges
        val items = edges.mapNotNull { edge ->
            edge.node.let { node ->
                Stream(
                    id = node.id,
                    channelId = node.broadcaster?.id,
                    channelLogin = node.broadcaster?.login,
                    channelName = node.broadcaster?.displayName,
                    channelImageURL = node.broadcaster?.profileImageURL,
                    gameId = node.game?.id,
                    gameSlug = node.game?.slug,
                    gameName = node.game?.displayName,
                    title = node.title,
                    thumbnailURL = node.previewImageURL,
                    createdAt = node.createdAt,
                    viewerCount = node.viewersCount,
                    tags = node.freeformTags?.mapNotNull { tag -> tag.name },
                ).takeIf { it.channelId != null || it.channelLogin != null }
            }
        }
        return StreamFeedPage(
            items = streamCreatedAtHydrator.hydrateMissingCreatedAt(items, networkLibrary, headers),
            nextCursor = nextStreamFeedCursor(
                api = C.GQL_PERSISTED_QUERY,
                currentCursor = cursor,
                candidate = edges.lastOrNull()?.cursor,
                hasNextPage = data.pageInfo?.hasNextPage,
            ),
        )
    }

    private suspend fun helixLoad(cursor: String?): StreamFeedPage {
        val response = helixRepository.getStreams(
            networkLibrary = networkLibrary,
            headers = helixHeaders(),
            limit = pageSize,
            offset = cursor,
        )
        val images = helixRepository.streamProfileImages(response.data, networkLibrary, helixHeaders)
        return StreamFeedPage(
            items = response.data.mapNotNull { item ->
                item.toCard(images).takeIf { it.channelId != null || it.channelLogin != null }
            },
            nextCursor = response.pagination?.cursor
                ?.takeIf { it.isNotBlank() && it != cursor }
                ?.let { StreamFeedCursor(C.HELIX, it) },
        )
    }
}

class FollowedStreamsPageLoader(
    private val userId: String?,
    private val sort: String,
    private val gqlQuerySort: StreamSort,
    private val localChannelFollowsRepository: LocalChannelFollowsRepository,
    private val gqlHeaders: () -> Map<String, String>,
    private val graphQLRepository: GraphQLRepository,
    private val helixHeaders: () -> Map<String, String>,
    private val helixRepository: HelixRepository,
    private val networkLibrary: String?,
) : StreamFeedPageLoader {
    private fun requireSupportedFallbackSort() {
        if (!followedStreamsFallbackSupportsSort(sort)) {
            throw IOException("Followed-stream fallback cannot represent sort: $sort")
        }
    }

    override suspend fun load(cursor: StreamFeedCursor?): StreamFeedPage {
        if (cursor != null) {
            // The persisted cursor is authoritative. This also works after a
            // process restart or when another loader refreshed the feed.
            return confirmCurrentLiveStreams(loadFromCursor(cursor))
                .withHelixBroadcasterTypes(networkLibrary, helixHeaders(), helixRepository)
        }
        val hasRemoteCredentials = !gqlHeaders()[C.HEADER_TOKEN].isNullOrBlank() ||
                !helixHeaders()[C.HEADER_TOKEN].isNullOrBlank()
        val localIds = localChannelFollowsRepository.getAll().mapNotNull { it.userId }.distinct()
        val (localItems, remotePage) = loadFollowedSources(
            hasRemoteCredentials,
            local = { loadLocalWithFallback(localIds) },
            remote = { loadFirstPageWithFallback() },
        )
        val merged = merge(localItems, remotePage?.items.orEmpty())
        return confirmCurrentLiveStreams(StreamFeedPage(merged, remotePage?.nextCursor))
            .withHelixBroadcasterTypes(networkLibrary, helixHeaders(), helixRepository)
    }

    /**
     * Twitch's followed-stream GraphQL result can briefly outlive a stream.
     * Helix returns only broadcasters that are live now. If that confirmation
     * request fails, keep the GraphQL snapshot because offline status is unknown.
     */
    private suspend fun confirmCurrentLiveStreams(page: StreamFeedPage): StreamFeedPage {
        val headers = helixHeaders()
        if (headers[C.HEADER_TOKEN].isNullOrBlank()) return page

        val channelIds = page.items.mapNotNull { stream ->
            stream.channelId?.takeIf { it.isNotBlank() }
        }.distinct()
        if (channelIds.isEmpty()) return page

        return try {
            val liveStreamIds = channelIds.chunked(100).flatMap { ids ->
                helixRepository.getStreams(
                    networkLibrary = networkLibrary,
                    headers = headers,
                    ids = ids,
                    limit = ids.size,
                ).data.mapNotNull { it.id }
            }.toSet()
            page.copy(items = page.items.filter { stream ->
                stream.channelId.isNullOrBlank() || stream.id?.let(liveStreamIds::contains) == true
            })
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            page
        }
    }

    private suspend fun loadFirstPageWithFallback(): StreamFeedPage {
        return loadFollowedFirstPageWithFallback(
            sort = sort,
            gql = { gqlQueryLoad(null) },
            persistedGql = { persistedGqlFallback(null) },
            helix = { helixFallback(null) },
        )
    }

    private suspend fun loadFromCursor(cursor: StreamFeedCursor): StreamFeedPage {
        val page = loadFollowedPageForCursor(
            cursor = cursor,
            gql = { gqlQueryLoad(it) },
            persistedGql = { persistedGqlFallback(it) },
            helix = { helixFallback(it) },
        )
        return page.copy(items = merge(emptyList(), page.items))
    }

    private suspend fun persistedGqlFallback(cursor: String?): StreamFeedPage {
        requireSupportedFallbackSort()
        return gqlLoad(cursor)
    }

    private suspend fun helixFallback(cursor: String?): StreamFeedPage {
        requireSupportedFallbackSort()
        return helixLoad(cursor)
    }

    private suspend fun loadLocalWithFallback(ids: List<String>): List<Stream> {
        if (ids.isEmpty()) return emptyList()
        return try {
            gqlQueryLocal(ids)
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            if (helixHeaders()[C.HEADER_TOKEN].isNullOrBlank()) throw error
            helixLocal(ids)
        }
    }

    private suspend fun gqlQueryLoad(cursor: String?): StreamFeedPage {
        val response = graphQLRepository.loadQueryUserFollowedStreams(networkLibrary, gqlHeaders(), 100, cursor, gqlQuerySort)
        val data = response.data?.user?.followedLiveUsers
            ?: throw IOException(
                buildString {
                    append("FollowedStreamsQuery returned no stream data")
                    response.errors
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { errors ->
                            append(": ")
                            append(errors.joinToString("; ") { it.message })
                        }
                }
            )
        val edges = data.edges.orEmpty()
        return StreamFeedPage(
            items = edges.mapNotNull { edge ->
                edge?.node?.let { node ->
                    // `followedLiveUsers` can still contain an edge while its
                    // stream field is null. The Following Live adapter treats
                    // every row as live, so don't turn an offline user into a
                    // stream card.
                    val stream = node.stream ?: return@let null
                    Stream(
                        id = stream.id,
                        channelId = node.id,
                        channelLogin = node.login,
                        channelName = node.displayName,
                        channelImageURL = node.profileImageURL,
                        gameId = stream.game?.id,
                        gameSlug = stream.game?.slug,
                        gameName = stream.game?.displayName,
                        title = stream.broadcaster?.broadcastSettings?.title,
                        thumbnailURL = stream.previewImageURL,
                        createdAt = stream.createdAt?.toString(),
                        viewerCount = stream.viewersCount,
                        tags = stream.freeformTags?.mapNotNull { tag -> tag.name },
                    )
                }
            },
            nextCursor = nextStreamFeedCursor(
                api = C.GQL,
                currentCursor = cursor,
                candidate = edges.lastOrNull()?.cursor,
                hasNextPage = data.pageInfo?.hasNextPage,
            ),
        )
    }

    private suspend fun gqlLoad(cursor: String?): StreamFeedPage {
        val response = graphQLRepository.loadFollowedStreams(networkLibrary, gqlHeaders(), 100, cursor)
        val data = response.data?.currentUser?.followedLiveUsers
            ?: throw persistedStreamDataError("FollowedStreams persisted query", response.errors)
        val edges = data.edges
        return StreamFeedPage(
            items = edges.mapNotNull { edge ->
                edge.node.let { node ->
                    val stream = node.stream ?: return@let null
                    Stream(
                        id = stream.id,
                        channelId = node.id,
                        channelLogin = node.login,
                        channelName = node.displayName,
                        channelImageURL = node.profileImageURL,
                        gameId = stream.game?.id,
                        gameSlug = stream.game?.slug,
                        gameName = stream.game?.displayName,
                        title = stream.title,
                        thumbnailURL = stream.previewImageURL,
                        createdAt = stream.createdAt,
                        viewerCount = stream.viewersCount,
                        tags = stream.freeformTags?.mapNotNull { tag -> tag.name },
                    )
                }
            },
            nextCursor = nextStreamFeedCursor(
                api = C.GQL_PERSISTED_QUERY,
                currentCursor = cursor,
                candidate = edges.lastOrNull()?.cursor,
                hasNextPage = data.pageInfo?.hasNextPage,
            ),
        )
    }

    private suspend fun helixLoad(cursor: String?): StreamFeedPage {
        val response = helixRepository.getFollowedStreams(networkLibrary, helixHeaders(), userId, 100, cursor)
        val images = helixRepository.streamProfileImages(response.data, networkLibrary, helixHeaders)
        return StreamFeedPage(
            items = response.data.map { it.toCard(images) },
            nextCursor = response.pagination?.cursor
                ?.takeIf { it.isNotBlank() && it != cursor }
                ?.let { StreamFeedCursor(C.HELIX, it) },
        )
    }

    private suspend fun gqlQueryLocal(ids: List<String>): List<Stream> {
        val items = ids.chunked(100).map { chunk ->
            val response = graphQLRepository.loadQueryUsersStream(networkLibrary, gqlHeaders(), chunk)
            response.data!!.users!!
        }.flatMap { it }
        return items.mapNotNull { item ->
            item?.takeIf { it.stream?.id != null && it.stream?.viewersCount != null }?.let {
                Stream(
                    id = it.stream?.id,
                    channelId = it.id,
                    channelLogin = it.login,
                    channelName = it.displayName,
                    channelImageURL = it.profileImageURL,
                    gameId = it.stream?.game?.id,
                    gameSlug = it.stream?.game?.slug,
                    gameName = it.stream?.game?.displayName,
                    title = it.stream?.broadcaster?.broadcastSettings?.title,
                    thumbnailURL = it.stream?.previewImageURL,
                    createdAt = it.stream?.createdAt?.toString(),
                    viewerCount = it.stream?.viewersCount,
                    tags = it.stream?.freeformTags?.mapNotNull { tag -> tag.name },
                )
            }
        }
    }

    private suspend fun helixLocal(ids: List<String>): List<Stream> {
        val items = ids.chunked(100).map {
            helixRepository.getStreams(networkLibrary, helixHeaders(), ids = it).data
        }.flatMap { it }
        val images = items.mapNotNull { it.channelId }.chunked(100).flatMap {
            helixRepository.getUsers(networkLibrary, helixHeaders(), ids = it).data.also(::rememberHelixBroadcasterTypes)
        }.profileImages()
        return items.mapNotNull { item -> item.takeIf { it.viewerCount != null }?.toCard(images) }
    }

    private fun merge(local: List<Stream>, remote: List<Stream>): List<Stream> {
        val result = remote.toMutableList()
        local.forEach { stream ->
            val existing = result.indexOfFirst { sameChannel(it, stream) }
            if (existing < 0) result += stream
        }
        return when (sort) {
            StreamsSortDialog.SORT_VIEWERS_ASC -> result.sortedBy { it.viewerCount ?: Int.MAX_VALUE }
            StreamsSortDialog.SORT_VIEWERS -> result.sortedByDescending { it.viewerCount ?: -1 }
            StreamsSortDialog.RECENT -> result.sortedByDescending {
                it.createdAt?.let { createdAt -> Instant.parseOrNull(createdAt)?.toEpochMilliseconds() }
                    ?: Long.MIN_VALUE
            }
            else -> result
        }
    }

    private fun sameChannel(first: Stream, second: Stream): Boolean {
        return when {
            !first.channelId.isNullOrBlank() && !second.channelId.isNullOrBlank() -> first.channelId == second.channelId
            !first.channelLogin.isNullOrBlank() && !second.channelLogin.isNullOrBlank() -> first.channelLogin.equals(second.channelLogin, true)
            else -> first.id != null && first.id == second.id
        }
    }
}

class GameStreamsPageLoader(
    private val gameId: String?,
    private val gameSlug: String?,
    private val gameName: String?,
    private val gqlQueryLanguages: List<Language>?,
    private val gqlQuerySort: StreamSort?,
    private val gqlLanguages: List<String>?,
    private val gqlSort: String?,
    private val tags: List<String>?,
    private val gqlHeaders: () -> Map<String, String>,
    private val graphQLRepository: GraphQLRepository,
    private val helixHeaders: () -> Map<String, String>,
    private val helixRepository: HelixRepository,
    private val networkLibrary: String?,
    private val pageSize: Int = 30,
) : StreamFeedPageLoader {
    private var api: String? = null

    override suspend fun load(cursor: StreamFeedCursor?): StreamFeedPage {
        if (cursor == null) api = null
        val page = if (cursor != null) {
            loadFromApi(cursor)
        } else if (api == null) {
            try {
                api = C.GQL
                loadFromApi(cursor)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                try {
                    api = C.GQL_PERSISTED_QUERY
                    loadFromApi(cursor)
                } catch (error2: Exception) {
                    if (error2 is CancellationException) throw error2
                    api = C.HELIX
                    loadFromApi(cursor)
                }
            }
        } else {
            loadFromApi(cursor)
        }
        return page.withHelixBroadcasterTypes(networkLibrary, helixHeaders(), helixRepository)
    }

    private suspend fun loadFromApi(cursor: StreamFeedCursor?): StreamFeedPage = when (cursor?.api ?: api) {
        C.GQL -> if (gameId != null || gameSlug != null || gameName != null) gqlQueryLoad(cursor?.value) else throw IOException("Missing game identity")
        C.GQL_PERSISTED_QUERY -> gqlLoad(cursor?.value)
        C.HELIX -> if (!helixHeaders()[C.HEADER_TOKEN].isNullOrBlank() && (gqlSort == "VIEWER_COUNT" || gqlSort == null) && tags.isNullOrEmpty() && gqlQueryLanguages.isNullOrEmpty() && gqlLanguages.isNullOrEmpty()) {
            helixLoad(cursor?.value)
        } else {
            throw IOException("Helix cannot represent this game stream filter")
        }
        else -> error("No stream API selected")
    }

    private suspend fun gqlQueryLoad(cursor: String?): StreamFeedPage {
        val response = graphQLRepository.loadQueryGameStreams(
            networkLibrary = networkLibrary,
            headers = gqlHeaders(),
            id = gameId,
            slug = gameSlug.takeIf { gameId.isNullOrBlank() },
            name = gameName.takeIf { gameId.isNullOrBlank() && gameSlug.isNullOrBlank() },
            sort = gqlQuerySort,
            tags = tags,
            languages = gqlQueryLanguages,
            first = pageSize,
            after = cursor,
        )
        val data = response.data?.game?.streams
            ?: throw IOException(
                buildString {
                    append("GameStreamsQuery returned no stream data")
                    response.errors
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { errors ->
                            append(": ")
                            append(errors.joinToString("; ") { it.message })
                        }
                }
            )
        val edges = data.edges.orEmpty()
        return StreamFeedPage(
            items = edges.mapNotNull { edge ->
                edge?.node?.let { node ->
                    Stream(
                        id = node.id,
                        channelId = node.broadcaster?.id,
                        channelLogin = node.broadcaster?.login,
                        channelName = node.broadcaster?.displayName,
                        channelImageURL = node.broadcaster?.profileImageURL,
                        gameId = gameId,
                        gameSlug = gameSlug,
                        gameName = gameName,
                        title = node.broadcaster?.broadcastSettings?.title,
                        thumbnailURL = node.previewImageURL,
                        createdAt = node.createdAt?.toString(),
                        viewerCount = node.viewersCount,
                        tags = node.freeformTags?.mapNotNull { tag -> tag.name },
                    ).takeIf { it.channelId != null || it.channelLogin != null }
                }
            },
            nextCursor = nextStreamFeedCursor(
                api = C.GQL,
                currentCursor = cursor,
                candidate = edges.lastOrNull()?.cursor,
                hasNextPage = data.pageInfo?.hasNextPage,
            ),
        )
    }

    private suspend fun gqlLoad(cursor: String?): StreamFeedPage {
        val response = graphQLRepository.loadGameStreams(networkLibrary, gqlHeaders(), gameSlug, gqlSort, tags, gqlLanguages, pageSize, cursor)
        val data = response.data?.game?.streams
            ?: throw persistedStreamDataError("GameStreams persisted query", response.errors)
        val edges = data.edges
        return StreamFeedPage(
            items = edges.mapNotNull { edge ->
                edge.node.let { node ->
                    Stream(
                        id = node.id,
                        channelId = node.broadcaster?.id,
                        channelLogin = node.broadcaster?.login,
                        channelName = node.broadcaster?.displayName,
                        channelImageURL = node.broadcaster?.profileImageURL,
                        gameId = gameId,
                        gameSlug = gameSlug,
                        gameName = gameName,
                        title = node.title,
                        thumbnailURL = node.previewImageURL,
                        createdAt = node.createdAt,
                        viewerCount = node.viewersCount,
                        tags = node.freeformTags?.mapNotNull { tag -> tag.name },
                    ).takeIf { it.channelId != null || it.channelLogin != null }
                }
            },
            nextCursor = nextStreamFeedCursor(
                api = C.GQL_PERSISTED_QUERY,
                currentCursor = cursor,
                candidate = edges.lastOrNull()?.cursor,
                hasNextPage = data.pageInfo?.hasNextPage,
            ),
        )
    }

    private suspend fun helixLoad(cursor: String?): StreamFeedPage {
        val response = helixRepository.getStreams(
            networkLibrary,
            helixHeaders(),
            gameId = gameId,
            limit = pageSize,
            offset = cursor,
        )
        val images = helixRepository.streamProfileImages(response.data, networkLibrary, helixHeaders)
        return StreamFeedPage(
            items = response.data.mapNotNull { item ->
                item.toCard(images).also {
                    it.gameId = gameId
                    it.gameSlug = gameSlug
                    it.gameName = gameName
                }.takeIf { it.channelId != null || it.channelLogin != null }
            },
            nextCursor = response.pagination?.cursor
                ?.takeIf { it.isNotBlank() && it != cursor }
                ?.let { StreamFeedCursor(C.HELIX, it) },
        )
    }
}
