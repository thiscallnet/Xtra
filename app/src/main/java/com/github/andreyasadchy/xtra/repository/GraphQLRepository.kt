package com.github.andreyasadchy.xtra.repository

import android.annotation.SuppressLint
import android.net.http.HttpEngine
import android.util.Log
import com.apollographql.apollo.api.ApolloResponse
import com.apollographql.apollo.api.CustomScalarAdapters
import com.apollographql.apollo.api.Optional
import com.apollographql.apollo.api.Query
import com.apollographql.apollo.api.json.buildJsonString
import com.apollographql.apollo.api.json.jsonReader
import com.apollographql.apollo.api.json.writeObject
import com.apollographql.apollo.api.parseResponse
import com.github.andreyasadchy.xtra.graphql.BadgesQuery
import com.github.andreyasadchy.xtra.graphql.ClipQuery
import com.github.andreyasadchy.xtra.graphql.ClipUrlsQuery
import com.github.andreyasadchy.xtra.graphql.EmoteQuery
import com.github.andreyasadchy.xtra.graphql.GameBoxArtQuery
import com.github.andreyasadchy.xtra.graphql.GameClipsQuery
import com.github.andreyasadchy.xtra.graphql.GameQuery
import com.github.andreyasadchy.xtra.graphql.GameStreamsQuery
import com.github.andreyasadchy.xtra.graphql.GameVideosQuery
import com.github.andreyasadchy.xtra.graphql.SearchChannelsQuery
import com.github.andreyasadchy.xtra.graphql.SearchFreeformTagsQuery
import com.github.andreyasadchy.xtra.graphql.SearchGameTagsQuery
import com.github.andreyasadchy.xtra.graphql.SearchGamesQuery
import com.github.andreyasadchy.xtra.graphql.SearchStreamsQuery
import com.github.andreyasadchy.xtra.graphql.SearchVideosQuery
import com.github.andreyasadchy.xtra.graphql.SelfFollowingGameQuery
import com.github.andreyasadchy.xtra.graphql.SelfFollowingUserQuery
import com.github.andreyasadchy.xtra.graphql.StreamPlaybackAccessTokenQuery
import com.github.andreyasadchy.xtra.graphql.TagQuery
import com.github.andreyasadchy.xtra.graphql.TeamLiveMembersQuery
import com.github.andreyasadchy.xtra.graphql.TeamMembersQuery
import com.github.andreyasadchy.xtra.graphql.TeamQuery
import com.github.andreyasadchy.xtra.graphql.TopGamesQuery
import com.github.andreyasadchy.xtra.graphql.TopStreamsQuery
import com.github.andreyasadchy.xtra.graphql.UserScheduleQuery
import com.github.andreyasadchy.xtra.graphql.UserProfileConnectionQuery
import com.github.andreyasadchy.xtra.graphql.UserChatRulesQuery
import com.github.andreyasadchy.xtra.graphql.UserAboutQuery
import com.github.andreyasadchy.xtra.graphql.UserBadgesQuery
import com.github.andreyasadchy.xtra.graphql.UserChannelPageQuery
import com.github.andreyasadchy.xtra.graphql.UserChattersQuery
import com.github.andreyasadchy.xtra.graphql.UserCheerEmotesQuery
import com.github.andreyasadchy.xtra.graphql.UserClipsQuery
import com.github.andreyasadchy.xtra.graphql.UserEmotesQuery
import com.github.andreyasadchy.xtra.graphql.UserFollowedGamesQuery
import com.github.andreyasadchy.xtra.graphql.UserFollowedStreamsQuery
import com.github.andreyasadchy.xtra.graphql.UserFollowedUsersQuery
import com.github.andreyasadchy.xtra.graphql.UserFollowedVideosQuery
import com.github.andreyasadchy.xtra.graphql.UserMessageClickedQuery
import com.github.andreyasadchy.xtra.graphql.UserMessageClickedBasicQuery
import com.github.andreyasadchy.xtra.graphql.UserQuery
import com.github.andreyasadchy.xtra.graphql.UserResultIDQuery
import com.github.andreyasadchy.xtra.graphql.UserResultLoginQuery
import com.github.andreyasadchy.xtra.graphql.UserVideosQuery
import com.github.andreyasadchy.xtra.graphql.UsersLastBroadcastQuery
import com.github.andreyasadchy.xtra.graphql.UsersQuery
import com.github.andreyasadchy.xtra.graphql.UserOfflineImageQuery
import com.github.andreyasadchy.xtra.graphql.UsersStreamQuery
import com.github.andreyasadchy.xtra.graphql.UsersTypeQuery
import com.github.andreyasadchy.xtra.graphql.VideoCommentsQuery
import com.github.andreyasadchy.xtra.graphql.VideoMomentsQuery
import com.github.andreyasadchy.xtra.graphql.VideoPlaybackAccessTokenQuery
import com.github.andreyasadchy.xtra.graphql.VideoQuery
import com.github.andreyasadchy.xtra.graphql.type.BadgeImageSize
import com.github.andreyasadchy.xtra.graphql.type.BroadcastType
import com.github.andreyasadchy.xtra.graphql.type.ClipsPeriod
import com.github.andreyasadchy.xtra.graphql.type.Language
import com.github.andreyasadchy.xtra.graphql.type.StreamSort
import com.github.andreyasadchy.xtra.graphql.type.VideoSort
import com.github.andreyasadchy.xtra.model.gql.ClaimCommunityPointsResponse
import com.github.andreyasadchy.xtra.model.gql.ErrorResponse
import com.github.andreyasadchy.xtra.model.gql.channel.ChannelClipsResponse
import com.github.andreyasadchy.xtra.model.gql.channel.ChannelSuggestionsResponse
import com.github.andreyasadchy.xtra.model.gql.channel.ChannelVideosResponse
import com.github.andreyasadchy.xtra.model.gql.chat.BadgesResponse
import com.github.andreyasadchy.xtra.model.gql.chat.ChannelCheerEmotesResponse
import com.github.andreyasadchy.xtra.model.gql.chat.ChannelPointContextResponse
import com.github.andreyasadchy.xtra.model.gql.chat.ChannelPointRedemptionResponse
import com.github.andreyasadchy.xtra.model.gql.chat.EmoteCardResponse
import com.github.andreyasadchy.xtra.model.gql.chat.GlobalCheerEmotesResponse
import com.github.andreyasadchy.xtra.model.gql.chat.MakePredictionResponse
import com.github.andreyasadchy.xtra.model.gql.chat.ModeratorsResponse
import com.github.andreyasadchy.xtra.model.gql.chat.PollVoteResponse
import com.github.andreyasadchy.xtra.model.gql.chat.PinnedChatMessageResponse
import com.github.andreyasadchy.xtra.model.gql.chat.SendChatMessageResponse
import com.github.andreyasadchy.xtra.model.gql.chat.UserEmotesResponse
import com.github.andreyasadchy.xtra.model.gql.chat.VipsResponse
import com.github.andreyasadchy.xtra.model.gql.chat.WatchStreakResponse
import com.github.andreyasadchy.xtra.model.gql.chat.WatchStreakShareResponse
import com.github.andreyasadchy.xtra.model.gql.clip.ClipDataResponse
import com.github.andreyasadchy.xtra.model.gql.clip.ClipUrlsResponse
import com.github.andreyasadchy.xtra.model.gql.clip.ClipVideoResponse
import com.github.andreyasadchy.xtra.model.gql.followed.FollowedChannelsResponse
import com.github.andreyasadchy.xtra.model.gql.followed.FollowedGamesResponse
import com.github.andreyasadchy.xtra.model.gql.followed.FollowedStreamsResponse
import com.github.andreyasadchy.xtra.model.gql.followed.FollowedVideosResponse
import com.github.andreyasadchy.xtra.model.gql.game.GameClipsResponse
import com.github.andreyasadchy.xtra.model.gql.game.GameStreamsResponse
import com.github.andreyasadchy.xtra.model.gql.game.GameVideosResponse
import com.github.andreyasadchy.xtra.model.gql.game.GamesResponse
import com.github.andreyasadchy.xtra.model.gql.playlist.PlaybackAccessTokenResponse
import com.github.andreyasadchy.xtra.model.gql.search.SearchChannelsResponse
import com.github.andreyasadchy.xtra.model.gql.search.SearchGameTagsResponse
import com.github.andreyasadchy.xtra.model.gql.search.SearchGamesResponse
import com.github.andreyasadchy.xtra.model.gql.search.SearchStreamTagsResponse
import com.github.andreyasadchy.xtra.model.gql.search.SearchVideosResponse
import com.github.andreyasadchy.xtra.model.gql.schedule.StreamScheduleResponse
import com.github.andreyasadchy.xtra.model.gql.stream.StreamsResponse
import com.github.andreyasadchy.xtra.model.gql.stream.ViewerCountResponse
import com.github.andreyasadchy.xtra.model.gql.tag.TagResponse
import com.github.andreyasadchy.xtra.model.gql.video.VideoGamesResponse
import com.github.andreyasadchy.xtra.model.gql.video.VideoMessagesResponse
import com.github.andreyasadchy.xtra.model.gql.video.VideoMutedSegmentsResponse
import com.github.andreyasadchy.xtra.model.helix.chat.SendChatMessageResult
import com.github.andreyasadchy.xtra.model.VideoPosition
import com.github.andreyasadchy.xtra.model.ui.ChannelPointRewardRedemption
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsCategory
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsField
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsFieldKey
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsLogger
import com.github.andreyasadchy.xtra.diagnostics.diagnosticsRequestSucceeded
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsTransport
import com.github.andreyasadchy.xtra.repository.auth.TwitchWebSessionManager
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.NetworkInterferenceReporter
import com.github.andreyasadchy.xtra.util.NetworkUtils
import com.github.andreyasadchy.xtra.util.NetworkUtils.executeAsync
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Headers.Companion.toHeaders
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.buffer
import okio.source
import java.security.MessageDigest
import java.util.concurrent.ExecutorService
import kotlin.uuid.Uuid

internal fun optionalQueryString(value: String?): Optional<String?> =
    value
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.let { Optional.Present(it) }
        ?: Optional.Absent

private const val VIEWED_VIDEO_POSITIONS_PAGE_SIZE = 100
private const val VIEWED_VIDEO_POSITIONS_REFRESH_INTERVAL_MS = 5_000L

class GraphQLRepository(
    private val httpEngine: Lazy<HttpEngine?>,
    private val httpExecutor: Lazy<ExecutorService>,
    private val okHttpClient: Lazy<OkHttpClient>,
    private val json: Json,
    private val twitchWebSessionManager: TwitchWebSessionManager? = null,
    private val diagnosticsLogger: DiagnosticsLogger? = null,
) {

    private val _viewedVideoPositions = MutableStateFlow<Map<Long, Long>>(emptyMap())
    val viewedVideoPositions: StateFlow<Map<Long, Long>> = _viewedVideoPositions.asStateFlow()
    private val viewedVideoPositionsMutex = Mutex()
    private var viewedVideoPositionsLastRequestAtMs = 0L
    private var viewedVideoPositionsAuthorizationFingerprint: ByteArray? = null

    private val viewedVideosQuery = """
        query ViewedVideos(${'$'}first: Int!) {
          currentUser {
            viewedVideos(first: ${'$'}first) {
              edges {
                history { position }
                node { id }
              }
            }
          }
        }
    """.trimIndent()

    private val videoViewingHistoryQuery = """
        query VideoViewingHistory(${'$'}id: ID!) {
          video(id: ${'$'}id) {
            self { viewingHistory { position } }
          }
        }
    """.trimIndent()

    private val updateUserViewedVideoMutation = """
        mutation updateUserViewedVideo(${'$'}input: UpdateUserViewedVideoInput!) {
          updateUserViewedVideo(input: ${'$'}input) {
            video { id }
          }
        }
    """.trimIndent()

    fun observeVideoPositions(localPositions: Flow<List<VideoPosition>>): Flow<List<VideoPosition>> =
        combine(localPositions, viewedVideoPositions) { local, viewed ->
            val localIds = local.mapTo(HashSet<Long>()) { it.id }
            local.map { localPosition ->
                val position = viewed[localPosition.id] ?: localPosition.position
                VideoPosition(localPosition.id, position)
            } + viewed.mapNotNull { (id, position) ->
                if (id in localIds) null else VideoPosition(id, position)
            }
        }

    /** Loads Twitch's private current-user viewing history. Failures keep the last valid result. */
    suspend fun refreshViewedVideoPositions(networkLibrary: String?, headers: Map<String, String>) {
        val authorizationFingerprint = headers[C.HEADER_TOKEN]
            ?.takeIf { it.isNotBlank() }
            ?.toByteArray(Charsets.UTF_8)
            ?.let { MessageDigest.getInstance("SHA-256").digest(it) }
        if (authorizationFingerprint == null) {
            viewedVideoPositionsMutex.withLock {
                _viewedVideoPositions.value = emptyMap()
                viewedVideoPositionsLastRequestAtMs = 0L
                viewedVideoPositionsAuthorizationFingerprint = null
            }
            return
        }

        viewedVideoPositionsMutex.withLock {
            if (viewedVideoPositionsAuthorizationFingerprint?.contentEquals(authorizationFingerprint) != true) {
                _viewedVideoPositions.value = emptyMap()
                viewedVideoPositionsLastRequestAtMs = 0L
                viewedVideoPositionsAuthorizationFingerprint = authorizationFingerprint
            }
            val nowMs = System.nanoTime() / 1_000_000L
            if (viewedVideoPositionsLastRequestAtMs > 0L &&
                nowMs - viewedVideoPositionsLastRequestAtMs < VIEWED_VIDEO_POSITIONS_REFRESH_INTERVAL_MS
            ) return
            viewedVideoPositionsLastRequestAtMs = nowMs
            try {
                val body = buildJsonObject {
                    put("operationName", "ViewedVideos")
                    put("query", viewedVideosQuery)
                    putJsonObject("variables") {
                        put("first", VIEWED_VIDEO_POSITIONS_PAGE_SIZE)
                    }
                }.toString()
                val root = json.parseToJsonElement(sendPersistedQuery(networkLibrary, headers, body)).jsonObject
                val errors = root["errors"] as? JsonArray
                if (!errors.isNullOrEmpty()) return
                val currentUser = root["data"]?.jsonObject?.get("currentUser")
                    ?.takeUnless { it is JsonNull }
                    ?.jsonObject
                    ?: return
                val edges = currentUser["viewedVideos"]?.jsonObject?.get("edges") as? JsonArray ?: return
                _viewedVideoPositions.value = edges.mapNotNull { edge ->
                    val edgeObject = edge as? JsonObject ?: return@mapNotNull null
                    val node = edgeObject["node"] as? JsonObject ?: return@mapNotNull null
                    val id = (node["id"] as? JsonPrimitive)?.content?.toLongOrNull()
                        ?: return@mapNotNull null
                    val history = edgeObject["history"] as? JsonObject ?: return@mapNotNull null
                    val positionMs = (history["position"] as? JsonPrimitive)
                        ?.intOrNull?.takeIf { it >= 0 }?.toLong()?.times(1_000L)
                        ?: return@mapNotNull null
                    id to positionMs
                }.toMap()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // The private endpoint is optional; keep the last successful history on failure.
            }
        }
    }

    /** Reads one video's private current-user history, including videos outside the list page. */
    suspend fun loadVideoViewingHistoryPosition(
        networkLibrary: String?,
        headers: Map<String, String>,
        videoId: String,
    ): Long? {
        if (headers[C.HEADER_TOKEN].isNullOrBlank()) return null
        return try {
            val body = buildJsonObject {
                put("operationName", "VideoViewingHistory")
                put("query", videoViewingHistoryQuery)
                putJsonObject("variables") {
                    put("id", videoId)
                }
            }.toString()
            val root = json.parseToJsonElement(sendPersistedQuery(networkLibrary, headers, body)).jsonObject
            val errors = root["errors"] as? JsonArray
            if (!errors.isNullOrEmpty()) return null
            root["data"]?.jsonObject?.get("video")
                ?.takeUnless { it is JsonNull }
                ?.jsonObject
                ?.get("self")
                ?.takeUnless { it is JsonNull }
                ?.jsonObject
                ?.get("viewingHistory")
                ?.takeUnless { it is JsonNull }
                ?.jsonObject
                ?.get("position")
                ?.jsonPrimitive?.intOrNull
                ?.takeIf { it >= 0 }
                ?.toLong()
                ?.times(1_000L)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
    }

    /** Writes the current viewer's resume position using Twitch's player mutation. */
    suspend fun updateVideoViewingHistoryPosition(
        networkLibrary: String?,
        headers: Map<String, String>,
        userId: String?,
        videoId: String,
        positionSeconds: Int,
        videoType: String,
    ): Boolean {
        val token = headers[C.HEADER_TOKEN]?.takeIf(String::isNotBlank) ?: return false
        if (userId.isNullOrBlank() || videoId.isBlank() || positionSeconds < 0 ||
            videoType !in setOf("LIVE", "VOD")
        ) return false

        return try {
            val body = buildJsonObject {
                put("operationName", "updateUserViewedVideo")
                put("query", updateUserViewedVideoMutation)
                putJsonObject("variables") {
                    putJsonObject("input") {
                        put("userID", userId)
                        put("position", positionSeconds)
                        put("videoID", videoId)
                        put("videoType", videoType)
                    }
                }
            }.toString()
            val root = json.parseToJsonElement(sendPersistedQuery(networkLibrary, headers, body)).jsonObject
            val errors = root["errors"] as? JsonArray
            val data = root["data"] as? JsonObject
            val updateResultPresent = data?.containsKey("updateUserViewedVideo") == true
            val updatedVideo = data
                ?.get("updateUserViewedVideo")
                ?.takeUnless { it is JsonNull }
                ?.jsonObject
                ?.get("video")
                ?.takeUnless { it is JsonNull }
            // Twitch returns a nullable video for live broadcasts. The site awaits this
            // mutation and treats GraphQL errors as failure, so require the result field
            // but do not require the nested video object to be non-null.
            val updated = errors.isNullOrEmpty() && updateResultPresent
            if (!updated && com.github.andreyasadchy.xtra.BuildConfig.DEBUG) {
                val errorCodes = errors?.mapNotNull { error ->
                    (error as? JsonObject)?.get("extensions")
                        ?.let { it as? JsonObject }
                        ?.get("code")
                        ?.let { it as? JsonPrimitive }
                        ?.content
                }.orEmpty().distinct()
                Log.w(
                    "TwitchViewingProgress",
                    if (errors.isNullOrEmpty()) {
                        "update response did not include updateUserViewedVideo dataKeys=${data?.keys?.joinToString().orEmpty()}"
                    } else {
                        "update rejected graphqlErrors=${errors.size} codes=${errorCodes.ifEmpty { listOf("unspecified") }.joinToString()}"
                    },
                )
            }
            if (updated && videoType == "VOD") {
                videoId.toLongOrNull()?.let { id ->
                    val authorizationFingerprint = MessageDigest.getInstance("SHA-256")
                        .digest(token.toByteArray(Charsets.UTF_8))
                    viewedVideoPositionsMutex.withLock {
                        if (viewedVideoPositionsAuthorizationFingerprint
                                ?.contentEquals(authorizationFingerprint) != true
                        ) {
                            _viewedVideoPositions.value = emptyMap()
                            viewedVideoPositionsLastRequestAtMs = 0L
                            viewedVideoPositionsAuthorizationFingerprint = authorizationFingerprint
                        }
                        _viewedVideoPositions.value = _viewedVideoPositions.value +
                                (id to positionSeconds.toLong() * 1_000L)
                    }
                }
            }
            updated
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (com.github.andreyasadchy.xtra.BuildConfig.DEBUG) {
                Log.w("TwitchViewingProgress", "update request failed type=$videoType error=${error.javaClass.simpleName}")
            }
            false
        }
    }

    private val watchStreakQuery = """
        query RewardList(${'$'}channelID: ID!, ${'$'}shouldIncludeAllSuspendedStreaks: Boolean = false) {
            channel(id: ${'$'}channelID) {
                self {
                    watchStreakMilestone(shouldIncludeAllSuspendedStreaks: ${'$'}shouldIncludeAllSuspendedStreaks) {
                        watchStreakMilestone {
                            id
                            value
                            shareStatus
                        }
                        watchStreakThreshold
                        watchStreakCopoBonus
                    }
                }
            }
        }
    """.trimIndent()

    private val pinnedChatMessagesQuery = """
        query PinnedChatMessages(${'$'}channelId: ID!) {
            channel(id: ${'$'}channelId) {
                pinnedChatMessages {
                    edges {
                        node {
                            id
                            startsAt
                            endsAt
                            pinnedBy {
                                id
                                displayName
                                login
                                chatColor
                                displayBadges(channelID: ${'$'}channelId) {
                                    imageURL(size: QUADRUPLE)
                                    setID
                                    title
                                    version
                                }
                            }
                                pinnedMessage {
                                    sentAt
                                    sender {
                                        id
                                        displayName
                                        login
                                        chatColor
                                        displayBadges(channelID: ${'$'}channelId) {
                                            imageURL(size: QUADRUPLE)
                                            setID
                                            title
                                            version
                                        }
                                    }
                                content {
                                    text
                                }
                            }
                        }
                    }
                }
            }
        }
    """.trimIndent()

    private val channelPointRedemptionMutation = """
        mutation RedeemCommunityPointsCustomReward(${'$'}input: RedeemCommunityPointsCustomRewardInput!) {
            redeemCommunityPointsCustomReward(input: ${'$'}input) {
                error { code }
            }
        }
    """.trimIndent()

    private val randomSubscriberEmoteRedemptionMutation = """
        mutation UnlockRandomSubscriberEmote(${'$'}input: UnlockRandomSubscriberEmoteInput!) {
            unlockRandomSubscriberEmote(input: ${'$'}input) {
                error { code }
            }
        }
    """.trimIndent()

    private val chosenSubscriberEmoteRedemptionMutation = """
        mutation UnlockChosenSubscriberEmote(${'$'}input: UnlockChosenSubscriberEmoteInput!) {
            unlockChosenSubscriberEmote(input: ${'$'}input) {
                error { code }
            }
        }
    """.trimIndent()

    private val chosenModifiedSubscriberEmoteRedemptionMutation = """
        mutation UnlockChosenModifiedSubscriberEmote(${'$'}input: UnlockChosenModifiedSubscriberEmoteInput!) {
            unlockChosenModifiedSubscriberEmote(input: ${'$'}input) {
                error { code }
            }
        }
    """.trimIndent()

    private val subscriberModeMessageRedemptionMutation = """
        mutation SendChatMessageThroughSubscriberMode(${'$'}input: SendChatMessageThroughSubscriberModeInput!) {
            sendChatMessageThroughSubscriberMode(input: ${'$'}input) {
                error { code }
            }
        }
    """.trimIndent()

    private val highlightedMessageRedemptionMutation = """
        mutation SendHighlightedChatMessage(${'$'}input: SendHighlightedChatMessageInput!) {
            sendHighlightedChatMessage(input: ${'$'}input) {
                error { code }
            }
        }
    """.trimIndent()

    /**
     * Twitch's website uses this query for channel schedules. Helix returns 404
     * for channels whose schedules are still visible on the website. Use
     * nextSegment because segments(relativeDate:) is limited to one week.
     */
    private val streamScheduleQuery = """
        query StreamSchedule(${'$'}login: String!) {
            user(login: ${'$'}login) {
                id
                bannerImageURL
                channel {
                    id
                    schedule {
                        nextSegment {
                            id
                            title
                            startAt
                            endAt
                            isCancelled
                            cancelledUntil
                            repeatEndsAfterCount
                            categories { name }
                        }
                    }
                }
            }
        }
    """.trimIndent()

    private suspend fun <T: Query.Data> sendQuery(networkLibrary: String?, headers: Map<String, String>, query: Query<T>): ApolloResponse<T> {
        val body = buildJsonString {
            query.apply {
                writeObject {
                    name("variables")
                    writeObject {
                        serializeVariables(this, CustomScalarAdapters.Empty, false)
                    }
                    name("query")
                    value(document().replaceFirst(name(), "null"))
                }
            }
        }
        val response = executeGqlRequest(
            networkLibrary,
            headers,
            query.name(),
            body,
            validateResponse = if (diagnosticsLogger?.isEnabled == true) {
                { responseBody ->
                    val parsed = responseBody.byteInputStream().source().buffer().jsonReader().use {
                        query.parseResponse(it)
                    }
                    parsed.exception?.let { throw it }
                    if (parsed.data == null && parsed.errors.isNullOrEmpty()) {
                        throw IllegalStateException("Apollo response contained neither data nor GraphQL errors")
                    }
                }
            } else null,
        )
        return response.body.byteInputStream().source().buffer().jsonReader().use {
            query.parseResponse(it)
        }
    }

    private suspend fun sendPersistedQuery(
        networkLibrary: String?,
        headers: Map<String, String>,
        body: String,
    ): String {
        return executeGqlRequest(
            networkLibrary,
            headers,
            diagnosticsOperation(body),
            body,
            validateResponse = if (diagnosticsLogger?.isEnabled == true) {
                { responseBody -> json.parseToJsonElement(responseBody).jsonObject }
            } else null,
        ).body
    }

    private data class GqlHttpResponse(val statusCode: Int, val body: String)

    private suspend fun executeGqlRequest(
        networkLibrary: String?,
        headers: Map<String, String>,
        operationName: String,
        body: String,
        validateResponse: ((String) -> Unit)? = null,
    ): GqlHttpResponse {
        val logger = diagnosticsLogger
        val authenticated = isAuthenticatedGeckoRequest(headers)
        val token = if (logger?.isEnabled == true) {
            logger.beginRequest(
                category = DiagnosticsCategory.GQL,
                transport = DiagnosticsTransport.GQL,
                operation = operationName,
                fields = buildList {
                    networkLibrary?.let {
                        add(DiagnosticsField(DiagnosticsFieldKey.NETWORK_LIBRARY, it))
                    }
                    add(DiagnosticsField(DiagnosticsFieldKey.REQUEST_BYTES, body.toByteArray().size.toString()))
                    add(DiagnosticsField(DiagnosticsFieldKey.AUTHENTICATED, authenticated.toString()))
                },
            )
        } else null
        return try {
            val response = if (authenticated) {
                sendIntegrityProtectedQuery(
                    networkLibrary = networkLibrary,
                    fallbackHeaders = headers,
                    body = body,
                    operationName = operationName,
                    correlationId = token?.correlationId,
                    onRetry = { logger?.retryRequest(token) },
                )
            } else {
                sendRawPersistedQuery(networkLibrary, headers, body)
            }
            val graphQlError = token != null && hasGraphQlErrors(response.body)
            val malformedResponse = token != null && !isJsonObject(response.body)
            if (token != null && !graphQlError && !malformedResponse) {
                try {
                    validateResponse?.invoke(response.body)
                } catch (error: Throwable) {
                    if (error is CancellationException) throw error
                    logger?.finishRequest(
                        token,
                        successful = false,
                        httpStatus = response.statusCode,
                        code = DIAGNOSTICS_RESPONSE_DECODE_ERROR_CODE,
                        fields = diagnosticsResponseFields(response.body),
                    )
                    throw error
                }
            }
            logger?.finishRequest(
                token,
                successful = diagnosticsRequestSucceeded(response.statusCode, graphQlError, malformedResponse),
                httpStatus = response.statusCode,
                code = when {
                    graphQlError -> "graphql_error"
                    malformedResponse -> "response_parse_error"
                    else -> null
                },
                fields = token?.let { diagnosticsResponseFields(response.body) }.orEmpty(),
            )
            response
        } catch (error: CancellationException) {
            logger?.failRequest(token, "cancelled")
            throw error
        } catch (error: Throwable) {
            NetworkInterferenceReporter.report("gql.twitch.tv", error)
            logger?.failRequest(
                token,
                diagnosticsErrorCode(error),
                fields = listOf(DiagnosticsField(DiagnosticsFieldKey.STATE, "transport_failure")),
            )
            throw error
        }
    }

    private fun diagnosticsResponseFields(body: String): List<DiagnosticsField> = buildList {
        add(DiagnosticsField(DiagnosticsFieldKey.RESPONSE_BYTES, body.toByteArray().size.toString()))
        runCatching {
            json.parseToJsonElement(body).jsonObject["errors"]
                ?.let { errors ->
                    if (errors is kotlinx.serialization.json.JsonArray) {
                        add(DiagnosticsField(DiagnosticsFieldKey.ERROR_COUNT, errors.size.toString()))
                    }
                }
        }
    }

    private fun diagnosticsOperation(body: String): String {
        if (diagnosticsLogger?.isEnabled != true) return "GQL"
        return runCatching {
            json.parseToJsonElement(body).jsonObject["operationName"]?.jsonPrimitive?.content
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "GQL"
    }

    private suspend fun sendRawPersistedQuery(networkLibrary: String?, headers: Map<String, String>, body: String): GqlHttpResponse = withContext(Dispatchers.IO) {
        val url = "https://gql.twitch.tv/gql"
        when {
            networkLibrary == C.HTTP_ENGINE && httpEngine.value != null -> @SuppressLint("NewApi") {
                val response = suspendCancellableCoroutine { continuation ->
                    val timeout = NetworkUtils.HttpEngineTimeout()
                    val request = httpEngine.value!!.newUrlRequestBuilder(
                        url,
                        httpExecutor.value,
                        NetworkUtils.ByteArrayUrlCallback(continuation, timeout)
                    ).apply {
                        headers.forEach { addHeader(it.key, it.value) }
                        addHeader("Content-Type", "application/json")
                        setUploadDataProvider(NetworkUtils.ByteArrayUploadProvider(body.toByteArray()), httpExecutor.value)
                    }.build()
                    timeout.start(request, continuation)
                    request.start()
                    continuation.invokeOnCancellation {
                        request.cancel()
                        timeout.stop()
                    }
                }
                GqlHttpResponse(response.info.httpStatusCode, response.body.decodeToString())
            }
            else -> {
                okHttpClient.value.newCall(Request.Builder().apply {
                    url(url)
                    headers(headers.toHeaders())
                    header("Content-Type", "application/json")
                    post(body.toRequestBody())
                }.build()).executeAsync().use { response ->
                    GqlHttpResponse(response.code, response.body.string())
                }
            }
        }
    }

    private suspend fun sendIntegrityProtectedQuery(
        networkLibrary: String?,
        fallbackHeaders: Map<String, String>,
        body: String,
        operationName: String,
        correlationId: String?,
        onRetry: () -> Unit,
    ): GqlHttpResponse {
        val manager = twitchWebSessionManager
        return manager?.executeIntegrityAwareGql(
            fallbackHeaders = fallbackHeaders,
            isFailedIntegrityCheck = { response -> hasFailedIntegrityCheck(response.body) },
            send = { requestHeaders -> sendRawPersistedQuery(networkLibrary, requestHeaders, body) },
            diagnosticsOperation = operationName,
            diagnosticsCorrelationId = correlationId,
            onRetry = onRetry,
        ) ?: sendRawPersistedQuery(networkLibrary, fallbackHeaders, body)
    }

    private fun isAuthenticatedGeckoRequest(headers: Map<String, String>): Boolean {
        val authorization = headers[C.HEADER_TOKEN] ?: return false
        return authorization.startsWith("OAuth ", ignoreCase = true) &&
            twitchWebSessionManager?.isWebSessionActive() == true
    }

    private fun hasFailedIntegrityCheck(response: String): Boolean = runCatching {
        json.decodeFromString<ErrorResponse>(response).errors
            ?.any { it.message?.trim()?.equals(C.FAILED_INTEGRITY_CHECK, ignoreCase = true) == true } == true
    }.getOrDefault(false)

    private fun hasGraphQlErrors(response: String): Boolean = runCatching {
        json.parseToJsonElement(response).jsonObject["errors"]?.let { errors ->
            errors is kotlinx.serialization.json.JsonArray && errors.isNotEmpty()
        } == true
    }.getOrDefault(false)

    private fun isJsonObject(response: String): Boolean = runCatching {
        json.parseToJsonElement(response).jsonObject
        true
    }.getOrDefault(false)

    private fun diagnosticsErrorCode(error: Throwable): String = when {
        error is MissingAuthenticationException -> "authentication_required"
        NetworkInterferenceReporter.isDnsResolutionFailure(error) -> "dns_resolution_failed"
        error is java.io.IOException -> "io_error"
        else -> "request_failed"
    }

    suspend fun executeRawOperation(
        networkLibrary: String?,
        headers: Map<String, String>,
        operationName: String,
        query: String,
        variables: JsonObject = buildJsonObject {},
    ): JsonObject = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("operationName", operationName)
            put("query", query)
            put("variables", variables)
        }.toString()
        json.parseToJsonElement(sendPersistedQuery(networkLibrary, headers, body)).jsonObject
    }

    suspend fun loadDropsInventory(
        networkLibrary: String?,
        headers: Map<String, String>,
    ): String = withContext(Dispatchers.IO) {
        sendDropsPersistedQuery(
            networkLibrary,
            headers,
            TwitchGqlOperations.DROPS_INVENTORY_NAME,
            TwitchGqlOperations.DROPS_INVENTORY_HASH,
            buildJsonObject { put("fetchRewardCampaigns", false) },
        )
    }

    suspend fun loadDropsDashboard(
        networkLibrary: String?,
        headers: Map<String, String>,
    ): String = withContext(Dispatchers.IO) {
        sendDropsPersistedQuery(
            networkLibrary,
            headers,
            TwitchGqlOperations.DROPS_DASHBOARD_NAME,
            TwitchGqlOperations.DROPS_DASHBOARD_HASH,
            buildJsonObject { put("fetchRewardCampaigns", false) },
        )
    }

    suspend fun loadAvailableDrops(
        networkLibrary: String?,
        headers: Map<String, String>,
        channelId: String,
    ): String = withContext(Dispatchers.IO) {
        require(channelId.isNotBlank()) { "channelId is required" }
        sendDropsPersistedQuery(
            networkLibrary,
            headers,
            TwitchGqlOperations.AVAILABLE_DROPS_NAME,
            TwitchGqlOperations.AVAILABLE_DROPS_HASH,
            buildJsonObject { put("channelID", channelId) },
        )
    }

    suspend fun loadCurrentDrop(
        networkLibrary: String?,
        headers: Map<String, String>,
        channelId: String,
    ): String = withContext(Dispatchers.IO) {
        require(channelId.isNotBlank()) { "channelId is required" }
        sendDropsPersistedQuery(
            networkLibrary,
            headers,
            TwitchGqlOperations.CURRENT_DROP_NAME,
            TwitchGqlOperations.CURRENT_DROP_HASH,
            buildJsonObject {
                put("channelID", channelId)
                // DropCurrentSessionContext currently requires this variable but ignores its value.
                put("channelLogin", "")
            },
        )
    }

    suspend fun loadDropCampaignDetails(
        networkLibrary: String?,
        headers: Map<String, String>,
        userId: String,
        dropId: String,
    ): String = withContext(Dispatchers.IO) {
        require(dropId.isNotBlank()) { "dropId is required" }
        sendDropsPersistedQuery(
            networkLibrary,
            headers,
            TwitchGqlOperations.DROP_CAMPAIGN_DETAILS_NAME,
            TwitchGqlOperations.DROP_CAMPAIGN_DETAILS_HASH,
            buildJsonObject {
                // This persisted operation resolves user(id: $channelLogin), despite the variable name.
                put("channelLogin", userId)
                put("dropID", dropId)
            },
        )
    }

    suspend fun claimDrop(
        networkLibrary: String?,
        headers: Map<String, String>,
        dropInstanceId: String,
    ): String = withContext(Dispatchers.IO) {
        require(dropInstanceId.isNotBlank()) {
            "dropInstanceId is required"
        }

        sendDropsPersistedQuery(
            networkLibrary,
            headers,
            TwitchGqlOperations.CLAIM_DROP_NAME,
            TwitchGqlOperations.CLAIM_DROP_HASH,
            buildJsonObject {
                putJsonObject("input") {
                    put("dropInstanceID", dropInstanceId)
                }
            },
        )
    }

    private suspend fun sendDropsPersistedQuery(
        networkLibrary: String?,
        headers: Map<String, String>,
        operationName: String,
        hash: String,
        variables: JsonObject,
    ): String {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", hash)
                    put("version", 1)
                }
            }
            put("operationName", operationName)
            put("variables", variables)
        }.toString()
        return sendPersistedQuery(networkLibrary, headers, body)
    }

    suspend fun loadQueryBadges(networkLibrary: String?, headers: Map<String, String>, quality: BadgeImageSize): ApolloResponse<BadgesQuery.Data> = withContext(Dispatchers.IO) {
        val query = BadgesQuery(Optional.Present(quality))
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQueryClip(networkLibrary: String?, headers: Map<String, String>, slug: String): ApolloResponse<ClipQuery.Data> = withContext(Dispatchers.IO) {
        val query = ClipQuery(slug)
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQueryClipUrls(networkLibrary: String?, headers: Map<String, String>, slug: String): ApolloResponse<ClipUrlsQuery.Data> = withContext(Dispatchers.IO) {
        val query = ClipUrlsQuery(slug)
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQueryEmote(networkLibrary: String?, headers: Map<String, String>, id: String): ApolloResponse<EmoteQuery.Data> = withContext(Dispatchers.IO) {
        val query = EmoteQuery(id)
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQueryGame(networkLibrary: String?, headers: Map<String, String>, id: String? = null, slug: String? = null, name: String? = null): ApolloResponse<GameQuery.Data> = withContext(Dispatchers.IO) {
        val query = GameQuery(
            id = if (!id.isNullOrBlank()) Optional.Present(id) else Optional.Absent,
            slug = if (!slug.isNullOrBlank()) Optional.Present(slug) else Optional.Absent,
            name = if (!name.isNullOrBlank()) Optional.Present(name) else Optional.Absent,
        )
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQueryGameBoxArt(networkLibrary: String?, headers: Map<String, String>, id: String? = null, name: String? = null): ApolloResponse<GameBoxArtQuery.Data> = withContext(Dispatchers.IO) {
        val query = GameBoxArtQuery(
            id = if (!id.isNullOrBlank()) Optional.Present(id) else Optional.Absent,
            name = if (!name.isNullOrBlank()) Optional.Present(name) else Optional.Absent,
        )
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQueryGameClips(networkLibrary: String?, headers: Map<String, String>, id: String?, slug: String?, name: String?, languages: List<Language>?, period: ClipsPeriod?, first: Int?, after: String?): ApolloResponse<GameClipsQuery.Data> = withContext(Dispatchers.IO) {
        val query = GameClipsQuery(
            id = if (!id.isNullOrBlank()) Optional.Present(id) else Optional.Absent,
            slug = if (!slug.isNullOrBlank()) Optional.Present(slug) else Optional.Absent,
            name = if (!name.isNullOrBlank()) Optional.Present(name) else Optional.Absent,
            languages = Optional.Present(languages),
            period = Optional.Present(period),
            first = Optional.Present(first),
            after = Optional.Present(after),
        )
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQueryGameStreams(networkLibrary: String?, headers: Map<String, String>, id: String?, slug: String?, name: String?, sort: StreamSort?, tags: List<String>?, languages: List<Language>?, first: Int?, after: String?): ApolloResponse<GameStreamsQuery.Data> = withContext(Dispatchers.IO) {
        val query = GameStreamsQuery(
            id = if (!id.isNullOrBlank()) Optional.Present(id) else Optional.Absent,
            slug = if (!slug.isNullOrBlank()) Optional.Present(slug) else Optional.Absent,
            name = if (!name.isNullOrBlank()) Optional.Present(name) else Optional.Absent,
            sort = Optional.Present(sort),
            tags = Optional.Present(tags),
            languages = Optional.Present(languages),
            first = Optional.Present(first),
            after = Optional.Present(after),
        )
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQueryGameVideos(networkLibrary: String?, headers: Map<String, String>, id: String?, slug: String?, name: String?, languages: List<String>?, sort: VideoSort?, type: List<BroadcastType>?, first: Int?, after: String?): ApolloResponse<GameVideosQuery.Data> = withContext(Dispatchers.IO) {
        val query = GameVideosQuery(
            id = if (!id.isNullOrBlank()) Optional.Present(id) else Optional.Absent,
            slug = if (!slug.isNullOrBlank()) Optional.Present(slug) else Optional.Absent,
            name = if (!name.isNullOrBlank()) Optional.Present(name) else Optional.Absent,
            languages = Optional.Present(languages),
            sort = Optional.Present(sort),
            type = Optional.Present(type),
            first = Optional.Present(first),
            after = Optional.Present(after),
        )
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQuerySearchChannels(networkLibrary: String?, headers: Map<String, String>, query: String, first: Int?, after: String?): ApolloResponse<SearchChannelsQuery.Data> = withContext(Dispatchers.IO) {
        val query = SearchChannelsQuery(
            query = query,
            first = Optional.Present(first),
            after = Optional.Present(after),
        )
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQuerySearchFreeformTags(networkLibrary: String?, headers: Map<String, String>, query: String, first: Int?): ApolloResponse<SearchFreeformTagsQuery.Data> = withContext(Dispatchers.IO) {
        val query = SearchFreeformTagsQuery(
            query = query,
            first = Optional.Present(first),
        )
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQuerySearchGames(networkLibrary: String?, headers: Map<String, String>, query: String, first: Int?, after: String?): ApolloResponse<SearchGamesQuery.Data> = withContext(Dispatchers.IO) {
        val query = SearchGamesQuery(
            query = query,
            first = Optional.Present(first),
            after = Optional.Present(after),
        )
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQuerySearchGameTags(networkLibrary: String?, headers: Map<String, String>, query: String, first: Int?): ApolloResponse<SearchGameTagsQuery.Data> = withContext(Dispatchers.IO) {
        val query = SearchGameTagsQuery(
            query = query,
            first = Optional.Present(first),
        )
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQuerySearchStreams(networkLibrary: String?, headers: Map<String, String>, query: String, first: Int?, after: String?): ApolloResponse<SearchStreamsQuery.Data> = withContext(Dispatchers.IO) {
        val query = SearchStreamsQuery(
            query = query,
            first = Optional.Present(first),
            after = Optional.Present(after),
        )
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQuerySearchVideos(networkLibrary: String?, headers: Map<String, String>, query: String, first: Int?, after: String?): ApolloResponse<SearchVideosQuery.Data> = withContext(Dispatchers.IO) {
        val query = SearchVideosQuery(
            query = query,
            first = Optional.Present(first),
            after = Optional.Present(after),
        )
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQueryFollowingGame(networkLibrary: String?, headers: Map<String, String>, id: String? = null, slug: String? = null, name: String? = null): ApolloResponse<SelfFollowingGameQuery.Data> = withContext(Dispatchers.IO) {
        val query = SelfFollowingGameQuery(
            id = if (!id.isNullOrBlank()) Optional.Present(id) else Optional.Absent,
            slug = if (!slug.isNullOrBlank()) Optional.Present(slug) else Optional.Absent,
            name = if (!name.isNullOrBlank()) Optional.Present(name) else Optional.Absent,
        )
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQueryFollowingUser(networkLibrary: String?, headers: Map<String, String>, id: String?, login: String?): ApolloResponse<SelfFollowingUserQuery.Data> = withContext(Dispatchers.IO) {
        val query = SelfFollowingUserQuery(
            id = if (!id.isNullOrBlank()) Optional.Present(id) else Optional.Absent,
            login = if (!login.isNullOrBlank()) Optional.Present(login) else Optional.Absent,
        )
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQueryStreamPlaybackAccessToken(networkLibrary: String?, headers: Map<String, String>, login: String, platform: String, playerType: String): ApolloResponse<StreamPlaybackAccessTokenQuery.Data> = withContext(Dispatchers.IO) {
        val query = StreamPlaybackAccessTokenQuery(login, platform, playerType)
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQueryTag(networkLibrary: String?, headers: Map<String, String>, id: String): ApolloResponse<TagQuery.Data> = withContext(Dispatchers.IO) {
        val query = TagQuery(
            id = id
        )
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQueryTeam(networkLibrary: String?, headers: Map<String, String>, name: String): ApolloResponse<TeamQuery.Data> = withContext(Dispatchers.IO) {
        val query = TeamQuery(
            name = name,
        )
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQueryTeamLiveMembers(networkLibrary: String?, headers: Map<String, String>, name: String, first: Int?, after: String?): ApolloResponse<TeamLiveMembersQuery.Data> = withContext(Dispatchers.IO) {
        val query = TeamLiveMembersQuery(
            name = name,
            first = Optional.Present(first),
            after = Optional.Present(after),
        )
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQueryTeamMembers(networkLibrary: String?, headers: Map<String, String>, name: String, first: Int?, after: String?): ApolloResponse<TeamMembersQuery.Data> = withContext(Dispatchers.IO) {
        val query = TeamMembersQuery(
            name = name,
            first = Optional.Present(first),
            after = Optional.Present(after),
        )
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQueryTopGames(networkLibrary: String?, headers: Map<String, String>, tags: List<String>?, first: Int?, after: String?): ApolloResponse<TopGamesQuery.Data> = withContext(Dispatchers.IO) {
        val query = TopGamesQuery(
            tags = Optional.Present(tags),
            first = Optional.Present(first),
            after = Optional.Present(after),
        )
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQueryTopStreams(networkLibrary: String?, headers: Map<String, String>, sort: StreamSort?, tags: List<String>?, languages: List<Language>?, first: Int?, after: String?): ApolloResponse<TopStreamsQuery.Data> = withContext(Dispatchers.IO) {
        val query = TopStreamsQuery(
            sort = Optional.Present(sort),
            tags = Optional.Present(tags),
            languages = Optional.Present(languages),
            first = Optional.Present(first),
            after = Optional.Present(after),
        )
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQueryUser(networkLibrary: String?, headers: Map<String, String>, id: String? = null, login: String? = null): ApolloResponse<UserQuery.Data> = withContext(Dispatchers.IO) {
        val query = UserQuery(
            id = if (!id.isNullOrBlank()) Optional.Present(id) else Optional.Absent,
            login = if (!login.isNullOrBlank()) Optional.Present(login) else Optional.Absent,
        )
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQueryUserChatRules(networkLibrary: String?, headers: Map<String, String>, login: String): ApolloResponse<UserChatRulesQuery.Data> = withContext(Dispatchers.IO) {
        sendQuery(networkLibrary, headers, UserChatRulesQuery(login))
    }

    suspend fun loadQueryUserSchedule(networkLibrary: String?, headers: Map<String, String>, id: String?, login: String?): ApolloResponse<UserScheduleQuery.Data> = withContext(Dispatchers.IO) {
        sendQuery(networkLibrary, headers, UserScheduleQuery(
            id = if (!id.isNullOrBlank()) Optional.Present(id) else Optional.Absent,
            login = if (!login.isNullOrBlank()) Optional.Present(login) else Optional.Absent,
        ))
    }

    suspend fun loadQueryUserProfileConnection(networkLibrary: String?, headers: Map<String, String>, viewerId: String, channelId: String): ApolloResponse<UserProfileConnectionQuery.Data> = withContext(Dispatchers.IO) {
        sendQuery(networkLibrary, headers, UserProfileConnectionQuery(viewerId, channelId))
    }

    suspend fun loadQueryUserAbout(networkLibrary: String?, headers: Map<String, String>, id: String?, login: String?): ApolloResponse<UserAboutQuery.Data> = withContext(Dispatchers.IO) {
        val query = UserAboutQuery(
            id = if (!id.isNullOrBlank()) Optional.Present(id) else Optional.Absent,
            login = if (!login.isNullOrBlank()) Optional.Present(login) else Optional.Absent,
        )
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQueryUserBadges(networkLibrary: String?, headers: Map<String, String>, id: String? = null, login: String? = null, quality: BadgeImageSize?): ApolloResponse<UserBadgesQuery.Data> = withContext(Dispatchers.IO) {
        val query = UserBadgesQuery(
            id = if (!id.isNullOrBlank()) Optional.Present(id) else Optional.Absent,
            login = if (!login.isNullOrBlank()) Optional.Present(login) else Optional.Absent,
            quality = Optional.Present(quality),
        )
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQueryUserChannelPage(networkLibrary: String?, headers: Map<String, String>, id: String? = null, login: String? = null): ApolloResponse<UserChannelPageQuery.Data> = withContext(Dispatchers.IO) {
        val query = UserChannelPageQuery(
            id = if (!id.isNullOrBlank()) Optional.Present(id) else Optional.Absent,
            login = if (!login.isNullOrBlank()) Optional.Present(login) else Optional.Absent,
        )
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQueryUserChatters(networkLibrary: String?, headers: Map<String, String>, id: String? = null, login: String? = null): ApolloResponse<UserChattersQuery.Data> = withContext(Dispatchers.IO) {
        val query = UserChattersQuery(
            id = if (!id.isNullOrBlank()) Optional.Present(id) else Optional.Absent,
            login = if (!login.isNullOrBlank()) Optional.Present(login) else Optional.Absent,
        )
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQueryUserCheerEmotes(networkLibrary: String?, headers: Map<String, String>, id: String? = null, login: String? = null): ApolloResponse<UserCheerEmotesQuery.Data> = withContext(Dispatchers.IO) {
        val query = UserCheerEmotesQuery(
            id = if (!id.isNullOrBlank()) Optional.Present(id) else Optional.Absent,
            login = if (!login.isNullOrBlank()) Optional.Present(login) else Optional.Absent,
        )
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQueryUserClips(networkLibrary: String?, headers: Map<String, String>, id: String?, login: String?, period: ClipsPeriod?, first: Int?, after: String?): ApolloResponse<UserClipsQuery.Data> = withContext(Dispatchers.IO) {
        val query = UserClipsQuery(
            id = if (!id.isNullOrBlank()) Optional.Present(id) else Optional.Absent,
            login = if (!login.isNullOrBlank()) Optional.Present(login) else Optional.Absent,
            period = Optional.Present(period),
            first = Optional.Present(first),
            after = Optional.Present(after),
        )
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQueryUserEmotes(networkLibrary: String?, headers: Map<String, String>): ApolloResponse<UserEmotesQuery.Data> = withContext(Dispatchers.IO) {
        val query = UserEmotesQuery()
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQueryUserFollowedGames(networkLibrary: String?, headers: Map<String, String>, first: Int?): ApolloResponse<UserFollowedGamesQuery.Data> = withContext(Dispatchers.IO) {
        val query = UserFollowedGamesQuery(
            first = Optional.Present(first),
        )
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQueryUserFollowedStreams(networkLibrary: String?, headers: Map<String, String>, first: Int?, after: String?, sort: StreamSort? = null): ApolloResponse<UserFollowedStreamsQuery.Data> = withContext(Dispatchers.IO) {
        val query = UserFollowedStreamsQuery(
            first = Optional.Present(first),
            after = Optional.Present(after),
            sort = Optional.Present(sort),
        )
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQueryUserFollowedUsers(networkLibrary: String?, headers: Map<String, String>, first: Int?, after: String?): ApolloResponse<UserFollowedUsersQuery.Data> = withContext(Dispatchers.IO) {
        val query = UserFollowedUsersQuery(
            first = Optional.Present(first),
            after = Optional.Present(after),
        )
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQueryUserFollowedVideos(networkLibrary: String?, headers: Map<String, String>, sort: VideoSort?, type: List<BroadcastType>?, first: Int?, after: String?): ApolloResponse<UserFollowedVideosQuery.Data> = withContext(Dispatchers.IO) {
        val query = UserFollowedVideosQuery(
            sort = Optional.Present(sort),
            type = Optional.Present(type),
            first = Optional.Present(first),
            after = Optional.Present(after),
        )
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQueryUserMessageClicked(networkLibrary: String?, headers: Map<String, String>, id: String? = null, login: String, targetId: String?, targetLogin: String): ApolloResponse<UserMessageClickedQuery.Data> = withContext(Dispatchers.IO) {
        val query = UserMessageClickedQuery(
            id = optionalQueryString(id),
            login = optionalQueryString(login),
            targetId = optionalQueryString(targetId),
            userLogin = login.trim(),
            targetLogin = targetLogin.trim(),
            useFollowLogin = true,
        )
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadBasicQueryUserMessageClicked(networkLibrary: String?, headers: Map<String, String>, id: String? = null, login: String? = null, targetId: String?, targetLogin: String? = null): ApolloResponse<UserMessageClickedBasicQuery.Data> = withContext(Dispatchers.IO) {
        val normalizedTargetLogin = targetLogin?.trim()?.takeIf { it.isNotEmpty() }
        val query = UserMessageClickedBasicQuery(
            id = optionalQueryString(id),
            login = optionalQueryString(login),
            targetId = optionalQueryString(targetId),
            targetLogin = normalizedTargetLogin?.let { Optional.Present(it) } ?: Optional.Absent,
            useFollowLogin = normalizedTargetLogin != null,
        )
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQueryUserResultID(networkLibrary: String?, headers: Map<String, String>, id: String): ApolloResponse<UserResultIDQuery.Data> = withContext(Dispatchers.IO) {
        val query = UserResultIDQuery(id)
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQueryUserResultLogin(networkLibrary: String?, headers: Map<String, String>, login: String): ApolloResponse<UserResultLoginQuery.Data> = withContext(Dispatchers.IO) {
        val query = UserResultLoginQuery(login)
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQueryUserVideos(networkLibrary: String?, headers: Map<String, String>, id: String?, login: String?, sort: VideoSort?, types: List<BroadcastType>?, first: Int?, after: String?): ApolloResponse<UserVideosQuery.Data> = withContext(Dispatchers.IO) {
        val query = UserVideosQuery(
            id = if (!id.isNullOrBlank()) Optional.Present(id) else Optional.Absent,
            login = if (!login.isNullOrBlank()) Optional.Present(login) else Optional.Absent,
            sort = Optional.Present(sort),
            types = Optional.Present(types),
            first = Optional.Present(first),
            after = Optional.Present(after),
        )
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQueryUsersLastBroadcast(networkLibrary: String?, headers: Map<String, String>, ids: List<String>? = null, logins: List<String>? = null): ApolloResponse<UsersLastBroadcastQuery.Data> = withContext(Dispatchers.IO) {
        val query = UsersLastBroadcastQuery(
            ids = if (!ids.isNullOrEmpty()) Optional.Present(ids) else Optional.Absent,
            logins = if (ids.isNullOrEmpty() && !logins.isNullOrEmpty()) Optional.Present(logins) else Optional.Absent,
        )
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadUserOfflineImage(networkLibrary: String?, headers: Map<String, String>, id: String?, login: String?): ApolloResponse<UserOfflineImageQuery.Data> = withContext(Dispatchers.IO) {
        sendQuery(networkLibrary, headers, UserOfflineImageQuery(Optional.presentIfNotNull(id), Optional.presentIfNotNull(login)))
    }

    suspend fun loadQueryUsers(networkLibrary: String?, headers: Map<String, String>, ids: List<String>? = null, logins: List<String>? = null): ApolloResponse<UsersQuery.Data> = withContext(Dispatchers.IO) {
        val query = UsersQuery(
            ids = if (!ids.isNullOrEmpty()) Optional.Present(ids) else Optional.Absent,
            logins = if (ids.isNullOrEmpty() && !logins.isNullOrEmpty()) Optional.Present(logins) else Optional.Absent,
        )
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadStreamSchedule(
        networkLibrary: String?,
        headers: Map<String, String>,
        login: String,
    ): StreamScheduleResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("operationName", "StreamSchedule")
            put("query", streamScheduleQuery)
            putJsonObject("variables") {
                put("login", login)
            }
        }.toString()
        json.decodeFromString(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun loadQueryUsersStream(networkLibrary: String?, headers: Map<String, String>, ids: List<String>? = null, logins: List<String>? = null): ApolloResponse<UsersStreamQuery.Data> = withContext(Dispatchers.IO) {
        val query = UsersStreamQuery(
            ids = if (!ids.isNullOrEmpty()) Optional.Present(ids) else Optional.Absent,
            logins = if (!logins.isNullOrEmpty()) Optional.Present(logins) else Optional.Absent,
        )
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQueryUsersType(networkLibrary: String?, headers: Map<String, String>, ids: List<String>? = null, logins: List<String>? = null): ApolloResponse<UsersTypeQuery.Data> = withContext(Dispatchers.IO) {
        val query = UsersTypeQuery(
            ids = if (!ids.isNullOrEmpty()) Optional.Present(ids) else Optional.Absent,
            logins = if (!logins.isNullOrEmpty()) Optional.Present(logins) else Optional.Absent,
        )
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQueryVideo(networkLibrary: String?, headers: Map<String, String>, id: String?): ApolloResponse<VideoQuery.Data> = withContext(Dispatchers.IO) {
        val query = VideoQuery(Optional.Present(id))
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQueryVideoComments(networkLibrary: String?, headers: Map<String, String>, videoId: String?, offset: Int? = null, cursor: String? = null): ApolloResponse<VideoCommentsQuery.Data> = withContext(Dispatchers.IO) {
        val query = VideoCommentsQuery(
            id = Optional.Present(videoId),
            first = Optional.Present(100),
            after = Optional.Present(cursor),
            offset = if (offset != null) Optional.Present(offset) else Optional.Absent,
        )
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQueryVideoCommentsDownload(networkLibrary: String?, timeout: Long, okHttpClient: Lazy<OkHttpClient>, headers: Map<String, String>, videoId: String?, offset: Int? = null, cursor: String? = null): VideoMessagesResponse = withContext(Dispatchers.IO) {
        val url = "https://gql.twitch.tv/gql"
        val query = VideoCommentsQuery(
            id = Optional.Present(videoId),
            first = Optional.Present(100),
            after = Optional.Present(cursor),
            offset = if (offset != null) Optional.Present(offset) else Optional.Absent,
        )
        val body = buildJsonString {
            query.apply {
                writeObject {
                    name("variables")
                    writeObject {
                        serializeVariables(this, CustomScalarAdapters.Empty, false)
                    }
                    name("query")
                    value(document().replaceFirst(name(), "null"))
                }
            }
        }
        val response = when {
            networkLibrary == C.HTTP_ENGINE && httpEngine.value != null -> @SuppressLint("NewApi") {
                val response = suspendCancellableCoroutine { continuation ->
                    val timeout = NetworkUtils.HttpEngineTimeout(timeout)
                    val request = httpEngine.value!!.newUrlRequestBuilder(
                        url,
                        httpExecutor.value,
                        NetworkUtils.ByteArrayUrlCallback(continuation, timeout)
                    ).apply {
                        headers.forEach { addHeader(it.key, it.value) }
                        addHeader("Content-Type", "application/json")
                        setUploadDataProvider(NetworkUtils.ByteArrayUploadProvider(body.toByteArray()), httpExecutor.value)
                    }.build()
                    timeout.start(request, continuation)
                    request.start()
                    continuation.invokeOnCancellation {
                        request.cancel()
                        timeout.stop()
                    }
                }
                response.body.decodeToString()
            }
            else -> {
                okHttpClient.value.newCall(Request.Builder().apply {
                    url(url)
                    headers(headers.toHeaders())
                    header("Content-Type", "application/json")
                    post(body.toRequestBody())
                }.build()).executeAsync().use { response ->
                    response.body.string()
                }
            }
        }
        json.decodeFromString<VideoMessagesResponse>(response)
    }

    suspend fun loadQueryVideoMoments(networkLibrary: String?, headers: Map<String, String>, videoId: String?): ApolloResponse<VideoMomentsQuery.Data> = withContext(Dispatchers.IO) {
        val query = VideoMomentsQuery(
            id = Optional.Present(videoId),
            first = Optional.Present(100),
            after = Optional.Present(null),
        )
        sendQuery(networkLibrary, headers, query)
    }

    suspend fun loadQueryVideoPlaybackAccessToken(networkLibrary: String?, headers: Map<String, String>, videoId: String, platform: String, playerType: String): ApolloResponse<VideoPlaybackAccessTokenQuery.Data> = withContext(Dispatchers.IO) {
        val query = VideoPlaybackAccessTokenQuery(videoId, platform, playerType)
        sendQuery(networkLibrary, headers, query)
    }

    fun getPlaybackAccessTokenRequestBody(login: String?, vodId: String?, playerType: String?, platform: String = "web"): String {
        return buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "ed230aa1e33e07eebb8928504583da78a5173989fadfb1ac94be06a04f3cdbe9")
                    put("version", 1)
                }
            }
            put("operationName", "PlaybackAccessToken")
            putJsonObject("variables") {
                put("isLive", !login.isNullOrBlank())
                put("login", login ?: "")
                put("isVod", !vodId.isNullOrBlank())
                put("vodID", vodId ?: "")
                put("platform", platform)
                put("playerType", playerType)
            }
        }.toString()
    }

    suspend fun loadPlaybackAccessToken(networkLibrary: String?, headers: Map<String, String>, login: String? = null, vodId: String? = null, playerType: String?, platform: String = "web"): PlaybackAccessTokenResponse = withContext(Dispatchers.IO) {
        val body = getPlaybackAccessTokenRequestBody(login, vodId, playerType, platform)
        json.decodeFromString<PlaybackAccessTokenResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun loadClipUrls(networkLibrary: String?, headers: Map<String, String>, slug: String?): ClipUrlsResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "993d9a5131f15a37bd16f32342c44ed1e0b1a9b968c6afdb662d2cddd595f6c5")
                    put("version", 1)
                }
            }
            put("operationName", "VideoAccessToken_Clip")
            putJsonObject("variables") {
                put("slug", slug)
                put("platform", "web")
            }
        }.toString()
        json.decodeFromString<ClipUrlsResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun loadClipData(networkLibrary: String?, headers: Map<String, String>, slug: String?): ClipDataResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "a33067cdf92191dccfb53aa86f878a2c271e6a3587a6731dc8275e5751dd133f")
                    put("version", 1)
                }
            }
            put("operationName", "ChannelClipCore")
            putJsonObject("variables") {
                put("clipSlug", slug)
            }
        }.toString()
        json.decodeFromString<ClipDataResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun loadClipVideo(networkLibrary: String?, headers: Map<String, String>, slug: String?): ClipVideoResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "9aa558e066a22227c5ef2c0a8fded3aaa57d35181ad15f63df25bff516253a90")
                    put("version", 1)
                }
            }
            put("operationName", "ChatClip")
            putJsonObject("variables") {
                put("clipSlug", slug)
            }
        }.toString()
        json.decodeFromString<ClipVideoResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun loadTag(networkLibrary: String?, headers: Map<String, String>, id: String): TagResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "bb28b8b7b08b55ce39d25ba8bfb0aa6c9fad53b8a89f8b4377f59db405c3fb26")
                    put("version", 1)
                }
            }
            put("operationName", "TagHandlerTag")
            putJsonObject("variables") {
                put("id", id)
            }
        }.toString()
        json.decodeFromString<TagResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun loadTopGames(networkLibrary: String?, headers: Map<String, String>, tags: List<String>?, limit: Int?, cursor: String?): GamesResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "2f67f71ba89f3c0ed26a141ec00da1defecb2303595f5cda4298169549783d9e")
                    put("version", 1)
                }
            }
            put("operationName", "BrowsePage_AllDirectories")
            putJsonObject("variables") {
                put("cursor", cursor)
                put("limit", limit)
                putJsonObject("options") {
                    put("sort", "VIEWER_COUNT")
                    putJsonArray("tags") {
                        tags?.forEach {
                            add(it)
                        }
                    }
                }
            }
        }.toString()
        json.decodeFromString<GamesResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun loadTopStreams(networkLibrary: String?, headers: Map<String, String>, sort: String?, tags: List<String>?, languages: List<String>?, limit: Int?, cursor: String?): StreamsResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "fb60a7f9b2fe8f9c9a080f41585bd4564bea9d3030f4d7cb8ab7f9e99b1cee67")
                    put("version", 1)
                }
            }
            put("operationName", "BrowsePage_Popular")
            putJsonObject("variables") {
                put("cursor", cursor)
                put("imageWidth", 50)
                put("includeCostreaming", true)
                put("limit", limit)
                putJsonObject("options") {
                    putJsonArray("broadcasterLanguages") {
                        languages?.forEach {
                            add(it)
                        }
                    }
                    putJsonArray("freeformTags") {
                        tags?.forEach {
                            add(it)
                        }
                    }
                    put("sort", sort)
                }
                put("platformType", "all")
                put("sortTypeIsRecency", sort == "RECENT")
            }
        }.toString()
        json.decodeFromString<StreamsResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    /** Twitch's web-only personalized channel shelf. Keep callers behind a fallback. */
    suspend fun loadPersonalSections(networkLibrary: String?, headers: Map<String, String>): JsonObject = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("operationName", "PersonalSections")
            put("query", PERSONAL_SECTIONS_QUERY)
            putJsonObject("variables") {
                putJsonObject("input") {
                    putJsonArray("sectionInputs") {
                        add("RECOMMENDED_SECTION")
                    }
                    putJsonObject("recommendationContext") {
                        put("platform", "web")
                        put("clientApp", "twilight")
                        put("location", "following")
                    }
                }
            }
        }.toString()
        json.parseToJsonElement(sendPersistedQuery(networkLibrary, headers, body)).jsonObject
    }

    suspend fun loadGameStreams(networkLibrary: String?, headers: Map<String, String>, gameSlug: String?, sort: String?, tags: List<String>?, languages: List<String>?, limit: Int?, cursor: String?): GameStreamsResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "86bcceb4e8b1a51256ff8eed8bd8aae4acacf80d737efe904f84f3aeadf8cafd")
                    put("version", 1)
                }
            }
            put("operationName", "DirectoryPage_Game")
            putJsonObject("variables") {
                put("cursor", cursor)
                put("imageWidth", 50)
                put("includeCostreaming", true)
                put("limit", limit)
                putJsonObject("options") {
                    putJsonArray("broadcasterLanguages") {
                        languages?.forEach {
                            add(it)
                        }
                    }
                    if (tags.isNullOrEmpty()) {
                        put("freeformTags", null)
                    } else {
                        putJsonArray("freeformTags") {
                            tags.forEach {
                                add(it)
                            }
                        }
                    }
                    putJsonObject("recommendationsContext") {
                        put("platform", "web")
                    }
                    put("requestID", "JIRA-VXP-2397")
                    putJsonArray("systemFilters") {}
                    putJsonArray("tags") {}
                    put("sort", sort)
                }
                put("slug", gameSlug)
                put("sortTypeIsRecency", sort == "RECENT")
            }
        }.toString()
        json.decodeFromString<GameStreamsResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun loadGameVideos(networkLibrary: String?, headers: Map<String, String>, gameSlug: String?, type: String?, sort: String?, languages: List<String>?, limit: Int?, cursor: String?): GameVideosResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "d3f2564d36b095cb5bbe78a66b7f9d0618934fa3f49f5b9321d29c41cd0d2d0c")
                    put("version", 1)
                }
            }
            put("operationName", "DirectoryVideos_Game")
            putJsonObject("variables") {
                if (type != null) {
                    putJsonArray("broadcastTypes") {
                        add(type)
                    }
                }
                put("followedCursor", cursor)
                put("includePreviewBlur", false)
                putJsonArray("languages") {
                    languages?.forEach {
                        add(it)
                    }
                }
                put("slug", gameSlug)
                put("videoLimit", limit)
                put("videoSort", sort)
            }
        }.toString()
        json.decodeFromString<GameVideosResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun loadGameClips(networkLibrary: String?, headers: Map<String, String>, gameSlug: String?, period: String?, languages: List<String>?, limit: Int?, cursor: String?): GameClipsResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "2211af9c7b963fa324a7ca1b2e2b5ad823c1cee5a73adcd8220b6eba10776e20")
                    put("version", 1)
                }
            }
            put("operationName", "ClipsCards__Game")
            putJsonObject("variables") {
                put("categorySlug", gameSlug)
                putJsonObject("criteria") {
                    put("filter", period)
                    putJsonArray("languages") {
                        languages?.forEach {
                            add(it)
                        }
                    }
                    put("shouldFilterByDiscoverySetting", false)
                }
                put("cursor", cursor)
                put("limit", limit)
            }
        }.toString()
        json.decodeFromString<GameClipsResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun loadChannelSuggestions(networkLibrary: String?, headers: Map<String, String>, channelLogin: String?): ChannelSuggestionsResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "b9660765905e84e7b6a1ed18937b49ef0569e9b2a1c8f7a40a1bf289fbe2ced6")
                    put("version", 1)
                }
            }
            put("operationName", "SideNav")
            putJsonObject("variables") {
                put("creatorAnniversariesFeature", false)
                putJsonObject("input") {
                    put("contextChannelName", channelLogin)
                    putJsonObject("recommendationContext") {
                        put("channelName", channelLogin)
                        put("clientApp", "twilight")
                        put("location", "channel")
                        put("platform", "web")
                    }
                }
                put("isLoggedIn", headers[C.HEADER_TOKEN] != null)
                put("withFreeformTags", true)
            }
        }.toString()
        json.decodeFromString<ChannelSuggestionsResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun loadChannelVideos(networkLibrary: String?, headers: Map<String, String>, channelLogin: String?, type: String?, sort: String?, limit: Int?, cursor: String?): ChannelVideosResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "53dc989e1d3cc360f7e4868c88eaaf37e06495b1d58c91c435e9e83643bb8c5c")
                    put("version", 1)
                }
            }
            put("operationName", "FilterableVideoTower_Videos")
            putJsonObject("variables") {
                put("broadcastType", type)
                put("channelOwnerLogin", channelLogin)
                put("cursor", cursor)
                put("includePreviewBlur", false)
                put("limit", limit)
                put("videoSort", sort)
            }
        }.toString()
        json.decodeFromString<ChannelVideosResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun loadChannelClips(networkLibrary: String?, headers: Map<String, String>, channelLogin: String?, period: String?, limit: Int?, cursor: String?): ChannelClipsResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "b06901ff6be502ab854ac2ceb8462a6b3bee2d76c750c20cbecb4907273bd2aa")
                    put("version", 1)
                }
            }
            put("operationName", "ClipsCards__User")
            putJsonObject("variables") {
                putJsonObject("criteria") {
                    put("filter", period)
                    put("shouldFilterByDiscoverySetting", false)
                }
                put("cursor", cursor)
                put("limit", limit)
                put("login", channelLogin)
            }
        }.toString()
        json.decodeFromString<ChannelClipsResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun loadSearchChannels(networkLibrary: String?, headers: Map<String, String>, query: String?, cursor: String?): SearchChannelsResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "7f3580f6ac6cd8aa1424cff7c974a07143827d6fa36bba1b54318fe7f0b68dc5")
                    put("version", 1)
                }
            }
            put("operationName", "SearchResultsPage_SearchResults")
            putJsonObject("variables") {
                put("includeIsDJ", true)
                putJsonObject("options") {
                    put("shouldSkipDiscoveryControl", true)
                    putJsonArray("targets") {
                        add(buildJsonObject {
                            if (cursor != null) {
                                put("cursor", cursor)
                            }
                            put("index", "CHANNEL")
                        })
                    }
                }
                put("query", query)
            }
        }.toString()
        json.decodeFromString<SearchChannelsResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun loadSearchGames(networkLibrary: String?, headers: Map<String, String>, query: String?, cursor: String?): SearchGamesResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "7f3580f6ac6cd8aa1424cff7c974a07143827d6fa36bba1b54318fe7f0b68dc5")
                    put("version", 1)
                }
            }
            put("operationName", "SearchResultsPage_SearchResults")
            putJsonObject("variables") {
                put("includeIsDJ", true)
                putJsonObject("options") {
                    put("shouldSkipDiscoveryControl", true)
                    putJsonArray("targets") {
                        add(buildJsonObject {
                            if (cursor != null) {
                                put("cursor", cursor)
                            }
                            put("index", "GAME")
                        })
                    }
                }
                put("query", query)
            }
        }.toString()
        json.decodeFromString<SearchGamesResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun loadSearchVideos(networkLibrary: String?, headers: Map<String, String>, query: String?, cursor: String?): SearchVideosResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "7f3580f6ac6cd8aa1424cff7c974a07143827d6fa36bba1b54318fe7f0b68dc5")
                    put("version", 1)
                }
            }
            put("operationName", "SearchResultsPage_SearchResults")
            putJsonObject("variables") {
                put("includeIsDJ", true)
                putJsonObject("options") {
                    put("shouldSkipDiscoveryControl", true)
                    putJsonArray("targets") {
                        add(buildJsonObject {
                            if (cursor != null) {
                                put("cursor", cursor)
                            }
                            put("index", "VOD")
                        })
                    }
                }
                put("query", query)
            }
        }.toString()
        json.decodeFromString<SearchVideosResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun loadFreeformTags(networkLibrary: String?, headers: Map<String, String>, query: String?, limit: Int?): SearchStreamTagsResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "8bc91a618bb5f0c5f9bc19195028c9f4a6a1b8651cf5bd8e4f2408124cdf465a")
                    put("version", 1)
                }
            }
            put("operationName", "SearchFreeformTags")
            putJsonObject("variables") {
                put("first", limit)
                put("userQuery", query ?: "")
            }
        }.toString()
        json.decodeFromString<SearchStreamTagsResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun loadGameTags(networkLibrary: String?, headers: Map<String, String>, query: String?, limit: Int?): SearchGameTagsResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "b4cb189d8d17aadf29c61e9d7c7e7dcfc932e93b77b3209af5661bffb484195f")
                    put("version", 1)
                }
            }
            put("operationName", "SearchCategoryTags")
            putJsonObject("variables") {
                put("limit", limit)
                put("userQuery", query ?: "")
            }
        }.toString()
        json.decodeFromString<SearchGameTagsResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun loadChatBadges(networkLibrary: String?, headers: Map<String, String>, channelLogin: String?): BadgesResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "dd0997370fb7ca288bc52a96a9a7e3222c75c4a9a9b03df17d779666f07f7529")
                    put("version", 1)
                }
            }
            put("operationName", "ChatList_Badges")
            putJsonObject("variables") {
                put("channelLogin", channelLogin)
            }
        }.toString()
        json.decodeFromString<BadgesResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun loadGlobalCheerEmotes(networkLibrary: String?, headers: Map<String, String>): GlobalCheerEmotesResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "6a265b86f3be1c8d11bdcf32c183e106028c6171e985cc2584d15f7840f5fee6")
                    put("version", 1)
                }
            }
            put("operationName", "BitsConfigContext_Global")
        }.toString()
        json.decodeFromString<GlobalCheerEmotesResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun loadChannelCheerEmotes(networkLibrary: String?, headers: Map<String, String>, channelLogin: String?): ChannelCheerEmotesResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "d897953c76165a0d2a12b57c9c013a77b3cf02b5c153645e1e1631f763bf1eb5")
                    put("version", 1)
                }
            }
            put("operationName", "BitsConfigContext_Channel")
            putJsonObject("variables") {
                put("login", channelLogin)
            }
        }.toString()
        json.decodeFromString<ChannelCheerEmotesResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    private fun getVideoMessagesRequestBody(videoId: String?, offset: Int?, cursor: String?): String {
        return buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "b70a3591ff0f4e0313d126c6a1502d79a1c02baebb288227c582044aa76adf6a")
                    put("version", 1)
                }
            }
            put("operationName", "VideoCommentsByOffsetOrCursor")
            putJsonObject("variables") {
                put("cursor", cursor)
                put("contentOffsetSeconds", offset)
                put("videoID", videoId)
            }
        }.toString()
    }

    suspend fun loadVideoMessages(networkLibrary: String?, headers: Map<String, String>, videoId: String?, offset: Int? = null, cursor: String? = null): VideoMessagesResponse = withContext(Dispatchers.IO) {
        val body = getVideoMessagesRequestBody(videoId, offset, cursor)
        json.decodeFromString<VideoMessagesResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun loadVideoMutedSegments(
        networkLibrary: String?,
        headers: Map<String, String>,
        videoId: String,
    ): VideoMutedSegmentsResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "c67d32eba8f1c93b02e7efa6a278be46009e390ed5195c02dd0621e4c7ca14ac")
                    put("version", 1)
                }
            }
            put("operationName", "VideoPlayer_VODSeekbar")
            putJsonObject("variables") {
                put("includePrivate", false)
                put("vodID", videoId)
            }
        }.toString()
        json.decodeFromString(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun loadVideoGames(networkLibrary: String?, headers: Map<String, String>, videoId: String?): VideoGamesResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "71835d5ef425e154bf282453a926d99b328cdc5e32f36d3a209d0f4778b41203")
                    put("version", 1)
                }
            }
            put("operationName", "VideoPlayer_ChapterSelectButtonVideo")
            putJsonObject("variables") {
                put("videoID", videoId)
            }
        }.toString()
        json.decodeFromString<VideoGamesResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun loadViewerCount(networkLibrary: String?, headers: Map<String, String>, channelLogin: String?): ViewerCountResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "00b11c9c428f79ae228f30080a06ffd8226a1f068d6f52fbc057cbde66e994c2")
                    put("version", 1)
                }
            }
            put("operationName", "UseViewCount")
            putJsonObject("variables") {
                put("channelLogin", channelLogin)
            }
        }.toString()
        json.decodeFromString<ViewerCountResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun loadEmoteCard(networkLibrary: String?, headers: Map<String, String>, emoteId: String?): EmoteCardResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "65ac84241dfe071efc00be7aebcc4064eec8164acb477a2e4a06e56dceb66013")
                    put("version", 1)
                }
            }
            put("operationName", "EmoteCard")
            putJsonObject("variables") {
                put("emoteID", emoteId)
                put("octaneEnabled", true)
                put("artistEnabled", true)
            }
        }.toString()
        json.decodeFromString<EmoteCardResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun loadFollowedStreams(networkLibrary: String?, headers: Map<String, String>, limit: Int?, cursor: String?): FollowedStreamsResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "de3e2d0230fdb0a1da1e91e535ad839ddedaecc2c9c462c1d35d97e7b0b425ae")
                    put("version", 1)
                }
            }
            put("operationName", "FollowingLive_CurrentUser")
            putJsonObject("variables") {
                put("cursor", cursor)
                put("imageWidth", 50)
                put("includeCostreaming", true)
                put("limit", limit)
            }
        }.toString()
        json.decodeFromString<FollowedStreamsResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun loadFollowedVideos(networkLibrary: String?, headers: Map<String, String>, limit: Int?, cursor: String?): FollowedVideosResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "f2c1304cb0c2c46436ca48778c5b17d486750d7beeabe3bb9719fc47d765f2c8")
                    put("version", 1)
                }
            }
            put("operationName", "FollowedVideos_CurrentUser")
            putJsonObject("variables") {
                put("cursor", cursor)
                put("includePreviewBlur", false)
                put("limit", limit)
            }
        }.toString()
        json.decodeFromString<FollowedVideosResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun loadFollowedChannels(networkLibrary: String?, headers: Map<String, String>, limit: Int?, cursor: String?): FollowedChannelsResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "eecf815273d3d949e5cf0085cc5084cd8a1b5b7b6f7990cf43cb0beadf546907")
                    put("version", 1)
                }
            }
            put("operationName", "ChannelFollows")
            putJsonObject("variables") {
                put("cursor", cursor)
                put("limit", limit)
                put("order", "DESC")
            }
        }.toString()
        json.decodeFromString<FollowedChannelsResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun loadFollowedGames(networkLibrary: String?, headers: Map<String, String>, limit: Int?): FollowedGamesResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "f3c5d45175d623ed3d5ff4ca4c7de379ea6a1a4852236087dc1b81b7dbfd3114")
                    put("version", 1)
                }
            }
            put("operationName", "FollowingGames_CurrentUser")
            putJsonObject("variables") {
                put("limit", limit)
                put("type", "ALL")
            }
        }.toString()
        json.decodeFromString<FollowedGamesResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun loadFollowUser(networkLibrary: String?, headers: Map<String, String>, userId: String?, disableNotifications: Boolean): ErrorResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "800e7346bdf7e5278a3c1d3f21b2b56e2639928f86815677a7126b093b2fdd08")
                    put("version", 1)
                }
            }
            put("operationName", "FollowButton_FollowUser")
            putJsonObject("variables") {
                putJsonObject("input") {
                    put("disableNotifications", disableNotifications)
                    put("targetID", userId)
                }
            }
        }.toString()
        json.decodeFromString<ErrorResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun loadUnfollowUser(networkLibrary: String?, headers: Map<String, String>, userId: String?): ErrorResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "f7dae976ebf41c755ae2d758546bfd176b4eeb856656098bb40e0a672ca0d880")
                    put("version", 1)
                }
            }
            put("operationName", "FollowButton_UnfollowUser")
            putJsonObject("variables") {
                putJsonObject("input") {
                    put("targetID", userId)
                }
            }
        }.toString()
        json.decodeFromString<ErrorResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun loadToggleNotificationsUser(networkLibrary: String?, headers: Map<String, String>, userId: String?, disableNotifications: Boolean): ErrorResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "2319a2486246f63b13ffc0d1c317c89df177150185352791a81eb7bced0128a1")
                    put("version", 1)
                }
            }
            put("operationName", "LiveNotificationsToggle_ToggleNotifications")
            putJsonObject("variables") {
                putJsonObject("input") {
                    put("disableNotifications", disableNotifications)
                    put("targetID", userId)
                }
            }
        }.toString()
        json.decodeFromString<ErrorResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun loadFollowGame(networkLibrary: String?, headers: Map<String, String>, gameId: String?): ErrorResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "b846b65ba4bc9a3561dbe2d069d95deed9b9e031bcfda2482d1bedd84a1c2eb3")
                    put("version", 1)
                }
            }
            put("operationName", "FollowGameButton_FollowGame")
            putJsonObject("variables") {
                putJsonObject("input") {
                    put("gameID", gameId)
                }
            }
        }.toString()
        json.decodeFromString<ErrorResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun loadUnfollowGame(networkLibrary: String?, headers: Map<String, String>, gameId: String?): ErrorResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "811e02e396ebba0664f21ff002f2eff3c6f57e8af9aedb4f4dfa77cefd0db43d")
                    put("version", 1)
                }
            }
            put("operationName", "FollowGameButton_UnfollowGame")
            putJsonObject("variables") {
                putJsonObject("input") {
                    put("gameID", gameId)
                }
            }
        }.toString()
        json.decodeFromString<ErrorResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun loadChannelPointsContext(networkLibrary: String?, headers: Map<String, String>, channelLogin: String?): ChannelPointContextResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "7fe050e3761eb2cf258d70ee1a21cbd76fa8cf3d7e7b12fc437e7029d446b5e3")
                    put("version", 1)
                }
            }
            put("operationName", "ChannelPointsContext")
            putJsonObject("variables") {
                put("channelLogin", channelLogin)
                putJsonArray("includeGoalTypes") {
                    add("CREATOR")
                    add("BOOST")
                }
            }
        }.toString()
        json.decodeFromString<ChannelPointContextResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun loadPinnedChatMessages(
        networkLibrary: String?,
        headers: Map<String, String>,
        channelId: String,
    ): PinnedChatMessageResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("operationName", "PinnedChatMessages")
            put("query", pinnedChatMessagesQuery)
            putJsonObject("variables") {
                put("channelId", channelId)
            }
        }.toString()
        json.decodeFromString(sendPersistedQuery(networkLibrary, headers, body))
    }

    /**
     * Returns Twitch's viewer-facing prediction snapshot. This is intentionally
     * a raw response because the private web operation has changed its
     * collection shape over time.
     */
    suspend fun loadChannelPointsPredictionContext(
        networkLibrary: String?,
        headers: Map<String, String>,
        channelLogin: String,
    ): String = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", TwitchGqlOperations.CHANNEL_POINTS_PREDICTION_CONTEXT_HASH)
                    put("version", 1)
                }
            }
            put("operationName", TwitchGqlOperations.CHANNEL_POINTS_PREDICTION_CONTEXT_NAME)
            putJsonObject("variables") {
                put("count", 1)
                put("channelLogin", channelLogin)
            }
        }.toString()
        sendPersistedQuery(networkLibrary, headers, body)
    }

    suspend fun loadWatchStreak(
        networkLibrary: String?,
        headers: Map<String, String>,
        channelId: String,
        includeAllSuspendedStreaks: Boolean = false,
    ): WatchStreakResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("operationName", "RewardList")
            put("query", watchStreakQuery)
            putJsonObject("variables") {
                put("channelID", channelId)
                put("shouldIncludeAllSuspendedStreaks", includeAllSuspendedStreaks)
            }
        }.toString()
        json.decodeFromString<WatchStreakResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun voteInPoll(
        networkLibrary: String?,
        headers: Map<String, String>,
        pollId: String,
        choiceId: String,
        userId: String,
    ): PollVoteResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("operationName", TwitchGqlOperations.VOTE_IN_POLL_NAME)
            put("query", TwitchGqlOperations.VOTE_IN_POLL_QUERY)
            putJsonObject("variables") {
                putJsonObject("input") {
                    put("choiceID", choiceId)
                    put("pollID", pollId)
                    put("userID", userId)
                    put("voteID", newViewerTransactionId())
                }
            }
        }.toString()
        json.decodeFromString<PollVoteResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun shareWatchStreak(
        networkLibrary: String?,
        headers: Map<String, String>,
        channelId: String,
        milestoneId: String,
        message: String?,
    ): WatchStreakShareResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "25d20e60945d10123e8d466e30f21a1f1f578dfdea52c72095030b118eda9f39")
                    put("version", 1)
                }
            }
            put("operationName", "ShareMilestone")
            putJsonObject("variables") {
                putJsonObject("input") {
                    put("milestoneID", milestoneId)
                    put("channelID", channelId)
                    if (!message.isNullOrBlank()) {
                        put("messageBody", message)
                    }
                }
            }
        }.toString()
        json.decodeFromString<WatchStreakShareResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun redeemChannelPointReward(
        networkLibrary: String?,
        headers: Map<String, String>,
        channelId: String,
        rewardId: String,
        title: String,
        cost: Int,
        prompt: String?,
        textInput: String?,
        emoteId: String?,
        redemptionType: ChannelPointRewardRedemption,
    ): ChannelPointRedemptionResponse = withContext(Dispatchers.IO) {
        val (operationName, mutation) = when (redemptionType) {
            ChannelPointRewardRedemption.CUSTOM -> "RedeemCommunityPointsCustomReward" to channelPointRedemptionMutation
            ChannelPointRewardRedemption.RANDOM_SUB_EMOTE -> "UnlockRandomSubscriberEmote" to randomSubscriberEmoteRedemptionMutation
            ChannelPointRewardRedemption.CHOSEN_SUB_EMOTE -> "UnlockChosenSubscriberEmote" to chosenSubscriberEmoteRedemptionMutation
            ChannelPointRewardRedemption.CHOSEN_MODIFIED_SUB_EMOTE -> "UnlockChosenModifiedSubscriberEmote" to chosenModifiedSubscriberEmoteRedemptionMutation
            ChannelPointRewardRedemption.SUBSCRIBER_MODE_MESSAGE -> "SendChatMessageThroughSubscriberMode" to subscriberModeMessageRedemptionMutation
            ChannelPointRewardRedemption.HIGHLIGHTED_MESSAGE -> "SendHighlightedChatMessage" to highlightedMessageRedemptionMutation
        }
        val body = buildJsonObject {
            put("operationName", operationName)
            put("query", mutation)
            putJsonObject("variables") {
                putJsonObject("input") {
                    put("channelID", channelId)
                    put("cost", cost)
                    put("transactionID", Uuid.random().toString())
                    when (redemptionType) {
                        ChannelPointRewardRedemption.CUSTOM -> {
                            put("prompt", prompt)
                            put("rewardID", rewardId)
                            put("textInput", textInput)
                            put("title", title)
                        }
                        ChannelPointRewardRedemption.RANDOM_SUB_EMOTE -> Unit
                        ChannelPointRewardRedemption.CHOSEN_SUB_EMOTE,
                        ChannelPointRewardRedemption.CHOSEN_MODIFIED_SUB_EMOTE -> {
                            require(!emoteId.isNullOrBlank()) { "Emote id is required" }
                            put("emoteID", emoteId)
                        }
                        ChannelPointRewardRedemption.SUBSCRIBER_MODE_MESSAGE,
                        ChannelPointRewardRedemption.HIGHLIGHTED_MESSAGE -> {
                            require(!textInput.isNullOrBlank()) { "Message is required" }
                            put("message", textInput)
                        }
                    }
                }
            }
        }.toString()
        json.decodeFromString<ChannelPointRedemptionResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun makePrediction(
        networkLibrary: String?,
        headers: Map<String, String>,
        predictionId: String,
        outcomeId: String,
        points: Int,
    ): MakePredictionResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", TwitchGqlOperations.MAKE_PREDICTION_HASH)
                    put("version", 1)
                }
            }
            put("operationName", TwitchGqlOperations.MAKE_PREDICTION_NAME)
            putJsonObject("variables") {
                putJsonObject("input") {
                    put("eventID", predictionId)
                    put("outcomeID", outcomeId)
                    put("points", points)
                    put("transactionID", newViewerTransactionId())
                }
            }
        }.toString()
        json.decodeFromString<MakePredictionResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    private fun newViewerTransactionId(): String = ByteArray(16).also {
        java.security.SecureRandom().nextBytes(it)
    }.joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }

    suspend fun loadClaimPoints(networkLibrary: String?, headers: Map<String, String>, channelId: String?, claimId: String?): ClaimCommunityPointsResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "46aaeebe02c99afdf4fc97c7c0cba964124bf6b0af229395f1f6d1feed05b3d0")
                    put("version", 1)
                }
            }
            put("operationName", "ClaimCommunityPoints")
            putJsonObject("variables") {
                putJsonObject("input") {
                    put("channelID", channelId)
                    put("claimID", claimId)
                }
            }
        }.toString()
        json.decodeFromString<ClaimCommunityPointsResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    private companion object {
        const val PERSONAL_SECTIONS_QUERY = """
            query PersonalSections(${'$'}input: PersonalSectionInput!) {
              personalSections(input: ${'$'}input) {
                type
                items {
                  ... on PersonalSectionChannel {
                    user {
                      id
                      login
                      displayName
                      profileImageURL(width: 300)
                    }
                    content {
                      __typename
                      ... on Stream {
                        id
                        title
                        viewersCount
                        createdAt
                        previewImageURL
                        game {
                          id
                          slug
                          displayName
                        }
                        freeformTags {
                          name
                        }
                      }
                    }
                  }
                }
              }
            }
        """
    }

    suspend fun loadJoinRaid(networkLibrary: String?, headers: Map<String, String>, raidId: String?): ErrorResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "c6a332a86d1087fbbb1a8623aa01bd1313d2386e7c63be60fdb2d1901f01a4ae")
                    put("version", 1)
                }
            }
            put("operationName", "JoinRaid")
            putJsonObject("variables") {
                putJsonObject("input") {
                    put("raidID", raidId)
                }
            }
        }.toString()
        json.decodeFromString<ErrorResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun loadUserEmotes(networkLibrary: String?, headers: Map<String, String>, channelId: String?, cursor: String?): UserEmotesResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "6c45e0ecaa823cc7db3ecdd1502af2223c775bdcfb0f18a3a0ce9a0b7db8ef6c")
                    put("version", 1)
                }
            }
            put("operationName", "AvailableEmotesForChannelPaginated")
            putJsonObject("variables") {
                put("cursor", cursor)
                put("channelID", channelId)
                put("pageLimit", 350)
                put("withOwner", true)
            }
        }.toString()
        json.decodeFromString<UserEmotesResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun sendMessage(networkLibrary: String?, headers: Map<String, String>, channelId: String?, message: String?, replyId: String?): SendChatMessageResult = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "0435464292cf380ed4b3d905e4edcb73078362e82c06367a5b2181c76c822fa2")
                    put("version", 1)
                }
            }
            put("operationName", "sendChatMessage")
            putJsonObject("variables") {
                putJsonObject("input") {
                    put("channelID", channelId)
                    put("message", message)
                    put("replyParentMessageID", replyId)
                }
            }
        }.toString()
        json.decodeFromString<SendChatMessageResponse>(sendPersistedQuery(networkLibrary, headers, body)).result()
    }

    suspend fun sendAnnouncement(networkLibrary: String?, headers: Map<String, String>, channelId: String?, message: String?, color: String?): ErrorResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "f9e37b572ceaca1475d8d50805ae64d6eb388faf758556b2719f44d64e5ba791")
                    put("version", 1)
                }
            }
            put("operationName", "SendAnnouncementMessage")
            putJsonObject("variables") {
                putJsonObject("input") {
                    put("channelID", channelId)
                    put("message", message)
                    put("color", color)
                }
            }
        }.toString()
        json.decodeFromString<ErrorResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun banUser(networkLibrary: String?, headers: Map<String, String>, channelId: String?, targetLogin: String?, duration: String? = null, reason: String?): ErrorResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "d7be2d2e1e22813c1c2f3d9d5bf7e425d815aeb09e14001a5f2c140b93f6fb67")
                    put("version", 1)
                }
            }
            put("operationName", "Chat_BanUserFromChatRoom")
            putJsonObject("variables") {
                putJsonObject("input") {
                    put("channelID", channelId)
                    put("bannedUserLogin", targetLogin)
                    put("expiresIn", duration)
                    put("reason", reason)
                }
            }
        }.toString()
        json.decodeFromString<ErrorResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun unbanUser(networkLibrary: String?, headers: Map<String, String>, channelId: String?, targetLogin: String?): ErrorResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "bee22da7ae03569eb9ae41ef857fd1bb75507d4984d764a81fe8775accac71bd")
                    put("version", 1)
                }
            }
            put("operationName", "Chat_UnbanUserFromChatRoom")
            putJsonObject("variables") {
                putJsonObject("input") {
                    put("channelID", channelId)
                    put("bannedUserLogin", targetLogin)
                }
            }
        }.toString()
        json.decodeFromString<ErrorResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun updateChatColor(networkLibrary: String?, headers: Map<String, String>, color: String?): ErrorResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "0371259a74a3db4ff4bf4473d998d8ae8e4f135b20403323691d434f2790e081")
                    put("version", 1)
                }
            }
            put("operationName", "Chat_UpdateChatColor")
            putJsonObject("variables") {
                putJsonObject("input") {
                    put("color", color)
                }
            }
        }.toString()
        json.decodeFromString<ErrorResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun updateChatSettings(
        networkLibrary: String?,
        headers: Map<String, String>,
        channelId: String?,
        emote: Boolean? = null,
        unique: Boolean? = null,
    ): ErrorResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "6d8b11f4e29f87be5e2397dd54b2df669e9a5aacd831252d88b7b7a6616dc170")
                    put("version", 1)
                }
            }
            put("operationName", "UpdateChatSettings")
            putJsonObject("variables") {
                putJsonObject("input") {
                    put("channelID", channelId)
                    emote?.let { put("isEmoteOnlyModeEnabled", it) }
                    unique?.let { put("isUniqueChatModeEnabled", it) }
                }
            }
        }.toString()
        json.decodeFromString<ErrorResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun setFollowersOnlyMode(networkLibrary: String?, headers: Map<String, String>, channelId: String?, duration: Int?): ErrorResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "0ee2e448691c84b4be72bcd1ae6c51fcf512414fe372e502fe67d3c7eaf8da31")
                    put("version", 1)
                }
            }
            put("operationName", "SetFollowersOnlyModeSetting")
            putJsonObject("variables") {
                putJsonObject("input") {
                    put("channelID", channelId)
                    put("followersOnlyDurationMinutes", duration)
                }
            }
        }.toString()
        json.decodeFromString<ErrorResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun setSlowMode(networkLibrary: String?, headers: Map<String, String>, channelId: String?, duration: Int?): ErrorResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "8cf824c7fbe97e1fbde96125bffabd5b315b7f370c2ddae317f058a7b9b1c57d")
                    put("version", 1)
                }
            }
            put("operationName", "SetSlowModeSetting")
            putJsonObject("variables") {
                putJsonObject("input") {
                    put("channelID", channelId)
                    put("slowModeDurationSeconds", duration)
                }
            }
        }.toString()
        json.decodeFromString<ErrorResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun createStreamMarker(networkLibrary: String?, headers: Map<String, String>, channelLogin: String?): ErrorResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "c65f8b33e3bcccf2b16057e8f445311d213ecf8729f842ccdc71908231fa9a78")
                    put("version", 1)
                }
            }
            put("operationName", "VideoMarkersChatCommand")
            putJsonObject("variables") {
                put("channelLogin", channelLogin)
            }
        }.toString()
        json.decodeFromString<ErrorResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun getModerators(networkLibrary: String?, headers: Map<String, String>, channelLogin: String?): ModeratorsResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "cb912a7e0789e0f8a4c85c25041a08324475831024d03d624172b59498caf085")
                    put("version", 1)
                }
            }
            put("operationName", "Mods")
            putJsonObject("variables") {
                put("login", channelLogin)
            }
        }.toString()
        json.decodeFromString<ModeratorsResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun addModerator(networkLibrary: String?, headers: Map<String, String>, channelId: String?, targetLogin: String?): ErrorResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "46da4ec4229593fe4b1bce911c75625c299638e228262ff621f80d5067695a8a")
                    put("version", 1)
                }
            }
            put("operationName", "ModUser")
            putJsonObject("variables") {
                putJsonObject("input") {
                    put("channelID", channelId)
                    put("targetLogin", targetLogin)
                }
            }
        }.toString()
        json.decodeFromString<ErrorResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun removeModerator(networkLibrary: String?, headers: Map<String, String>, channelId: String?, targetLogin: String?): ErrorResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "1ed42ccb3bc3a6e79f51e954a2df233827f94491fbbb9bd05b22b1aaaf219b8b")
                    put("version", 1)
                }
            }
            put("operationName", "UnmodUser")
            putJsonObject("variables") {
                putJsonObject("input") {
                    put("channelID", channelId)
                    put("targetLogin", targetLogin)
                }
            }
        }.toString()
        json.decodeFromString<ErrorResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun startRaid(networkLibrary: String?, headers: Map<String, String>, channelId: String?, targetId: String?): ErrorResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "f4fc7ac482599d81dfb6aa37100923c8c9edeea9ca2be854102a6339197f840a")
                    put("version", 1)
                }
            }
            put("operationName", "chatCreateRaid")
            putJsonObject("variables") {
                putJsonObject("input") {
                    put("sourceID", channelId)
                    put("targetID", targetId)
                }
            }
        }.toString()
        json.decodeFromString<ErrorResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun cancelRaid(networkLibrary: String?, headers: Map<String, String>, channelId: String?): ErrorResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "c388b89e7616a11a8a07b75e3d7bbe7278d37c3c46f43d7c8d4d0262edc00cd9")
                    put("version", 1)
                }
            }
            put("operationName", "chatCancelRaid")
            putJsonObject("variables") {
                putJsonObject("input") {
                    put("sourceID", channelId)
                }
            }
        }.toString()
        json.decodeFromString<ErrorResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun getVips(networkLibrary: String?, headers: Map<String, String>, channelLogin: String?): VipsResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "612a574d07afe5db2f9e878e290225224a0b955e65b5d1235dcd4b68ff668218")
                    put("version", 1)
                }
            }
            put("operationName", "VIPs")
            putJsonObject("variables") {
                put("login", channelLogin)
            }
        }.toString()
        json.decodeFromString<VipsResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun addVip(networkLibrary: String?, headers: Map<String, String>, channelId: String?, targetLogin: String?): ErrorResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "e8c397f1ed8b1fdbaa201eedac92dd189ecfb2d828985ec159d4ae77f9920170")
                    put("version", 1)
                }
            }
            put("operationName", "VIPUser")
            putJsonObject("variables") {
                putJsonObject("input") {
                    put("channelID", channelId)
                    put("granteeLogin", targetLogin)
                }
            }
        }.toString()
        json.decodeFromString<ErrorResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }

    suspend fun removeVip(networkLibrary: String?, headers: Map<String, String>, channelId: String?, targetLogin: String?): ErrorResponse = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("sha256Hash", "2ce4fcdf6667d013aa1f820010e699d1d4abdda55e26539ecf4efba8aff2d661")
                    put("version", 1)
                }
            }
            put("operationName", "UnVIPUser")
            putJsonObject("variables") {
                putJsonObject("input") {
                    put("channelID", channelId)
                    put("revokeeLogin", targetLogin)
                }
            }
        }.toString()
        json.decodeFromString<ErrorResponse>(sendPersistedQuery(networkLibrary, headers, body))
    }
}

internal const val DIAGNOSTICS_RESPONSE_DECODE_ERROR_CODE = "response_decode_error"
