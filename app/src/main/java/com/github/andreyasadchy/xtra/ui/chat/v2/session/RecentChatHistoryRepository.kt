package com.github.andreyasadchy.xtra.ui.chat.v2.session

import android.util.Log
import com.github.andreyasadchy.xtra.model.gql.video.VideoMessagesResponse
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetKey
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetSpec
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.twitchEmoteAssetSpec
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatBadgeRef
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessage
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessageId
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatSegment
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatUser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Instant

fun interface RecentChatHistorySource {
    suspend fun load(spec: LiveChatSessionSpec): List<ChatMessage>
}

data class RecentChatHistoryPage<T>(
    val items: List<T>,
    val hasNextPage: Boolean,
    val nextCursor: String?,
)

data class RecentChatPaginationResult<T>(
    val items: List<T>,
    val reachedLiveEdge: Boolean,
)

/** Follows the forward-only replay cursor until the live edge or a bounded page limit. */
suspend fun <T> paginateRecentChatPages(
    initialOffsetSeconds: Int,
    maxPages: Int = 20,
    load: suspend (offsetSeconds: Int?, cursor: String?) -> RecentChatHistoryPage<T>,
    isAtLiveEdge: (T) -> Boolean,
): RecentChatPaginationResult<T> {
    val result = ArrayList<T>()
    var offsetSeconds: Int? = initialOffsetSeconds
    var cursor: String? = null
    repeat(maxPages.coerceAtLeast(0)) {
        val page = load(offsetSeconds, cursor)
        result += page.items
        if (page.items.isEmpty() || !page.hasNextPage || page.items.any(isAtLiveEdge)) {
            return RecentChatPaginationResult(result, reachedLiveEdge = true)
        }
        cursor = page.nextCursor ?: return RecentChatPaginationResult(result, reachedLiveEdge = false)
        offsetSeconds = null
    }
    return RecentChatPaginationResult(result, reachedLiveEdge = false)
}

/** Show a contiguous live tail first. Older pages must overlap by ID before joining it. */
internal suspend fun loadRecentChatTail(
    start: Int,
    end: Int,
    enough: (List<VideoMessagesResponse.Comment>) -> Boolean,
    preview: suspend (List<VideoMessagesResponse.Comment>) -> Unit = {},
    load: suspend (Int?, String?) -> RecentChatHistoryPage<VideoMessagesResponse.Comment>,
): List<VideoMessagesResponse.Comment> {
    val atEdge = { item: VideoMessagesResponse.Comment -> (item.contentOffsetSeconds ?: -1) >= end }
    if (end - start > 15) {
        var verified = emptyList<VideoMessagesResponse.Comment>()
        try {
            val tail = withTimeoutOrNull(3_000L) {
                val seek = end - 15
                val sample = load(seek, null)
                val through = sample.items.lastOrNull()?.contentOffsetSeconds
                // Re-aim once if a burst would take more than five pages to reach live.
                val span = if (through != null && through in seek..seek + 2 && sample.hasNextPage) {
                    ((through - seek + 1) * 150 / sample.items.size).coerceIn(1, 15)
                } else 15
                val recent = paginateRecentChatPages(end - span, maxPages = 5, load = { offset, cursor ->
                    if (offset == seek) sample else load(offset, cursor)
                }, isAtLiveEdge = atEdge)
                if (!recent.reachedLiveEdge) return@withTimeoutOrNull null
                var items = recent.items
                if (enough(items)) return@withTimeoutOrNull items
                verified = items
                if (items.isNotEmpty()) preview(items)

                // Estimate backwards from the actual tail density. Replay may lag live
                // or return items well before the requested offset.
                var from = end - span
                repeat(3) {
                    val oldest = items.firstOrNull()?.contentOffsetSeconds ?: from
                    val width = (end - minOf(oldest, from)).coerceAtLeast(1)
                    val target = (width.toLong() * 125 / items.size.coerceAtLeast(1))
                        .coerceAtLeast(width + 10L).coerceAtMost((end - start).toLong())
                    from = end - target.toInt()
                    val anchor = items.firstOrNull { !it.id.isNullOrBlank() }?.id
                    val prior = paginateRecentChatPages(from, maxPages = 5, load = load) {
                        (anchor != null && it.id == anchor) || atEdge(it)
                    }
                    if (!prior.reachedLiveEdge) return@withTimeoutOrNull null
                    val overlap = if (anchor == null) -1 else prior.items.indexOfFirst { it.id == anchor }
                    items = when {
                        overlap >= 0 -> prior.items.take(overlap) + items
                        anchor == null -> prior.items
                        // Reconciliation retains the preview, so a disjoint page would leave a gap.
                        else -> return@withTimeoutOrNull items
                    }
                    verified = items
                    if (from == start || enough(items)) return@withTimeoutOrNull items
                }
                null
            }
            if (tail != null) return tail
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // An offset seek can fail even when ordinary pagination works.
        }
        // A slow or failed backfill must not restart a ten-minute cursor walk.
        if (verified.isNotEmpty()) return verified
    }
    val full = paginateRecentChatPages(start, load = load, isAtLiveEdge = atEdge)
    return if (full.reachedLiveEdge) full.items else emptyList()
}

/** Twitch-first history with a deliberately quiet fallback. History is best effort. */
class RecentChatHistoryRepository(
    private val twitch: RecentChatHistorySource,
    private val robotty: RecentChatHistorySource,
    private val enabled: () -> Boolean = { true },
    private val log: (String) -> Unit = { Log.d(TAG, it) },
    private val twitchTimeoutMs: Long = 15_000,
    private val robottyTimeoutMs: Long = 10_000,
) : RecentChatHistorySource {
    override suspend fun load(spec: LiveChatSessionSpec): List<ChatMessage> {
        if (!enabled()) {
            log("history disabled")
            return emptyList()
        }
        try {
            val result = withTimeout(twitchTimeoutMs) { twitch.load(spec) }
            log("history stage=twitch result_count=${result.size}")
            if (result.isNotEmpty()) {
                log("history stage=final reconciled_count=${result.size}")
                return result
            }
            log("history fallback=twitch-empty")
        } catch (error: TimeoutCancellationException) {
            log("history fallback=twitch-timeout")
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            log("history fallback=twitch-failed reason=${error.javaClass.simpleName}")
        }
        return try {
            val result = withTimeout(robottyTimeoutMs) { robotty.load(spec) }
            log("history stage=final reconciled_count=${result.size}")
            result
        } catch (error: TimeoutCancellationException) {
            log("history unavailable reason=robotty-timeout")
            log("history stage=final reconciled_count=0")
            emptyList()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            log("history unavailable reason=${error.javaClass.simpleName}")
            log("history stage=final reconciled_count=0")
            emptyList()
        }
    }

    companion object { private const val TAG = "RecentChatHistory" }
}

/** Choose the newest eligible comments before allocating chat rows, emotes and badges. */
internal fun List<VideoMessagesResponse.Comment>.recentChatMessages(
    channelId: String,
    vodStartMs: Long?,
    now: Long = System.currentTimeMillis(),
): List<ChatMessage> = asSequence()
    .filterNot { it.id.isNullOrBlank() }
    .map { it to it.historyTimestampMs(vodStartMs, now) }
    .filter { (_, time) -> time <= now }
    .sortedBy { (_, time) -> time }
    .distinctBy { (comment, _) -> comment.id }
    .toList()
    .takeLast(100)
    .mapNotNull { (comment, time) -> comment.toV2(channelId, vodStartMs, now, time) }

internal fun VideoMessagesResponse.Comment.historyTimestampMs(vodStartTimestampMs: Long?, fallbackTimestamp: Long): Long =
    createdAt?.let { runCatching { Instant.parse(it).toEpochMilliseconds() }.getOrNull() }
        ?: contentOffsetSeconds?.times(1000L)?.let { offset -> vodStartTimestampMs?.plus(offset) }
        ?: fallbackTimestamp

fun VideoMessagesResponse.Comment.toV2(
    channelId: String,
    vodStartTimestampMs: Long? = null,
    fallbackTimestamp: Long = System.currentTimeMillis(),
    timestamp: Long = historyTimestampMs(vodStartTimestampMs, fallbackTimestamp),
): ChatMessage? {
    val id = id?.takeIf(String::isNotBlank) ?: return null
    val fragments = message?.fragments.orEmpty()
    val segments = fragments.mapNotNull { fragment ->
        val text = fragment.text ?: return@mapNotNull null
        val emoteId = fragment.emote?.emoteID
        if (emoteId == null) {
            ChatSegment.Text(text)
        } else {
            ChatSegment.Emote(
                asset = twitchEmoteAssetSpec(emoteId),
                fallbackText = text,
                animated = true,
                interaction = com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatEmoteInteraction(
                    id = emoteId,
                    name = text,
                    url = "https://static-cdn.jtvnw.net/emoticons/v2/$emoteId/default/dark/3.0",
                    animated = true,
                    provider = com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatAssetProvider.TWITCH,
                    scope = null,
                ),
            )
        }
    }
    val body = fragments.joinToString("") { it.text.orEmpty() }
    return ChatMessage(
        id = ChatMessageId(id), channelId = channelId, timestampMs = timestamp,
        user = ChatUser(
            commenter?.id,
            commenter?.login,
            commenter?.displayName,
            message?.userColor?.removePrefix("#")?.toLongOrNull(16)?.toInt(),
        ),
        badges = message?.userBadges.orEmpty().mapNotNull { badge ->
            val setId = badge.setID
            val version = badge.version
            if (!setId.isNullOrBlank() && !version.isNullOrBlank()) ChatBadgeRef(setId, version) else null
        },
        segments = segments, rawText = body,
        kind = com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessageKind.CHAT,
    )
}
