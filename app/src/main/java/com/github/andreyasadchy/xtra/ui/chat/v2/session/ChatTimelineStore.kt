package com.github.andreyasadchy.xtra.ui.chat.v2.session

import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatEvent
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessage
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessageId
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAutoModStatus
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatModeration
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatModerationDisplayMode
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatUserClearReason
import com.github.andreyasadchy.xtra.util.ChatRenderDiagnostics
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope

sealed interface TimelineOperation {
    data class Append(val items: List<ChatMessage>) : TimelineOperation
    data class UpsertAutoMod(val item: ChatMessage) : TimelineOperation
    data class Prepend(val items: List<ChatMessage>) : TimelineOperation
    data class Delete(
        val id: ChatMessageId,
        val atMs: Long,
        val displayMode: ChatModerationDisplayMode = ChatModerationDisplayMode.NOTICE,
    ) : TimelineOperation
    data class ClearUser(
        val userId: String?,
        val userLogin: String?,
        val atMs: Long,
        val moderation: ChatModeration,
        val displayMode: ChatModerationDisplayMode,
    ) : TimelineOperation
    data class Clear(val atMs: Long) : TimelineOperation
    data class Replace(val items: List<ChatMessage>) : TimelineOperation
    class RequestSnapshot(val result: CompletableDeferred<List<ChatMessage>>) : TimelineOperation
    class RequestVersionedSnapshot(
        val result: CompletableDeferred<VersionedTimelineSnapshot>,
        val afterVersion: Long? = null,
    ) : TimelineOperation
    data class Reconcile(val recent: List<ChatMessage>) : TimelineOperation
}

internal data class ScrollbackWindow(val anchor: ChatMessageId, val page: ScrollbackPage?)

private class ReadScrollback(
    val anchor: ChatMessageId,
    val before: Int,
    val previous: ScrollbackPage?,
    val result: CompletableDeferred<ScrollbackWindow>,
) : TimelineOperation

sealed interface ChatTimelineDelta {
    /** The messages list is the tail to append, not a replacement for the current window. */
    data class Append(
        val messages: List<ChatMessage>,
        val evictedCount: Int,
        val resultingSize: Int,
    ) : ChatTimelineDelta

    data object Full : ChatTimelineDelta
}

/**
 * For an append delta, [messages] is intentionally empty. Consumers keep their own window and
 * use the delta; initial snapshots and full reconciliations contain the complete window.
 */
data class VersionedTimelineSnapshot(
    val version: Long,
    val messages: List<ChatMessage>,
    val delta: ChatTimelineDelta? = null,
    /** The exact consumer version an append delta extends. */
    val baseVersion: Long? = null,
)

/** The only mutable owner of the live message tail. Asset work is deliberately absent here. */
class ChatTimelineStore(
    scope: CoroutineScope,
    private val maxSize: Int = 600,
    scrollbackLimit: Int = maxSize,
) {
    private val archive = ChatScrollback(scrollbackLimit - maxSize)
    internal val windowSize get() = maxSize
    @Volatile internal var archiveEnd = 0L
        private set
    internal val discarded get() = archive.discarded
    @Volatile internal var hasOlder = false
        private set
    internal val hasScrollback = scrollbackLimit > maxSize

    internal suspend fun readWindow(
        anchor: ChatMessageId,
        before: Int,
        previous: ScrollbackPage? = null,
    ): ScrollbackWindow {
        val result = CompletableDeferred<ScrollbackWindow>()
        operations.send(ReadScrollback(anchor, before, previous, result))
        return result.await()
    }

    private val operations = Channel<TimelineOperation>(capacity = 4096)
    private val _version = MutableStateFlow(0L)
    val versions: Flow<Long> = _version.asStateFlow()

    init {
        scope.launch {
            val items = ArrayDeque<ChatMessage>(maxSize)
            val ids = HashSet<com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessageId>(maxSize * 2)
            // These tombstones belong to the active generation. Replace(emptyList()) is the
            // processor's generation boundary and resets them before a new channel is accepted.
            val deletedMessages = LinkedHashMap<ChatMessageId, ChatModerationDisplayMode>(MODERATION_TOMBSTONE_LIMIT)
            val clearedUsers = UserClearIndex()
            val changes = ArrayDeque<TimelineChange>(TIMELINE_CHANGE_HISTORY_LIMIT)
            var globallyClearedAt: Long? = null
            var version = 0L
            for (operation in operations) {
                when (operation) {
                    is ReadScrollback -> {
                        // Resolve the anchor and page against the same moderation state.
                        val anchor = operation.survivingAnchor(ids, archive)
                        val page = archive.page(anchor, operation.before, items, maxSize)
                        operation.result.complete(ScrollbackWindow(anchor, page))
                        continue
                    }
                    is TimelineOperation.RequestSnapshot -> {
                        val snapshot = items.toList()
                        ChatRenderDiagnostics.recordTimelineSnapshot(items.size, snapshot.size)
                        operation.result.complete(snapshot)
                        continue
                    }
                    is TimelineOperation.RequestVersionedSnapshot -> {
                        val delta = operation.afterVersion?.let {
                            deltaSince(it, version, items.size, changes)
                        }
                        val messages = if (delta is ChatTimelineDelta.Append) {
                            ChatRenderDiagnostics.recordTimelineSnapshot(0, 0)
                            emptyList()
                        } else {
                            val snapshot = items.toList()
                            ChatRenderDiagnostics.recordTimelineSnapshot(items.size, snapshot.size)
                            snapshot
                        }
                        operation.result.complete(
                            VersionedTimelineSnapshot(
                                version = version,
                                messages = messages,
                                delta = delta,
                                baseVersion = operation.afterVersion.takeIf { delta is ChatTimelineDelta.Append },
                            ),
                        )
                        continue
                    }
                    is TimelineOperation.Append -> {
                        val appended = ArrayList<ChatMessage>(operation.items.size)
                        var mergedExisting = false
                        operation.items.forEach { item ->
                            val clear = clearedUsers.match(item)
                            if (isSuppressed(item, deletedMessages, clear, globallyClearedAt)) return@forEach
                            if (item.isAutoModHoldNotice &&
                                items.any { autoModMessage -> isMatchingAutoModFallbackNotice(item, autoModMessage) }
                            ) return@forEach
                            val duplicateIndex = duplicateRewardIndex(item, items)
                            if (duplicateIndex >= 0) {
                                val existing = items.elementAt(duplicateIndex)
                                val merged = mergeDuplicateReward(existing, item)
                                if (merged != existing) {
                                    val strike = clearedUsers.match(merged, strikesOnly = true)
                                    replaceAt(items, ids, duplicateIndex, decorate(merged, deletedMessages, strike))
                                    mergedExisting = true
                                }
                                return@forEach
                            }
                            if (hasScrollback && item.id in archive) {
                                archive.update(item.id) { existing ->
                                    if (existing.autoModStatus == null) existing else {
                                        mergedExisting = true
                                        item.copy(autoModStatus = ChatAutoModStatus.APPROVED, moderation = existing.moderation)
                                    }
                                }
                            } else if (ids.add(item.id)) {
                                val decorated = decorate(item, deletedMessages, clear)
                                items.addLast(decorated)
                                appended += decorated
                            } else {
                                val duplicateIndex = items.indexOfFirst { it.id == item.id }
                                if (duplicateIndex >= 0 && items.elementAt(duplicateIndex).autoModStatus != null) {
                                    val approved = decorate(
                                        item.copy(autoModStatus = ChatAutoModStatus.APPROVED),
                                        deletedMessages,
                                        clear,
                                    )
                                    replaceAt(items, ids, duplicateIndex, approved)
                                    mergedExisting = true
                                }
                            }
                        }
                        val evicted = trimToSize(items, ids)
                        version++
                        recordChange(
                            changes,
                            TimelineChange(
                                version,
                                if (mergedExisting) ChatTimelineDelta.Full
                                else ChatTimelineDelta.Append(appended, evicted, items.size),
                            ),
                        )
                        _version.value = version
                        continue
                    }
                    is TimelineOperation.UpsertAutoMod -> {
                        val status = operation.item.autoModStatus ?: continue
                        val clear = clearedUsers.match(operation.item)
                        if (isSuppressed(operation.item, deletedMessages, clear, globallyClearedAt)) continue
                        val removedFallbackNotice = removeLocalAutoModFallbackNotice(operation.item, items, ids)
                        fun updatedMessage(existing: ChatMessage): ChatMessage = when {
                            existing.autoModStatus == null -> existing.copy(
                                autoModStatus = status.takeUnless { it == ChatAutoModStatus.HELD }
                                    ?: ChatAutoModStatus.APPROVED,
                            )
                            existing.autoModStatus != ChatAutoModStatus.HELD &&
                                status == ChatAutoModStatus.HELD -> existing
                            else -> operation.item.copy(moderation = existing.moderation ?: operation.item.moderation)
                        }
                        if (operation.item.id in archive) {
                            archive.update(operation.item.id, ::updatedMessage)
                            version++
                            recordChange(changes, TimelineChange(version, ChatTimelineDelta.Full))
                            _version.value = version
                            continue
                        }
                        val existingIndex = items.indexOfFirst { it.id == operation.item.id }
                        if (existingIndex >= 0) {
                            val existing = items.elementAt(existingIndex)
                            val updated = updatedMessage(existing)
                            if (updated != existing || removedFallbackNotice) {
                                if (updated != existing) {
                                    val strike = clearedUsers.match(updated, strikesOnly = true)
                                    replaceAt(items, ids, existingIndex, decorate(updated, deletedMessages, strike))
                                }
                                version++
                                recordChange(changes, TimelineChange(version, ChatTimelineDelta.Full))
                                _version.value = version
                            }
                        } else if (ids.add(operation.item.id)) {
                            val added = decorate(operation.item, deletedMessages, clear)
                            items.addLast(added)
                            val evicted = trimToSize(items, ids)
                            version++
                            recordChange(
                                changes,
                                TimelineChange(
                                    version,
                                    if (removedFallbackNotice) ChatTimelineDelta.Full
                                    else ChatTimelineDelta.Append(listOf(added), evicted, items.size),
                                ),
                            )
                            _version.value = version
                        } else if (removedFallbackNotice) {
                            version++
                            recordChange(changes, TimelineChange(version, ChatTimelineDelta.Full))
                            _version.value = version
                        }
                        continue
                    }
                    is TimelineOperation.Prepend -> for (item in operation.items.asReversed()) {
                        val clear = clearedUsers.match(item)
                        if (isSuppressed(item, deletedMessages, clear, globallyClearedAt)) continue
                        val duplicateIndex = duplicateRewardIndex(item, items)
                        if (duplicateIndex >= 0) {
                            val existing = items.elementAt(duplicateIndex)
                            val merged = mergeDuplicateReward(existing, item)
                            if (merged != existing) {
                                val strike = clearedUsers.match(merged, strikesOnly = true)
                                replaceAt(items, ids, duplicateIndex, decorate(merged, deletedMessages, strike))
                            }
                            continue
                        }
                        if ((!hasScrollback || item.id !in archive) && ids.add(item.id)) {
                            items.addFirst(decorate(item, deletedMessages, clear))
                        } else {
                            val duplicateIndex = items.indexOfFirst { it.id == item.id }
                            if (duplicateIndex >= 0 && items.elementAt(duplicateIndex).autoModStatus != null) {
                                replaceAt(
                                    items,
                                    ids,
                                    duplicateIndex,
                                    decorate(item.copy(autoModStatus = ChatAutoModStatus.APPROVED), deletedMessages, clear),
                                )
                            }
                        }
                    }
                    is TimelineOperation.Delete -> {
                        // The notice arrives separately. Keep late history eligible and the append cursor intact.
                        if (operation.displayMode == ChatModerationDisplayMode.NOTICE) continue
                        archive.delete(operation.id, operation.displayMode)
                        when (operation.displayMode) {
                            ChatModerationDisplayMode.NOTICE -> Unit
                            ChatModerationDisplayMode.HIDE -> {
                                deletedMessages[operation.id] = ChatModerationDisplayMode.HIDE
                                if (ids.remove(operation.id)) items.removeIf { it.id == operation.id }
                            }
                            ChatModerationDisplayMode.STRIKETHROUGH -> {
                                deletedMessages[operation.id] = ChatModerationDisplayMode.STRIKETHROUGH
                                val deleted = ChatModeration(ChatUserClearReason.MESSAGE_DELETED)
                                val decorated = items.map { item ->
                                    if (item.id == operation.id && item.moderation == null) {
                                        item.copy(moderation = deleted)
                                    } else {
                                        item
                                    }
                                }
                                items.clear()
                                items.addAll(decorated)
                            }
                        }
                        if (deletedMessages.size > MODERATION_TOMBSTONE_LIMIT) {
                            deletedMessages.remove(deletedMessages.entries.first().key)
                        }
                    }
                    is TimelineOperation.ClearUser -> {
                        if (operation.userId == null && operation.userLogin == null) continue
                        if (operation.displayMode == ChatModerationDisplayMode.NOTICE) continue
                        archive.clearUser(operation)
                        clearedUsers.add(operation)
                        when (operation.displayMode) {
                            ChatModerationDisplayMode.NOTICE -> Unit
                            ChatModerationDisplayMode.HIDE -> items.removeIf { item ->
                                val removed = operation.matches(item)
                                if (removed) ids.remove(item.id)
                                removed
                            }
                            ChatModerationDisplayMode.STRIKETHROUGH -> {
                                val decorated = items.map { item ->
                                    if (operation.matches(item) && item.moderation == null) {
                                        item.copy(moderation = operation.moderation)
                                    } else {
                                        item
                                    }
                                }
                                items.clear()
                                items.addAll(decorated)
                            }
                        }
                    }
                    is TimelineOperation.Clear -> {
                        val previous = globallyClearedAt
                        if (previous == null || operation.atMs > previous) {
                            globallyClearedAt = operation.atMs
                        }
                        archive.clear()
                        items.clear(); ids.clear()
                    }
                    is TimelineOperation.Replace -> {
                        archive.clear()
                        items.clear(); ids.clear()
                        deletedMessages.clear()
                        clearedUsers.clear()
                        globallyClearedAt = null
                        operation.items.forEach { if (ids.add(it.id)) items.addLast(it) }
                    }
                    is TimelineOperation.Reconcile -> {
                        val mergedById = LinkedHashMap<ChatMessageId, ChatMessage>()
                        (items.toList() + operation.recent.mapNotNull {
                            val clear = clearedUsers.match(it)
                            if (isSuppressed(it, deletedMessages, clear, globallyClearedAt)) null
                            else decorate(it, deletedMessages, clear)
                        }).forEach { item ->
                            val existing = mergedById[item.id]
                            when {
                                existing == null -> mergedById[item.id] = item
                                existing.autoModStatus != null && item.autoModStatus == null ->
                                    mergedById[item.id] = item.copy(autoModStatus = ChatAutoModStatus.APPROVED)
                            }
                        }
                        val merged = mergedById.values.sortedBy { it.timestampMs }
                        val reconciled = ArrayList<ChatMessage>(merged.size)
                        merged.forEach { item ->
                            val duplicateIndex = duplicateRewardIndex(item, reconciled)
                            if (duplicateIndex < 0) {
                                reconciled += item
                            } else {
                                reconciled[duplicateIndex] = mergeDuplicateReward(reconciled[duplicateIndex], item)
                            }
                        }
                        reconciled.sortBy { it.timestampMs }
                        items.clear(); ids.clear()
                        reconciled.forEach {
                            if ((!hasScrollback || it.id !in archive) && ids.add(it.id)) items.addLast(it)
                        }
                    }
                }
                trimToSize(items, ids)
                version++
                recordChange(changes, TimelineChange(version, ChatTimelineDelta.Full))
                _version.value = version
            }
        }
    }

    private fun ReadScrollback.survivingAnchor(live: Set<ChatMessageId>, archive: ChatScrollback): ChatMessageId {
        val rows = previous?.messages ?: return anchor
        fun retained(id: ChatMessageId) = id in live || id in archive
        if (retained(anchor)) return anchor
        val index = rows.indexOfFirst { it.id == anchor }
        if (index < 0) return anchor
        // Prefer the following row on ties. A timeout can hide several adjacent rows.
        for (distance in 1 until rows.size) {
            rows.getOrNull(index + distance)?.id?.takeIf(::retained)?.let { return it }
            rows.getOrNull(index - distance)?.id?.takeIf(::retained)?.let { return it }
        }
        // The entire page expired. The archive will clamp to the oldest available row.
        return anchor
    }

    private fun trimToSize(
        items: ArrayDeque<ChatMessage>,
        ids: HashSet<ChatMessageId>,
    ): Int {
        var evicted = 0
        while (items.size > maxSize) {
            val removed = items.removeFirst()
            ids.remove(removed.id)
            if (hasScrollback) archive.append(removed)
            evicted++
        }
        archiveEnd = archive.discarded + archive.size
        hasOlder = archive.size > 0
        return evicted
    }

    private fun removeLocalAutoModFallbackNotice(
        item: ChatMessage,
        items: ArrayDeque<ChatMessage>,
        ids: HashSet<ChatMessageId>,
    ): Boolean {
        val matchingNotice = items.asSequence()
            .filter { notice -> isMatchingAutoModFallbackNotice(notice, item) }
            .minByOrNull { notice -> kotlin.math.abs(notice.timestampMs - item.timestampMs) }
            ?: return false
        items.remove(matchingNotice)
        ids.remove(matchingNotice.id)
        return true
    }

    private fun isMatchingAutoModFallbackNotice(notice: ChatMessage, item: ChatMessage): Boolean =
        notice.isAutoModHoldNotice &&
            item.autoModStatus != null &&
            notice.channelId == item.channelId &&
            (notice.autoModSubmission == null || notice.autoModSubmission == item.rawText) &&
            kotlin.math.abs(notice.timestampMs - item.timestampMs) <= AUTOMOD_LOCAL_NOTICE_WINDOW_MS

    private fun recordChange(changes: ArrayDeque<TimelineChange>, change: TimelineChange) {
        if (change.delta == ChatTimelineDelta.Full) changes.clear()
        changes.addLast(change)
        while (changes.size > TIMELINE_CHANGE_HISTORY_LIMIT) changes.removeFirst()
    }

    private fun deltaSince(
        afterVersion: Long,
        currentVersion: Long,
        currentSize: Int,
        changes: ArrayDeque<TimelineChange>,
    ): ChatTimelineDelta {
        if (afterVersion == currentVersion) return ChatTimelineDelta.Append(emptyList(), 0, currentSize)
        if (afterVersion < 0 || afterVersion > currentVersion) return ChatTimelineDelta.Full
        val required = currentVersion - afterVersion
        if (required > changes.size) return ChatTimelineDelta.Full

        if (required == 1L) return changes.last().delta
        var expectedVersion = afterVersion + 1
        var evictedCount = 0
        val appended = ArrayList<ChatMessage>()
        // Versions are contiguous. Only visit the suffix the reader has missed.
        for (index in changes.size - required.toInt() until changes.size) {
            val change = changes[index]
            if (change.version != expectedVersion) return ChatTimelineDelta.Full
            when (val delta = change.delta) {
                ChatTimelineDelta.Full -> return ChatTimelineDelta.Full
                is ChatTimelineDelta.Append -> {
                    appended.addAll(delta.messages)
                    evictedCount += delta.evictedCount
                }
            }
            expectedVersion++
        }
        return if (expectedVersion == currentVersion + 1) {
            ChatTimelineDelta.Append(appended, evictedCount, currentSize)
        } else {
            ChatTimelineDelta.Full
        }
    }

    private fun isSuppressed(
        message: ChatMessage,
        deletedMessages: Map<ChatMessageId, ChatModerationDisplayMode>,
        clear: TimelineOperation.ClearUser?,
        globallyClearedAt: Long?,
    ): Boolean {
        if (deletedMessages[message.id] == ChatModerationDisplayMode.HIDE) return true
        if (globallyClearedAt?.let { message.timestampMs <= it } == true) return true
        return clear?.displayMode == ChatModerationDisplayMode.HIDE
    }

    private fun decorate(
        message: ChatMessage,
        deletedMessages: Map<ChatMessageId, ChatModerationDisplayMode>,
        clear: TimelineOperation.ClearUser?,
    ): ChatMessage {
        if (message.moderation != null) return message
        if (deletedMessages[message.id] == ChatModerationDisplayMode.STRIKETHROUGH) {
            return message.copy(moderation = ChatModeration(ChatUserClearReason.MESSAGE_DELETED))
        }
        return clear?.let { message.copy(moderation = it.moderation) } ?: message
    }

    /**
     * Pair the oldest unmatched input and notice in the retained tail. Twitch supplies no
     * shared ID: chat has a message ID, while Hermes/EventSub supplies a redemption ID.
     * Their timestamps describe different stages of processing, so timestamp proximity
     * cannot decide whether they are the same redemption. Each source contributes once;
     * same-source events and already paired rows must remain separate.
     */
    private fun duplicateRewardIndex(message: ChatMessage, existing: Collection<ChatMessage>): Int {
        val redemptionId = message.rewardRedemptionId
        if (redemptionId != null) {
            val matchingId = existing.indexOfFirst {
                it.channelId == message.channelId && it.rewardRedemptionId == redemptionId
            }
            if (matchingId >= 0) return matchingId
        }

        val rewardId = message.rewardId ?: return -1
        val userId = message.user?.id ?: return -1
        val input = normalizedRewardInput(message.rawText) ?: return -1
        return existing.indexOfFirst { other ->
            other.channelId == message.channelId &&
                other.rewardId == rewardId &&
                other.user?.id == userId &&
                sameRewardInputOrTruncatedChatCopy(other, message, input) &&
                !other.rewardSourcesMerged && !message.rewardSourcesMerged &&
                // Each input pairs with one notice. Repeated identical inputs and separate
                // notices are distinct redemptions even when their input is identical.
                isSyntheticRedemption(other) != isSyntheticRedemption(message) &&
                (other.rewardRedemptionId == null || message.rewardRedemptionId == null)
        }
    }

    /** Provider payloads can pad the same input differently from the rendered chat text. */
    private fun normalizedRewardInput(text: String?): String? =
        text?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * Tangia can publish a chat copy truncated to its message limit while the reward feed keeps
     * the full text input. Only accept a prefix match for a long chat copy with a substantial
     * omitted suffix; short prefix collisions remain separate redemptions.
     */
    private fun sameRewardInputOrTruncatedChatCopy(
        existing: ChatMessage,
        incoming: ChatMessage,
        incomingInput: String,
    ): Boolean {
        val existingInput = normalizedRewardInput(existing.rawText) ?: return false
        if (existingInput == incomingInput) return true

        val syntheticIsExisting = when {
            isSyntheticRedemption(existing) -> true
            isSyntheticRedemption(incoming) -> false
            else -> return false
        }
        val synthetic = if (syntheticIsExisting) existing else incoming
        val chatCopy = if (syntheticIsExisting) incomingInput else existingInput
        val rawInput = normalizedRewardInput(synthetic.rawText) ?: return false
        if (chatCopy.length < MIN_TRUNCATED_CHAT_COPY_LENGTH) return false
        if (rawInput.length - chatCopy.length < MIN_TRUNCATED_CHAT_SUFFIX_LENGTH) return false
        return rawInput.startsWith(chatCopy)
    }

    private fun isSyntheticRedemption(message: ChatMessage): Boolean =
        message.noticeType == "channel_points_custom_reward_redemption"

    private fun mergeDuplicateReward(existing: ChatMessage, incoming: ChatMessage): ChatMessage {
        val existingSynthetic = isSyntheticRedemption(existing)
        val incomingSynthetic = isSyntheticRedemption(incoming)
        val preferIncoming = existingSynthetic && !incomingSynthetic
        val preferred = if (preferIncoming) incoming else existing
        val supplemental = if (preferIncoming) existing else incoming
        val preferredUser = preferred.user
        val supplementalUser = supplemental.user
        val mergedUser = when {
            preferredUser == null -> supplementalUser
            supplementalUser == null -> preferredUser
            else -> preferredUser.copy(
                id = preferredUser.id ?: supplementalUser.id,
                login = preferredUser.login ?: supplementalUser.login,
                displayName = preferredUser.displayName ?: supplementalUser.displayName,
                color = preferredUser.color ?: supplementalUser.color,
            )
        }
        return preferred.copy(
            user = mergedUser,
            badges = preferred.badges.ifEmpty { supplemental.badges },
            segments = preferred.segments.ifEmpty { supplemental.segments },
            rawText = preferred.rawText?.takeIf { it.isNotEmpty() } ?: supplemental.rawText,
            reply = preferred.reply ?: supplemental.reply,
            source = preferred.source ?: supplemental.source,
            rewardId = preferred.rewardId ?: supplemental.rewardId,
            rewardTitle = preferred.rewardTitle ?: supplemental.rewardTitle,
            rewardCost = preferred.rewardCost ?: supplemental.rewardCost,
            rewardImageUrl = preferred.rewardImageUrl ?: supplemental.rewardImageUrl,
            rewardRedemptionId = preferred.rewardRedemptionId ?: supplemental.rewardRedemptionId,
            rewardSourcesMerged = existing.rewardSourcesMerged || incoming.rewardSourcesMerged ||
                existingSynthetic != incomingSynthetic,
            systemText = preferred.systemText ?: supplemental.systemText,
            moderation = preferred.moderation ?: supplemental.moderation,
        )
    }

    private fun replaceAt(
        items: ArrayDeque<ChatMessage>,
        ids: MutableSet<ChatMessageId>,
        index: Int,
        replacement: ChatMessage,
    ) {
        val previous = items.set(index, replacement)
        if (previous.id != replacement.id) {
            ids.remove(previous.id)
            ids.add(replacement.id)
        }
    }

    private class UserClearIndex {
        private class Entry(val order: Long, val clear: TimelineOperation.ClearUser)

        // String.lowercase() can expand characters and differs from equals(ignoreCase = true).
        private class Login(val value: String) {
            override fun equals(other: Any?) = other is Login && value.equals(other.value, ignoreCase = true)

            override fun hashCode(): Int {
                var hash = 0
                for (char in value) {
                    // Runtimes can compare supplementary letters as code points or as UTF-16 units.
                    val folded = if (char.isSurrogate()) 0 else char.uppercaseChar().lowercaseChar().code
                    hash = 31 * hash + folded
                }
                return hash
            }
        }

        private val retained = ArrayDeque<Entry>()
        private val byId = HashMap<String, ArrayDeque<Entry>>()
        private val byLogin = HashMap<Login, ArrayDeque<Entry>>()
        private var nextOrder = 0L

        fun add(clear: TimelineOperation.ClearUser) {
            val entry = Entry(nextOrder++, clear)
            retained.addLast(entry)
            clear.userId?.let { byId.getOrPut(it) { ArrayDeque(1) }.addLast(entry) }
            clear.userLogin?.let { byLogin.getOrPut(Login(it)) { ArrayDeque(1) }.addLast(entry) }
            if (retained.size > MODERATION_TOMBSTONE_LIMIT) {
                val oldest = retained.removeFirst().clear
                oldest.userId?.let { byId.evict(it) }
                oldest.userLogin?.let { byLogin.evict(Login(it)) }
            }
        }

        private fun <K> MutableMap<K, ArrayDeque<Entry>>.evict(key: K) {
            val bucket = getValue(key)
            bucket.removeFirst()
            if (bucket.isEmpty()) remove(key)
        }

        fun clear() {
            retained.clear()
            byId.clear()
            byLogin.clear()
        }

        // Merges can change the user or timestamp. Re-decorate those rows without reapplying hides.
        fun match(message: ChatMessage, strikesOnly: Boolean = false): TimelineOperation.ClearUser? {
            if (retained.isEmpty()) return null
            val user = message.user ?: return null
            val idMatch = user.id?.let { byId[it] }?.match(message.timestampMs, strikesOnly)
            if (idMatch?.clear?.displayMode == ChatModerationDisplayMode.HIDE) return idMatch.clear
            val loginMatch = user.login?.takeIf { byLogin.isNotEmpty() }?.let { byLogin[Login(it)] }
                ?.match(message.timestampMs, strikesOnly) ?: return idMatch?.clear
            // A hide wins regardless of age. Strikes compete by arrival order, not event time.
            return if (loginMatch.clear.displayMode == ChatModerationDisplayMode.HIDE ||
                idMatch == null || loginMatch.order > idMatch.order
            ) loginMatch.clear else idMatch.clear
        }

        private fun ArrayDeque<Entry>.match(timestampMs: Long, strikesOnly: Boolean): Entry? {
            var strike: Entry? = null
            for (index in lastIndex downTo 0) {
                val entry = this[index]
                if (timestampMs > entry.clear.atMs) continue
                if (entry.clear.displayMode == ChatModerationDisplayMode.HIDE) {
                    if (!strikesOnly) return entry
                } else if (strike == null) {
                    if (strikesOnly) return entry
                    strike = entry
                }
            }
            return strike
        }
    }

    private fun TimelineOperation.ClearUser.matches(message: ChatMessage): Boolean =
        message.timestampMs <= atMs &&
            ((userId != null && message.user?.id == userId) ||
                (userLogin != null && message.user?.login?.equals(userLogin, ignoreCase = true) == true))

    private companion object {
        const val AUTOMOD_LOCAL_NOTICE_WINDOW_MS = 30_000L
        const val MIN_TRUNCATED_CHAT_COPY_LENGTH = 256
        const val MIN_TRUNCATED_CHAT_SUFFIX_LENGTH = 32
        const val MODERATION_TOMBSTONE_LIMIT = 4096
        // At the measured 11.7 messages/sec this covers roughly 90 seconds while retaining at
        // most 1,024 append records. Collectors outside that window safely request a full tail.
        const val TIMELINE_CHANGE_HISTORY_LIMIT = 1024
    }

    private data class TimelineChange(
        val version: Long,
        val delta: ChatTimelineDelta,
    )

    suspend fun apply(operation: TimelineOperation) = operations.send(operation)

    suspend fun snapshot(): List<ChatMessage> {
        val result = CompletableDeferred<List<ChatMessage>>()
        operations.send(TimelineOperation.RequestSnapshot(result))
        return result.await()
    }

    suspend fun versionedSnapshot(): VersionedTimelineSnapshot {
        val result = CompletableDeferred<VersionedTimelineSnapshot>()
        operations.send(TimelineOperation.RequestVersionedSnapshot(result))
        return result.await()
    }

    suspend fun versionedSnapshotAfter(afterVersion: Long): VersionedTimelineSnapshot {
        val result = CompletableDeferred<VersionedTimelineSnapshot>()
        operations.send(TimelineOperation.RequestVersionedSnapshot(result, afterVersion))
        return result.await()
    }

    suspend fun accept(event: ChatEvent) {
        when (event) {
            is ChatEvent.Message -> apply(TimelineOperation.Append(listOf(event.message)))
            is ChatEvent.AutoModMessage -> apply(TimelineOperation.UpsertAutoMod(event.message))
            is ChatEvent.Notice -> apply(TimelineOperation.Append(listOf(event.message)))
            is ChatEvent.Delete -> apply(
                TimelineOperation.Delete(
                    id = event.messageId,
                    atMs = event.receivedAtMs,
                    displayMode = event.displayMode,
                ),
            )
            // Notice-only moderation keeps the timeline unchanged. Other display modes are
            // applied here so append/reconcile and live events share the same user boundary.
            is ChatEvent.ClearUser -> apply(
                TimelineOperation.ClearUser(
                    userId = event.userId,
                    userLogin = event.userLogin,
                    atMs = event.receivedAtMs,
                    moderation = ChatModeration(event.reason, event.timeoutSeconds),
                    displayMode = event.displayMode,
                ),
            )
            is ChatEvent.Clear -> apply(TimelineOperation.Clear(event.receivedAtMs))
            is ChatEvent.SettingsUpdated -> Unit
            is ChatEvent.DecorationUpdated -> Unit
            is ChatEvent.CommunityGift -> Unit
            is ChatEvent.TransportDisconnected -> Unit
        }
    }

}
