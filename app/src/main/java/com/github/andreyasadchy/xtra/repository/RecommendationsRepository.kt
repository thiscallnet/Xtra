package com.github.andreyasadchy.xtra.repository

import android.content.Context
import android.util.Log
import com.github.andreyasadchy.xtra.BuildConfig
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.model.gql.stream.StreamsResponse
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.repository.auth.AuthSessionStore
import com.github.andreyasadchy.xtra.repository.auth.PrivateGqlCredential
import com.github.andreyasadchy.xtra.repository.auth.PrivateGqlCredentialType
import com.github.andreyasadchy.xtra.repository.streamfeed.StreamFeedFreshnessPolicy
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.prefs
import com.github.andreyasadchy.xtra.util.tokenPrefs
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.uuid.Uuid

/** Provides a real Twitch recommendation source with a documented-data fallback. */
class RecommendationsRepository(
    private val context: Context,
    private val graphQLRepository: GraphQLRepository,
    private val localChannelFollowsRepository: LocalChannelFollowsRepository,
    private val streamCreatedAtHydrator: StreamCreatedAtHydrator,
    private val metadataCache: MetadataCache,
) {

    private val cacheMutex = Mutex()
    private val authSessionStore = AuthSessionStore(context.prefs(), context.tokenPrefs())
    private val recommendationClientSessionId = Uuid.random().toString()
    // The cache entry keeps identity, data, source, and expiry inseparable.
    private var cache: RecommendationCache? = null
    // Diagnostic state only; it is never used to decide whether cached data is valid.
    var lastSource: RecommendationSource = RecommendationSource.UNAVAILABLE
        private set

    /** Returns fresh recommendations already held in memory without making a request. */
    suspend fun peekCachedRecommendations(limit: Int): List<Stream> {
        if (limit <= 0) return emptyList()
        val accountKey = currentAccountKey()
        val now = System.currentTimeMillis()
        return cacheMutex.withLock {
            cache
                ?.takeIf { it.accountKey == accountKey && recommendationCacheIsFresh(now, it.expiresAt) }
                ?.recommendations
                ?.take(limit)
                .orEmpty()
        }
    }

    internal suspend fun getLiveRecommendations(
        limit: Int,
        excludedChannelIds: Set<String>,
        menu: RecommendationMenu,
        onBootstrap: ((RecommendationResult) -> Unit)?,
        onCacheMiss: () -> Unit = {},
    ): RecommendationResult {
        val request = recommendationRequestContext()
        val key = request.accountKey.menuKey(menu)
        val result = loadLiveRecommendations(request, limit, excludedChannelIds) {
            onCacheMiss()
            if (onBootstrap != null && key != null) {
                val snapshot = bestEffort { metadataCache.readMenuRecommendations(key) }
                if (snapshot != null && currentAccountKey() == request.accountKey) {
                    val visible = snapshot.streams.filterNot { it.channelId in excludedChannelIds }.take(limit)
                    if (visible.isNotEmpty()) onBootstrap(snapshot.copy(streams = visible))
                }
            }
        }
        if (currentAccountKey() != request.accountKey) {
            return RecommendationResult(emptyList(), RecommendationSource.UNAVAILABLE, request.auth.mode, isFailure = true)
        }
        if (key != null && !result.isFailure && !result.isCacheHit) {
            bestEffort { metadataCache.writeMenuRecommendations(key, result) }
        }
        return result
    }

    private suspend fun <T> bestEffort(block: suspend () -> T): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        debugFailure("Recommendation snapshot unavailable", error)
        null
    }

    private suspend fun loadLiveRecommendations(
        requestContext: RecommendationRequestContext,
        limit: Int,
        excludedChannelIds: Set<String>,
        onCacheMiss: suspend () -> Unit,
    ): RecommendationResult {
        val now = System.currentTimeMillis()
        val webSessionManager = (context.applicationContext as? XtraApp)
            ?.xtraModule?.twitchWebSessionManager
        val accountKey = requestContext.accountKey
        val cachedResult = cacheMutex.withLock {
            cache
                ?.takeIf { it.accountKey == accountKey && recommendationCacheIsFresh(now, it.expiresAt) }
                ?.let { entry ->
                    RecommendationResult(
                        streams = entry.recommendations
                            .filterNot { it.channelId in excludedChannelIds }
                            .take(limit),
                        source = entry.source,
                        authMode = entry.authMode,
                        isCacheHit = true,
                    )
                }
        }
        if (cachedResult != null && cachedResult.streams.size >= limit) {
            lastSource = cachedResult.source
            return cachedResult.also {
                debug("source=${it.source} auth=${it.authMode} cache-hit count=${it.streams.size}")
            }
        }
        onCacheMiss()
        if (cachedResult != null) {
            val fallbackStreams = loadFallbackRecommendations(
                requestContext = requestContext,
                limit = limit,
                excludedChannelIds = excludedChannelIds,
            )
            val result = resolveRecommendations(
                cachedResult.streams, fallbackStreams, excludedChannelIds, limit, cachedResult.authMode,
                cachedSource = cachedResult.source,
            )
            lastSource = result.source
            debug("source=${result.source} auth=${result.authMode} cache-supplement count=${result.streams.size}")
            return result
        }
        val auth = requestContext.auth
        debug("auth=${auth.mode} userBound=${auth.userId != null}")
        val personalized = if (auth is RecommendationAuth.Anonymous) {
            debug("PersonalSections skipped reason=missing-user-bound-private-credential")
            null
        } else {
            try {
                val headers = withContext(Dispatchers.IO) {
                    TwitchApiHelper.getPersonalizedRecommendationGQLHeaders(
                        context = context,
                        clientId = auth.clientId,
                        accessToken = auth.accessToken,
                        clientSessionId = recommendationClientSessionId,
                    )
                }
                if (webSessionManager?.isWebSessionActive() == true) {
                    // Do not delay a cache hit. Acquire only when the personalized
                    // authenticated request is actually about to be attempted.
                    webSessionManager.refreshGeckoGqlIdentity()
                }
                val response = graphQLRepository.loadPersonalSections(
                    requestContext.networkLibrary,
                    headers,
                )
                val graphqlErrorCount = (response["errors"] as? JsonArray)?.size ?: 0
                if (graphqlErrorCount > 0) {
                    debug("PersonalSections graphqlErrors=$graphqlErrorCount")
                    throw IllegalStateException("PersonalSections returned GraphQL errors")
                }
                val sections = ((response["data"] as? JsonObject)?.get("personalSections") as? JsonArray)
                val itemCount = sections.orEmpty().sumOf { section ->
                    (section as? JsonObject)?.let { (it["items"] as? JsonArray)?.size } ?: 0
                }
                debug("PersonalSections sections=${sections?.size ?: 0} items=$itemCount")
                parsePersonalSections(response)
                    .filter(::hasRenderableFeedImages)
                    .filterNot { it.channelId in excludedChannelIds }
                    .also { debug("PersonalSections parsed count=${it.size}") }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                debugFailure("PersonalSections failed; using fallback", error)
                null
            }
        }
        val fallbackStreams = if (personalized == null || personalized.size < limit) {
            debug(
                if (personalized.isNullOrEmpty()) {
                    "source=FALLBACK reason=${if (personalized == null) "personalized-error" else "personalized-empty"}"
                } else {
                    "source=FALLBACK reason=supplement-personalized count=${personalized.size}"
                },
            )
            loadFallbackRecommendations(
                requestContext = requestContext,
                limit = limit,
                excludedChannelIds = excludedChannelIds,
            )
        } else {
            emptyList()
        }
        val result = resolveRecommendations(personalized, fallbackStreams, excludedChannelIds, limit, auth.mode)
        lastSource = result.source
        debug("source=${result.source} auth=${result.authMode} count=${result.streams.size}")
        if (result.streams.isNotEmpty()) {
            publishCacheIfCurrent(
                requestAccountKey = accountKey,
                result = result,
            )
        }
        return result
    }

    private suspend fun loadFallbackRecommendations(
        requestContext: RecommendationRequestContext,
        limit: Int,
        excludedChannelIds: Set<String>,
    ): List<Stream>? = try {
        fallback(
            networkLibrary = requestContext.networkLibrary,
            headers = TwitchApiHelper.getPublicRecommendationGQLHeaders(
                context = context,
                clientSessionId = recommendationClientSessionId,
            ),
            limit = limit,
            excludedChannelIds = excludedChannelIds,
        )
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        debugFailure("Fallback recommendations failed", error)
        null
    }

    private suspend fun publishCacheIfCurrent(
        requestAccountKey: RecommendationAccountKey,
        result: RecommendationResult,
    ) {
        cacheMutex.withLock {
            // A request may finish after login/logout or account switching. Never
            // publish its result into the cache of the account that is current now.
            if (currentAccountKey() == requestAccountKey) {
                cache = RecommendationCache(
                    accountKey = requestAccountKey,
                    recommendations = result.streams,
                    source = result.source,
                    authMode = result.authMode,
                    expiresAt = System.currentTimeMillis() + RECOMMENDATIONS_CACHE_MILLIS,
                )
            } else {
                debug("cache publication skipped after account change")
            }
        }
    }

    private suspend fun currentAccountKey(): RecommendationAccountKey = recommendationRequestContext().accountKey

    private suspend fun recommendationRequestContext(): RecommendationRequestContext = withContext(Dispatchers.IO) {
        val officialSession = authSessionStore.read()
        val auth = recommendationAuthFor(
            officialUserId = officialSession?.userId,
            credential = officialSession?.let {
                authSessionStore.readPrivateGqlCredential(it.accessToken)
            },
        )
        RecommendationRequestContext(
            auth = auth,
            accountKey = RecommendationAccountKey(
                userId = officialSession?.userId ?: context.tokenPrefs().getString(C.USER_ID, null),
                username = officialSession?.login ?: context.tokenPrefs().getString(C.USERNAME, null),
                authMode = auth.mode,
                credentialIdentity = auth.accessToken?.hashCode(),
            ),
            networkLibrary = context.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
        )
    }

    private suspend fun fallback(
        networkLibrary: String?,
        headers: Map<String, String>,
        limit: Int,
        excludedChannelIds: Set<String>,
    ): List<Stream>? {
        val followedIds = localChannelFollowsRepository.getAll().mapNotNull { it.userId }.toSet() + excludedChannelIds
        val response = graphQLRepository.loadTopStreams(
            networkLibrary = networkLibrary,
            headers = headers,
            sort = "RELEVANCE",
            tags = null,
            languages = null,
            limit = (limit * 3).coerceAtMost(30),
            cursor = null,
        )
        val streams = response.recommendationStreams(followedIds, limit) ?: return null
        return streamCreatedAtHydrator.hydrateMissingCreatedAt(streams, networkLibrary, headers)
    }

    private fun debug(message: String) {
        if (BuildConfig.DEBUG) Log.d(LOG_TAG, message)
    }

    private fun debugFailure(message: String, error: Exception) {
        if (BuildConfig.DEBUG) {
            Log.w(LOG_TAG, "$message: ${error::class.simpleName}")
        }
    }

    private companion object {
        const val LOG_TAG = "FollowingRecommendations"
        const val RECOMMENDATIONS_CACHE_MILLIS = StreamFeedFreshnessPolicy.LIVE_STREAM_SOFT_TTL_MS
    }
}

internal fun recommendationCacheIsFresh(nowMs: Long, expiresAtMs: Long): Boolean = expiresAtMs > nowMs

private data class RecommendationCache(
    val accountKey: RecommendationAccountKey,
    val recommendations: List<Stream>,
    val source: RecommendationSource,
    val authMode: RecommendationAuthMode,
    val expiresAt: Long,
)

internal enum class RecommendationMenu { OVERVIEW, DISCOVER }

// Never persist credential identities. A partially identified account cannot use the guest slot.
internal fun RecommendationAccountKey.menuKey(menu: RecommendationMenu): String? {
    val owner = userId?.takeIf { it.isNotBlank() }
        ?: if (username.isNullOrBlank() && authMode == RecommendationAuthMode.ANONYMOUS) "guest" else return null
    return "${menu.name}:${authMode.name}:$owner"
}

internal data class RecommendationAccountKey(
    val userId: String?,
    val username: String?,
    val authMode: RecommendationAuthMode,
    val credentialIdentity: Int?,
)

data class RecommendationResult(
    val streams: List<Stream>,
    val source: RecommendationSource,
    val authMode: RecommendationAuthMode,
    val isCacheHit: Boolean = false,
    /** All attempted sources failed, rather than successfully returning no matches. */
    val isFailure: Boolean = false,
)

enum class RecommendationAuthMode {
    WEB,
    ANONYMOUS,
}

internal sealed interface RecommendationAuth {
    val mode: RecommendationAuthMode
    val userId: String?
    val clientId: String?
    val accessToken: String?

    data class Web(
        override val userId: String,
        override val clientId: String,
        override val accessToken: String,
    ) : RecommendationAuth {
        override val mode = RecommendationAuthMode.WEB
    }

    data object Anonymous : RecommendationAuth {
        override val mode = RecommendationAuthMode.ANONYMOUS
        override val userId: String? = null
        override val clientId: String? = null
        override val accessToken: String? = null
    }
}

private data class RecommendationRequestContext(
    val auth: RecommendationAuth,
    val accountKey: RecommendationAccountKey,
    val networkLibrary: String?,
)

internal fun recommendationAuthFor(
    officialUserId: String?,
    credential: PrivateGqlCredential?,
): RecommendationAuth {
    val matchingCredential = credential?.takeIf {
        !officialUserId.isNullOrBlank() && it.userId == officialUserId
    }
    return when (matchingCredential?.type) {
        PrivateGqlCredentialType.WEB -> RecommendationAuth.Web(
            userId = matchingCredential.userId,
            clientId = matchingCredential.clientId,
            accessToken = matchingCredential.accessToken,
        )
        null -> RecommendationAuth.Anonymous
    }
}

enum class RecommendationSource {
    PERSONALIZED,
    FALLBACK,
    UNAVAILABLE,
}

private fun hasRenderableFeedImages(stream: Stream): Boolean =
    !stream.channelImageURL.isNullOrBlank() && !stream.thumbnailURL.isNullOrBlank()

private fun StreamsResponse.Stream.toStream(): Stream? {
    val broadcaster = broadcaster ?: return null
    return Stream(
        id = id,
        channelId = broadcaster.id,
        channelLogin = broadcaster.login,
        channelName = broadcaster.displayName,
        channelImageURL = broadcaster.profileImageURL,
        gameId = game?.id,
        gameSlug = game?.slug,
        gameName = game?.displayName,
        title = title,
        thumbnailURL = previewImageURL,
        createdAt = createdAt,
        viewerCount = viewersCount,
        tags = freeformTags?.mapNotNull { it.name },
    )
}

internal fun StreamsResponse.recommendationStreams(excludedIds: Set<String>, limit: Int): List<Stream>? {
    val edges = data?.streams?.edges ?: return null
    val streams = edges.mapNotNull { it.node.toStream() }
        .filterNot { it.channelId in excludedIds }
        .filter(::hasRenderableFeedImages)
        .take(limit)
    // Partial GraphQL data is useful only if a card survives the shelf filters.
    return streams.takeUnless { it.isEmpty() && !errors.isNullOrEmpty() }
}

internal fun resolveRecommendations(
    primary: List<Stream>?,
    fallback: List<Stream>?,
    excludedChannelIds: Set<String>,
    limit: Int,
    authMode: RecommendationAuthMode,
    cachedSource: RecommendationSource? = null,
): RecommendationResult {
    val streams = (primary.orEmpty() + fallback.orEmpty())
        .filterNot { it.channelId in excludedChannelIds }
        .distinctBy { it.channelId ?: it.id }
        .take(limit)
    // An unsuccessful supplement cannot establish that the shelf really is empty.
    return RecommendationResult(
        streams = streams,
        source = recommendationSourceFor(
            primary.takeIf { cachedSource == null || cachedSource == RecommendationSource.PERSONALIZED },
            streams,
        ),
        authMode = authMode,
        isCacheHit = cachedSource != null && streams.isNotEmpty() && fallback.isNullOrEmpty(),
        isFailure = streams.isEmpty() && fallback == null,
    )
}

internal fun recommendationSourceFor(
    personalized: List<Stream>?,
    result: List<Stream>,
): RecommendationSource = when {
    result.isEmpty() -> RecommendationSource.UNAVAILABLE
    !personalized.isNullOrEmpty() -> RecommendationSource.PERSONALIZED
    else -> RecommendationSource.FALLBACK
}

internal fun parsePersonalSections(root: JsonObject): List<Stream> {
    return (root["data"] as? JsonObject)?.array("personalSections").orEmpty()
        .filterIsInstance<JsonObject>()
        .filter { it.string("type") == "RECOMMENDED_SECTION" }
        .flatMap { section ->
            section.array("items").filterIsInstance<JsonObject>().mapNotNull { itemObject ->
                val user = itemObject["user"] as? JsonObject ?: return@mapNotNull null
                val content = itemObject["content"] as? JsonObject ?: return@mapNotNull null
                if (content.string("__typename") != "Stream") return@mapNotNull null
                val streamId = content.string("id") ?: return@mapNotNull null
                val channelId = user.string("id") ?: return@mapNotNull null
                Stream(
                    id = streamId,
                    channelId = channelId,
                    channelLogin = user.string("login"),
                    channelName = user.string("displayName"),
                    channelImageURL = user.string("profileImageURL"),
                    gameId = (content["game"] as? JsonObject)?.string("id"),
                    gameSlug = (content["game"] as? JsonObject)?.string("slug"),
                    gameName = (content["game"] as? JsonObject)?.string("displayName"),
                    title = content.string("title"),
                    thumbnailURL = content.string("previewImageURL"),
                    createdAt = content.string("createdAt"),
                    viewerCount = (content["viewersCount"] as? JsonPrimitive)?.intOrNull,
                    tags = (content["freeformTags"] as? JsonArray)
                        ?.mapNotNull { (it as? JsonObject)?.string("name") },
                )
            }
        }
        .distinctBy { it.channelId ?: it.id }
}

private fun JsonObject.array(key: String): JsonArray = this[key] as? JsonArray ?: JsonArray(emptyList())

private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
