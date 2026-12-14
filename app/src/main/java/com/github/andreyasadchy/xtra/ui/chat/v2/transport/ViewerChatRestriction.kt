package com.github.andreyasadchy.xtra.ui.chat.v2.transport

import android.content.Context
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatEvent
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatUserClearReason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.time.Clock
import kotlin.time.Instant

internal const val VIEWER_CHAT_STATUS_QUERY =
    "query ViewerChatStatus(\$id: ID!) { currentUser { id } user(id: \$id) { id self { banStatus { expiresAt } } } }"

sealed interface ViewerChatRestriction {
    data object Unrestricted : ViewerChatRestriction
    data object Banned : ViewerChatRestriction
    data class Timeout(val seconds: Int) : ViewerChatRestriction
}

internal fun ViewerChatRestriction.noticeText(context: Context): String = when (this) {
    ViewerChatRestriction.Unrestricted -> ""
    ViewerChatRestriction.Banned -> context.getString(R.string.chat_viewer_banned)
    is ViewerChatRestriction.Timeout -> context.getString(
        R.string.chat_viewer_timeout,
        TwitchApiHelper.getDurationFromSeconds(context, seconds.toString()),
    )
}

// Only an explicit null expiry on a confirmed ban means indefinite. Partial GraphQL
// responses and account changes must never produce a false ban notice.
internal fun parseViewerChatRestriction(
    response: JsonObject,
    channelId: String,
    viewerId: String,
    now: Instant = Clock.System.now(),
): ViewerChatRestriction? {
    if ("errors" in response || viewerId.isBlank() || channelId.isBlank()) return null
    val data = response["data"] as? JsonObject ?: return null
    val channel = data["user"] as? JsonObject ?: return null
    if (channel["id"] != JsonPrimitive(channelId) ||
        (data["currentUser"] as? JsonObject)?.get("id") != JsonPrimitive(viewerId)
    ) return null
    val status = (channel["self"] as? JsonObject)?.get("banStatus") ?: return null
    if (status == JsonNull) return ViewerChatRestriction.Unrestricted
    if (status !is JsonObject) return null
    val expiry = status["expiresAt"] as? JsonPrimitive ?: return null
    if (expiry == JsonNull) return ViewerChatRestriction.Banned
    val until = expiry.contentOrNull?.let(Instant::parseOrNull) ?: return null
    val remaining = (until - now).inWholeMilliseconds
    if (remaining <= 0) return null
    return ViewerChatRestriction.Timeout(((remaining - 1) / 1000 + 1).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
}

class ViewerChatNotices(
    private val viewerId: String,
    private val load: suspend () -> ViewerChatRestriction?,
    private val format: (ViewerChatRestriction) -> String,
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    // Store a deadline, not a running timer. Only visible composers need ticks.
    private class Deadline(val millis: Long)
    private val deadline = MutableStateFlow<Deadline?>(null)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val timeoutSeconds = deadline.flatMapLatest { end ->
        flow {
            while (end != null) {
                val remaining = end.millis - nowMillis()
                if (remaining <= 0) break
                emit(((remaining - 1) / 1000 + 1).toInt())
                delay((remaining - 1) % 1000 + 1)
            }
            emit(0)
        }
    }

    fun isViewer(targetId: String?) = viewerId.isNotBlank() && targetId == viewerId

    fun onUnban(targetId: String?) {
        if (isViewer(targetId)) deadline.value = null
    }

    private suspend fun lookup() = try {
        load()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null // Optional lookup must not disconnect chat.
    }

    // Ordinary viewers may not receive channel.unban. Only release the timeout
    // we checked, never a newer one received while the request was in flight.
    suspend fun recheckTimeout() {
        val expected = deadline.value ?: return
        if (expected.millis <= nowMillis()) return
        val status = lookup()
        currentCoroutineContext().ensureActive()
        if (status == ViewerChatRestriction.Unrestricted) deadline.compareAndSet(expected, null)
    }

    fun targetsViewer(event: ChatEvent): Boolean =
        event is ChatEvent.ClearUser && isViewer(event.userId)

    suspend fun notice(event: ChatEvent.ClearUser? = null): String? {
        if (event != null && !targetsViewer(event)) return null
        val restriction = when (event?.reason) {
            ChatUserClearReason.BAN -> ViewerChatRestriction.Banned
            ChatUserClearReason.TIMEOUT -> event.timeoutSeconds?.takeIf { it > 0 }?.let(ViewerChatRestriction::Timeout)
            ChatUserClearReason.MESSAGE_DELETED -> null
            // EventSub clears do not distinguish a timeout from a ban.
            ChatUserClearReason.MESSAGES_CLEARED, null -> lookup()
        }
        currentCoroutineContext().ensureActive()
        // An unavailable status is not evidence that an existing timeout ended.
        if (restriction == null) return null
        deadline.value = (restriction as? ViewerChatRestriction.Timeout)?.let { Deadline(nowMillis() + it.seconds * 1000L) }
        return if (restriction == ViewerChatRestriction.Unrestricted) null else format(restriction)
    }
}
