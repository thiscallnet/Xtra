package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.model.chat.Badge
import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import com.github.andreyasadchy.xtra.model.chat.TwitchEmote
import com.github.andreyasadchy.xtra.model.chat.VideoChatMessage
import com.github.andreyasadchy.xtra.model.gql.video.nextCursor
import com.github.andreyasadchy.xtra.repository.GraphQLRepository
import com.github.andreyasadchy.xtra.util.C
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

internal fun VideoChatMessage.replayTimestampMs(vodStartTimestampMs: Long?): Long? =
    createdAt?.let { value ->
        Instant.parseOrNull(value)?.toEpochMilliseconds()?.takeIf { it > 0L }
    } ?: vodStartTimestampMs?.let { start ->
        offsetSeconds?.toLong()?.times(1000L)?.let { offset -> start + offset }
    }

internal fun VideoChatMessage.playbackOffsetMs(vodStartTimestampMs: Long?): Long? {
    val elapsed = vodStartTimestampMs?.let { start -> replayTimestampMs(null)?.minus(start) }
    val second = offsetSeconds?.times(1000L) ?: return elapsed
    // Wall clocks can drift from the VOD timeline. Only use their precision within the reported second.
    return elapsed?.takeIf { it in second until second + 1000L } ?: second
}

internal fun VideoChatMessage.asReplayMessage(createdAt: Long?): ChatMessage = ChatMessage(
    type = ChatMessage.USER_MESSAGE,
    id = id,
    userId = userId,
    userLogin = userLogin,
    userName = userName,
    message = this.message,
    color = color,
    emotes = emotes,
    badges = badges,
    bits = 0,
    timestamp = replayTimestampMs(createdAt),
    fullMsg = fullMsg
)

internal const val REPLAY_CONTEXT_ROWS = 40

/** Time-based replay pages can include several seconds of already queued comments. */
internal class ReplayWindow(startSecond: Int) {
    var nextSecond = startSecond + 1
        private set
    private var tail: VideoChatMessage? = null
    // Keep two full query pages of IDs. A timestamp (or whole-second offset) is not unique.
    private val recentIds = linkedSetOf<String>()

    fun append(messages: List<VideoChatMessage>, requestedSecond: Int?): List<VideoChatMessage> {
        val previous = tail
        val fresh = if (requestedSecond == null || previous == null) messages else {
            val boundary = previous.id?.takeIf { it.isNotBlank() }?.let { id ->
                messages.indexOfLast { it.id == id }
            } ?: -1
            if (boundary >= 0) {
                messages.drop(boundary + 1)
            } else {
                // A disjoint window can start in the same second as the previous one.
                val through = previous.replayTimestampMs(null)
                messages.filter { message ->
                    val timestamp = message.replayTimestampMs(null)
                    val order = if (through != null && timestamp != null) timestamp.compareTo(through)
                    else compareValues(message.offsetSeconds, previous.offsetSeconds)
                    order > 0 || (order == 0 && !message.id.isNullOrBlank() && message.id !in recentIds)
                }
            }
        }
        for (message in fresh) {
            val id = message.id ?: continue
            recentIds.add(id)
            if (recentIds.size > 200) recentIds.remove(recentIds.first())
        }
        fresh.lastOrNull()?.let { tail = it }
        // Adjacent offsets can return exactly the same window. Always advance the next probe.
        nextSecond = maxOf(nextSecond, (requestedSecond ?: -1) + 1, (tail?.offsetSeconds ?: -1) + 1)
        return fresh
    }
}

class ChatReplayManager(
    private val networkLibrary: String?,
    private val gqlHeaders: Map<String, String>,
    private val graphQLRepository: GraphQLRepository,
    private val json: Json,
    private val videoId: String,
    private val createdAt: Long?,
    private val startTime: Long,
    private var getCurrentPosition: () -> Long?,
    private var getCurrentSpeed: () -> Float?,
    private val coroutineScope: CoroutineScope,
    private val listener: Listener,
) {
    private var cursor: String? = null
    private var useTimeWindows = false
    private var window = ReplayWindow(0)
    private val list = ArrayDeque<VideoChatMessage>()
    private var started = false
    private var isLoading = false
    private var loadGeneration = 0L
    private var loadJob: Job? = null
    private var messageJob: Job? = null
    private val retryNotice = ReplayRetryNotice(coroutineScope, listener::onReconnecting)
    private var lastCheckedPosition = 0L
    private var playbackSpeed: Float? = null
    var isActive = true

    fun start() {
        if (!started) {
            started = true
            val currentPosition = getCurrentPosition() ?: 0
            lastCheckedPosition = currentPosition
            playbackSpeed = getCurrentSpeed()
            list.clear()
            load(currentPosition + startTime)
        }
    }

    fun stop() {
        loadGeneration++
        isLoading = false
        retryNotice.reset()
        loadJob?.cancel()
        messageJob?.cancel()
        isActive = false
    }

    private data class ReplayPage(val messages: List<VideoChatMessage>, val nextCursor: String?)
    private class CursorUnavailable : Exception()

    // Session-local only. Retain the cursor with its page so a revisit can continue normally.
    private class CachedPage(val destination: ReplayPage, var history: List<VideoChatMessage>? = null)

    private val pages = object : LinkedHashMap<Int, CachedPage>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, CachedPage>?) = size > 12
    }

    private suspend fun seekPage(second: Int, position: Long, restoreContext: Boolean): ReplayPage {
        val cached = pages[second] ?: run {
            if (restoreContext) delay(120) // Coalesce consecutive scrub targets before doing I/O.
            CachedPage(loadPage(second, null)).also { pages[second] = it }
        }
        val page = cached.destination
        val due = page.messages.count { (it.playbackOffsetMs(createdAt) ?: Long.MAX_VALUE) <= position }
        if (second == 0 || due >= REPLAY_CONTEXT_ROWS) return page
        if (!restoreContext && due > 0 && cached.history == null) return page
        // Cache successful empty lookups too. A transient failure leaves the destination
        // intact and allows another attempt on a subsequent visit.
        val history = cached.history ?: loadHistory(second, page)?.also { cached.history = it } ?: return page
        return page.copy(messages = history.takeLast(REPLAY_CONTEXT_ROWS - due) + page.messages)
    }

    private suspend fun loadHistory(second: Int, page: ReplayPage): List<VideoChatMessage>? {
        // Never walk a busy channel's intervening pages. One optional earlier probe is
        // enough to fill a quiet landing without changing the destination cursor.
        val span = (page.messages.lastOrNull()?.offsetSeconds ?: second) - second
        val lookback = if (page.messages.isEmpty()) 120 else
            (span * REPLAY_CONTEXT_ROWS / page.messages.size).coerceIn(2, 120)
        val from = (second - lookback).coerceAtLeast(0)
        val previous = try {
            withTimeoutOrNull(750L) { loadPage(from, null) }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null // History is optional. A failed probe must not discard a valid destination.
        } ?: return null
        val ids = page.messages.mapNotNullTo(hashSetOf()) { it.id }
        return previous.messages.filter { message ->
            val time = message.playbackOffsetMs(createdAt)
            time != null && time < second * 1000L && (message.id == null || message.id !in ids)
        }.takeLast(REPLAY_CONTEXT_ROWS)
    }

    private fun load(position: Long? = null, restoreContext: Boolean = false, forward: Boolean = false) {
        if (!isActive) return
        loadJob?.cancel()
        val generation = ++loadGeneration
        if (position != null) {
            retryNotice.reset()
            cursor = null
            window = ReplayWindow((position / 1000).toInt())
        }
        isLoading = true
        // All replay state belongs to the caller's UI scope. Repository calls move network I/O
        // to their own dispatcher, so they cannot race the message ticker or a seek.
        loadJob = coroutineScope.launch {
            if (position != null && !forward) listener.clearMessages()
            var retryDelayMs = 1_000L
            try {
                while (isActive && generation == loadGeneration) {
                    try {
                        val second = when {
                            position != null -> (position / 1000).toInt()
                            useTimeWindows -> awaitNextWindow()
                            else -> null
                        }
                        val requestedCursor = if (second == null) cursor else null
                        val page = if (position != null) {
                            seekPage(requireNotNull(second), position, restoreContext)
                        } else loadPage(second, requestedCursor)
                        currentCoroutineContext().ensureActive()
                        if (generation != loadGeneration) return@launch
                        check(requestedCursor == null || page.nextCursor != requestedCursor) {
                            "Replay pagination did not advance"
                        }
                        // Keep valid earlier rows on screen until their replacements are ready.
                        // A rewind must clear immediately to avoid showing future messages.
                        if (forward) listener.clearMessages()
                        retryNotice.reset()
                        messageJob?.cancel()
                        list.addAll(window.append(page.messages, second))
                        cursor = page.nextCursor
                        isLoading = false
                        if (list.isEmpty() && !cursor.isNullOrBlank()) load() else startJob()
                        return@launch
                    } catch (_: CursorUnavailable) {
                        currentCoroutineContext().ensureActive()
                        // Keep using the normal playback-time query for this replay session.
                        retryNotice.reset()
                        useTimeWindows = true
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        currentCoroutineContext().ensureActive()
                        retryNotice.failed(hasBufferedMessages = list.isNotEmpty())
                        delay(retryDelayMs)
                        retryDelayMs = (retryDelayMs * 2L).coerceAtMost(30_000L)
                    }
                }
            } finally {
                if (generation == loadGeneration) isLoading = false
            }
        }
    }

    private suspend fun awaitNextWindow(): Int {
        // Prefetch at most two seconds ahead, even when paused or during a quiet stretch.
        val second = window.nextSecond
        while (second * 1000L > (getCurrentPosition() ?: lastCheckedPosition) + startTime + 2_000L) {
            delay(500L)
        }
        return second
    }

    private suspend fun loadPage(second: Int?, requestedCursor: String?): ReplayPage = withContext(Dispatchers.Default) {
        try {
            val response = graphQLRepository.loadQueryVideoComments(networkLibrary, gqlHeaders, videoId, offset = second, cursor = requestedCursor)
            val comments = response.data?.video?.comments ?: error("Replay comments were unavailable")
            val messages = comments.edges!!.mapNotNull { comment ->
                comment?.node.let { item ->
                    item?.message?.let { message ->
                        val chatMessage = StringBuilder()
                        val emotes = message.fragments?.mapNotNull { fragment ->
                            fragment?.text?.let { text ->
                                fragment.emote?.emoteID?.let { id ->
                                    TwitchEmote(
                                        id = id,
                                        begin = chatMessage.codePointCount(0, chatMessage.length),
                                        end = chatMessage.codePointCount(0, chatMessage.length) + text.lastIndex
                                    )
                                }.also { chatMessage.append(text) }
                            }
                        }
                        val badges = message.userBadges?.mapNotNull { badge ->
                            badge?.setID?.let { setId ->
                                badge.version?.let { version ->
                                    Badge(
                                        setId = setId,
                                        version = version,
                                    )
                                }
                            }
                        }
                        VideoChatMessage(
                            id = item.id,
                            offsetSeconds = item.contentOffsetSeconds,
                            createdAt = item.createdAt?.toString(),
                            userId = item.commenter?.id,
                            userLogin = item.commenter?.login,
                            userName = item.commenter?.displayName,
                            message = chatMessage.toString(),
                            color = message.userColor,
                            emotes = emotes,
                            badges = badges,
                            fullMsg = null
                        )
                    }
                }
            }
            val nextCursor = if (comments.pageInfo?.hasNextPage != false) {
                comments.edges.orEmpty().asReversed()
                    .firstNotNullOfOrNull { it?.cursor?.takeIf(String::isNotBlank) }
            } else null
            ReplayPage(messages, nextCursor)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            val response = graphQLRepository.loadVideoMessages(networkLibrary, gqlHeaders, videoId, offset = second, cursor = requestedCursor)
            if (requestedCursor != null && response.data?.video?.comments == null &&
                response.errors.orEmpty().any { it.message?.trim().equals(C.FAILED_INTEGRITY_CHECK, ignoreCase = true) }
            ) {
                throw CursorUnavailable()
            }
            val comments = response.data?.video?.comments
                ?: error("Replay comments were unavailable")
            val messages = comments.edges.orEmpty().mapNotNull { comment ->
                comment?.node?.let { item ->
                    item.message?.let { message ->
                        val chatMessage = StringBuilder()
                        val emotes = message.fragments?.mapNotNull { fragment ->
                            fragment.text?.let { text ->
                                fragment.emote?.emoteID?.let { id ->
                                    TwitchEmote(
                                        id = id,
                                        begin = chatMessage.codePointCount(0, chatMessage.length),
                                        end = chatMessage.codePointCount(0, chatMessage.length) + text.lastIndex
                                    )
                                }.also { chatMessage.append(text) }
                            }
                        }
                        val badges = message.userBadges?.mapNotNull { badge ->
                            badge.setID?.let { setId ->
                                badge.version?.let { version ->
                                    Badge(
                                        setId = setId,
                                        version = version,
                                    )
                                }
                            }
                        }
                        VideoChatMessage(
                            id = item.id,
                            offsetSeconds = item.contentOffsetSeconds,
                            createdAt = item.createdAt,
                            userId = item.commenter?.id,
                            userLogin = item.commenter?.login,
                            userName = item.commenter?.displayName,
                            message = chatMessage.toString(),
                            color = message.userColor,
                            emotes = emotes,
                            badges = badges,
                            fullMsg = json.encodeToString(item)
                        )
                    }
                }
            }
            ReplayPage(messages, if (comments.pageInfo?.hasNextPage != false) comments.nextCursor else null)
        }
    }

    private fun needsNextPage(position: Long): Boolean {
        if (list.size <= 25) return true
        if (list.size > 100 || (playbackSpeed ?: 1f) <= 1f) return false
        val end = list.last().playbackOffsetMs(createdAt) ?: return false
        return end - position <= 3_000L * (playbackSpeed ?: 1f)
    }

    private fun startJob() {
        messageJob = coroutineScope.launch {
            while (isActive) {
                val message = list.firstOrNull() ?: break
                val messageOffset = message.playbackOffsetMs(createdAt)
                if (messageOffset != null) {
                    var currentPosition: Long
                    while (
                        (getCurrentPosition() ?: 0).let { position ->
                            lastCheckedPosition = position
                            currentPosition = position + startTime
                            currentPosition < messageOffset
                        }
                    ) {
                        // A sub-millisecond wait must still suspend so the UI can advance or cancel playback.
                        val wait = (messageOffset - currentPosition) / (playbackSpeed ?: 1f)
                        delay(wait.toLong().coerceAtLeast(1).milliseconds)
                    }
                    if (!isActive) {
                        break
                    }
                    listener.onReplayMessage(message.asReplayMessage(createdAt), messageOffset - startTime)
                    if (!cursor.isNullOrBlank() && !isLoading && needsNextPage(currentPosition)) {
                        load()
                    }
                } else {
                    if (!isActive) {
                        break
                    }
                }
                list.removeFirst()
                if (list.isEmpty()) retryNotice.bufferDrained()
            }
        }
    }

    fun updatePosition(position: Long) {
        if (started && lastCheckedPosition != position) {
            // Even a single skip can span several pages in a busy chat.
            val beyondBuffer = (isLoading || !cursor.isNullOrBlank()) &&
                (list.lastOrNull()?.playbackOffsetMs(createdAt) ?: Long.MIN_VALUE) < position + startTime
            if (position - lastCheckedPosition !in 0..20000 || beyondBuffer) {
                loadJob?.cancel()
                messageJob?.cancel()
                list.clear()
                load(
                    position + startTime,
                    restoreContext = position - lastCheckedPosition !in 0..20000,
                    forward = position > lastCheckedPosition,
                )
            } else {
                messageJob?.cancel()
                startJob()
            }
            lastCheckedPosition = position
        }
    }

    fun updateSpeed(speed: Float) {
        if (started && playbackSpeed != speed) {
            playbackSpeed = speed
            messageJob?.cancel()
            startJob()
        }
    }

    fun rebindPositionProviders(
        getCurrentPosition: () -> Long?,
        getCurrentSpeed: () -> Float?,
    ) {
        this.getCurrentPosition = getCurrentPosition
        this.getCurrentSpeed = getCurrentSpeed
        if (started && isActive) {
            messageJob?.cancel()
            startJob()
        }
    }

    interface Listener {
        fun onReconnecting(visible: Boolean) {}
        suspend fun onReplayMessage(message: ChatMessage, positionMs: Long) = onChatMessage(message)
        suspend fun onChatMessage(message: ChatMessage) {}
        suspend fun clearMessages() {}
        suspend fun getIntegrityToken() {}
    }
}

/** A failed prefetch is invisible while queued comments can still follow playback. */
internal class ReplayRetryNotice(
    private val scope: CoroutineScope,
    private val onVisibilityChanged: (Boolean) -> Unit,
) {
    private var retrying = false
    private var pending: Job? = null

    fun failed(hasBufferedMessages: Boolean) {
        retrying = true
        if (!hasBufferedMessages) bufferDrained()
    }

    fun bufferDrained() {
        if (!retrying || pending != null) return
        pending = scope.launch {
            delay(2_000L)
            onVisibilityChanged(true)
        }
    }

    fun reset() {
        if (!retrying) return
        retrying = false
        pending?.cancel()
        pending = null
        onVisibilityChanged(false)
    }
}
