package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.model.chat.Badge
import com.github.andreyasadchy.xtra.model.chat.PinnedChatMessage
import com.github.andreyasadchy.xtra.model.gql.chat.PinnedChatMessageResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.Instant

private fun PinnedChatMessageResponse.User?.toChatBadges(): List<Badge>? {
    val displayBadges = this?.displayBadges ?: return null
    return displayBadges.mapNotNull { badge ->
        val setId = badge.setID?.takeIf(String::isNotBlank) ?: return@mapNotNull null
        val version = badge.version?.takeIf(String::isNotBlank) ?: return@mapNotNull null
        Badge(
            setId = setId,
            version = version,
            imageUrl = badge.imageURL,
            title = badge.title,
        )
    }
}

private fun String.timestamp() = runCatching { Instant.parse(this).toEpochMilli() }.getOrNull()

// A missing connection or unreadable payload is different from a confirmed empty list.
internal fun PinnedChatMessageResponse.pinsOrNull(
    cached: List<PinnedChatMessage> = emptyList(),
    fallbackBadges: (String?, String?) -> List<Badge> = { _, _ -> emptyList() },
): List<PinnedChatMessage>? {
    if (!errors.isNullOrEmpty()) return null
    val edges = data?.channel?.pinnedChatMessages?.edges ?: return null
    val pins = edges.mapNotNull { edge ->
        val node = edge.node ?: return@mapNotNull null
        val id = node.id?.takeIf(String::isNotBlank) ?: return@mapNotNull null
        val content = node.pinnedMessage ?: return@mapNotNull null
        val text = content.content?.text?.trim()?.takeIf(String::isNotEmpty) ?: return@mapNotNull null
        val pinner = node.pinnedBy ?: return@mapNotNull null
        val name = pinner.displayName?.takeIf(String::isNotBlank) ?: pinner.login?.takeIf(String::isNotBlank)
            ?: return@mapNotNull null
        val start = node.startsAt?.let { it.timestamp() ?: return@mapNotNull null }
        val end = node.endsAt?.let { it.timestamp() ?: return@mapNotNull null }
        if (start != null && end != null && end <= start) return@mapNotNull null
        val sender = content.sender ?: pinner
        val login = sender.login?.takeIf(String::isNotBlank)
        PinnedChatMessage(
            id = id,
            pinnedBy = name,
            pinnedByBadges = pinner.toChatBadges().orEmpty(),
            text = text,
            sender = sender.displayName?.takeIf(String::isNotBlank) ?: login,
            senderColor = sender.chatColor ?: pinner.chatColor,
            senderBadges = sender.toChatBadges() ?: fallbackBadges(sender.id, login),
            sentAt = content.sentAt?.timestamp(),
            startsAt = start,
            endsAt = end,
            pinnedById = pinner.id,
            pinnedByLogin = pinner.login,
            senderId = sender.id,
            senderLogin = login,
        )
    }
    if (pins.size == edges.size) return pins
    // A pin can temporarily lose its message or pinner. Recover only IDs Twitch
    // still lists and keep honoring any earlier expiry in the partial response.
    val recovered = cached.mapNotNull { previous ->
        if (pins.any { it.id == previous.id }) return@mapNotNull null
        val node = edges.firstOrNull { it.node?.id == previous.id }?.node ?: return@mapNotNull null
        val end = node.endsAt?.timestamp()
        if (end != null && (previous.endsAt == null || end < previous.endsAt)) previous.copy(endsAt = end)
        else previous
    }
    return (pins + recovered).takeIf { it.isNotEmpty() }
}

internal fun PinnedChatMessage.isActiveAt(now: Long): Boolean =
    (startsAt == null || startsAt <= now) && (endsAt == null || endsAt > now)

internal fun List<PinnedChatMessage>.activePin(now: Long): PinnedChatMessage? =
    asSequence().filter { it.isActiveAt(now) }.maxByOrNull { it.startsAt ?: Long.MIN_VALUE }

// Badge instances are recreated on every response. Avoid restarting image loads for unchanged pins.
private fun List<Badge>.sameBadges(other: List<Badge>) = size == other.size && indices.all { index ->
    val a = this[index]
    val b = other[index]
    a.setId == b.setId && a.version == b.version && a.title == b.title && a.imageUrl == b.imageUrl
}

private fun PinnedChatMessage.matches(other: PinnedChatMessage?) = other != null &&
    pinnedByBadges.sameBadges(other.pinnedByBadges) && senderBadges.sameBadges(other.senderBadges) &&
    copy(pinnedByBadges = other.pinnedByBadges, senderBadges = other.senderBadges) == other

// Keep expiry independent of network latency. Returning to chat triggers an immediate refresh.
internal suspend fun observePinnedChat(
    output: MutableStateFlow<PinnedChatMessage?>,
    fetch: suspend (List<PinnedChatMessage>) -> List<PinnedChatMessage>?,
    now: () -> Long = System::currentTimeMillis,
) {
    var cached = emptyList<PinnedChatMessage>()
    output.subscriptionCount.map { it > 0 }.distinctUntilChanged().collectLatest { visible ->
        if (!visible) return@collectLatest
        kotlinx.coroutines.coroutineScope {
            val snapshots = MutableStateFlow(cached)
            launch {
                snapshots.collectLatest { pins ->
                    while (isActive) {
                        val time = now()
                        val active = pins.activePin(time)
                        if (active == null || !active.matches(output.value)) output.value = active
                        val next = pins.asSequence().flatMap { sequenceOf(it.startsAt, it.endsAt) }
                            .filterNotNull().filter { it > time }.minOrNull() ?: break
                        delay(next - time)
                    }
                }
            }
            while (isActive) {
                val result = try {
                    fetch(cached)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                currentCoroutineContext().ensureActive()
                if (result != null) {
                    cached = result
                    snapshots.value = result
                }
                delay(15_000L)
            }
        }
    }
}
