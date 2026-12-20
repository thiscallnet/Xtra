package com.github.andreyasadchy.xtra.ui.multiview.chat

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.ui.multiview.CombinedChatPresentationPolicy
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessage
import com.github.andreyasadchy.xtra.ui.chat.v2.session.ActiveChatSession
import com.github.andreyasadchy.xtra.ui.chat.v2.session.ChatSessionHandle
import com.github.andreyasadchy.xtra.ui.chat.v2.session.ChatTimelineDelta
import com.github.andreyasadchy.xtra.ui.chat.v2.session.LiveChatSessionSpec
import com.github.andreyasadchy.xtra.util.ChatBatchingPreferences
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.TreeMap

class CombinedChatViewModel(
    private val applicationContext: Context,
    private val createSession: (LiveChatSessionSpec) -> ChatSessionHandle,
    private val keepChatOpen: () -> Boolean = {
        applicationContext.prefs().getBoolean(C.PLAYER_KEEP_CHAT_OPEN, false)
    },
    private val sessionScope: CoroutineScope? = null,
) : ViewModel() {
    private val sessions = linkedMapOf<String, ChannelSession>()
    private val messages = TreeMap<CombinedChatMessage, CombinedChatMessage>(
        compareBy<CombinedChatMessage> { it.message.timestampMs }.thenBy { it.sequence },
    )
    private val filteredRows = FilteredChatRows()
    private var sequence = 0L
    private var lifecycleStarted = false
    private val _updates = MutableSharedFlow<Unit>(
        replay = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val updates: SharedFlow<Unit> = _updates
    private val _streamInfoUpdates = MutableStateFlow<Map<String, CombinedChatStreamInfo>>(emptyMap())
    val streamInfoUpdates: StateFlow<Map<String, CombinedChatStreamInfo>> = _streamInfoUpdates
    private val ownerScope: CoroutineScope
        get() = sessionScope ?: viewModelScope

    fun ensureStreams(streams: List<Stream>) {
        val desired = streams.mapNotNull { stream ->
            stableIdentity(stream)?.let { it to stream }
        }.toMap()
        sessions.keys.toList().filterNot(desired::containsKey).forEach { identity ->
            sessions.remove(identity)?.release()
            _streamInfoUpdates.update { it - identity }
            synchronized(messages) {
                filteredRows.invalidate(identity)
                messages.keys.removeAll { it.identity == identity }
            }
        }
        desired.forEach { (identity, stream) ->
            val session = sessions[identity]
            if (session == null) {
                val channelId = stream.channelId?.trim()?.takeIf { it.isNotBlank() } ?: return@forEach
                val channelLogin = stream.channelLogin?.trim()?.takeIf { it.isNotBlank() } ?: return@forEach
                val created = ChannelSession(
                    identity = identity,
                    stream = stream,
                    handle = createSession(
                        LiveChatSessionSpec(
                            channelId = channelId,
                            channelLogin = channelLogin,
                            streamId = stream.id?.takeIf { it.isNotBlank() },
                        ),
                    ),
                )
                sessions[identity] = created
                observe(created)
                if (lifecycleStarted) start(created)
            } else {
                session.stream = stream
            }
        }
        _streamInfoUpdates.update {
            desired.mapValues { (identity, stream) ->
                CombinedChatStreamInfo(
                    identity = identity,
                    title = stream.title,
                    categoryId = stream.gameId,
                    categoryName = stream.gameName,
                )
            }
        }
        _updates.tryEmit(Unit)
    }

    fun onStart() {
        lifecycleStarted = true
        sessions.values.filterNot(ChannelSession::networkActive).forEach(::start)
    }

    fun onStop() {
        lifecycleStarted = false
        if (keepChatOpen()) return
        sessions.values.forEach { it.pause(ownerScope) }
    }

    fun snapshot(filterIdentity: String? = null): List<CombinedChatMessage> {
        return synchronized(messages) {
            if (filterIdentity == null) {
                filteredRows.clear()
                messages.snapshotRows(null) { sessions[it]?.renderGeneration }
            } else {
                filteredRows.snapshot(messages, filterIdentity, sessions[filterIdentity]?.renderGeneration)
            }
        }
    }

    override fun onCleared() {
        sessions.values.forEach(ChannelSession::release)
        sessions.clear()
    }

    private fun observe(session: ChannelSession) {
        session.jobs += ownerScope.launch {
            // Keeping one collector per handle means a second Multiview channel cannot stop or
            // overwrite the first one. Append publications are applied to the channel index.
            session.handle.active.session.attachUi(
                batchIntervalMsFlow = ChatBatchingPreferences.intervalMs(applicationContext),
            ).collect { snapshot ->
                val delta = snapshot.delta as? ChatTimelineDelta.Append
                if (delta != null &&
                    snapshot.version > session.timelineVersion &&
                    delta.evictedCount <= session.renderedMessages.size &&
                    delta.resultingSize == session.renderedMessages.size - delta.evictedCount + delta.messages.size
                ) {
                    appendSession(session, delta, snapshot.version)
                } else {
                    val incoming = if (delta != null && snapshot.messages.isEmpty()) {
                        session.handle.active.session.snapshot()
                    } else {
                        snapshot.messages
                    }
                    replaceSession(session, incoming, snapshot.version)
                }
            }
        }
        session.jobs += ownerScope.launch {
            combine(session.handle.active.catalog.state, session.handle.active.rewardCatalog) { catalog, rewards ->
                catalog.hydrated to rewards
            }.collect { (hydrated, rewards) ->
                session.rewardCatalog = rewards
                if (!hydrated) return@collect
                session.renderGeneration = CombinedChatPresentationPolicy.nextRenderGeneration(session.renderGeneration)
                _updates.tryEmit(Unit)
            }
        }
    }

    private fun start(session: ChannelSession) {
        if (session.networkActive) return
        session.networkActive = true
        session.controlJob?.cancel()
        session.controlJob = ownerScope.launch(Dispatchers.Default) {
            runCatching { session.handle.start() }
                .onFailure { session.networkActive = false }
        }
    }

    private fun appendSession(
        session: ChannelSession,
        delta: ChatTimelineDelta.Append,
        version: Long,
    ) {
        // A removed tile can still have one queued snapshot callback racing with release().
        // Never let that old channel repopulate the combined timeline after replacement.
        if (sessions[session.identity] !== session) return
        synchronized(messages) {
            if (sessions[session.identity] !== session) return
            filteredRows.invalidate(session.identity)
            repeat(delta.evictedCount) {
                val id = session.renderedMessages.keys.firstOrNull() ?: return
                messages.remove(session.renderedMessages.remove(id))
            }
            delta.messages.forEach { message ->
                val added = CombinedChatMessage(
                    identity = session.identity,
                    channelName = displayName(session.stream),
                    message = message,
                    sequence = sequence++,
                    renderGeneration = session.renderGeneration,
                )
                session.renderedMessages[message.id] = added
                messages[added] = added
            }
            session.timelineVersion = version
            trimMessages()
        }
        _updates.tryEmit(Unit)
    }

    private fun replaceSession(session: ChannelSession, incoming: List<ChatMessage>, version: Long) {
        // A removed tile can still have one queued snapshot callback racing with release().
        // Never let that old channel repopulate the combined timeline after replacement.
        if (sessions[session.identity] !== session) return
        synchronized(messages) {
            if (sessions[session.identity] !== session) return
            filteredRows.invalidate(session.identity)
            // Session snapshots are complete, but most publications are a one-message append.
            // Keep the channel index and mutate only IDs that changed so Multiview does not
            // remove/reinsert and globally sort every retained row on each message.
            val incomingById = incoming.associateBy { it.id }
            val previous = session.renderedMessages
            previous.keys.toList().filterNot(incomingById::containsKey).forEach { id ->
                messages.remove(previous.remove(id))
            }
            incomingById.forEach { (id, message) ->
                val old = previous[id]
                if (old == null) {
                    val added = CombinedChatMessage(
                        identity = session.identity,
                        channelName = displayName(session.stream),
                        message = message,
                        sequence = sequence++,
                        renderGeneration = session.renderGeneration,
                    )
                    previous[id] = added
                    messages[added] = added
                } else if (old.message != message) {
                    val wasVisible = messages.remove(old) != null
                    val updated = old.copy(message = message, channelName = displayName(session.stream))
                    previous[id] = updated
                    if (wasVisible) messages[updated] = updated
                }
            }
            trimMessages()
            session.timelineVersion = version
        }
        _updates.tryEmit(Unit)
    }

    private fun trimMessages() {
        // Keep the complete per-channel snapshot indexed so evicted rows are not
        // rediscovered as new. Another channel's append can evict a filtered row.
        while (messages.size > MAX_MESSAGES) {
            messages.pollFirstEntry()?.value?.let { filteredRows.invalidate(it.identity) }
        }
    }

    private fun sessionFor(identity: String): ChannelSession? = sessions[identity]

    fun session(identity: String): ActiveChatSession? = sessions[identity]?.handle?.active

    fun channelId(identity: String): String? = sessions[identity]?.stream?.channelId

    fun rewardCatalog(identity: String): com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatRewardCatalog =
        sessions[identity]?.rewardCatalog ?: com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatRewardCatalog()

    fun invalidateRendering(identity: String?) {
        if (identity == null || sessions[identity] == null) return
        val session = sessions.getValue(identity)
        session.renderGeneration = CombinedChatPresentationPolicy.nextRenderGeneration(session.renderGeneration)
        _updates.tryEmit(Unit)
    }

    fun channelNames(): List<Pair<String, String>> = sessions.values.map { it.identity to displayName(it.stream) }

    private fun displayName(stream: Stream): String {
        return stream.channelName?.takeIf { it.isNotBlank() } ?: stream.channelLogin.orEmpty()
    }

    private fun stableIdentity(stream: Stream): String? {
        return stream.channelId?.takeIf { it.isNotBlank() }?.let { "id:${it.lowercase()}" }
            ?: stream.channelLogin?.trim()?.takeIf { it.isNotBlank() }?.let { "login:${it.lowercase()}" }
            ?: stream.id?.takeIf { it.isNotBlank() }?.let { "stream:${it.lowercase()}" }
    }

    private class ChannelSession(
        val identity: String,
        @Volatile var stream: Stream,
        val handle: ChatSessionHandle,
    ) {
        val jobs = mutableListOf<Job>()
        var renderGeneration: Long = 0L
        var networkActive = false
        var controlJob: Job? = null
        var rewardCatalog: com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatRewardCatalog =
            com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatRewardCatalog()
        val renderedMessages = linkedMapOf<com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessageId, CombinedChatMessage>()
        var timelineVersion: Long = -1L

        fun pause(scope: kotlinx.coroutines.CoroutineScope) {
            if (!networkActive) return
            networkActive = false
            controlJob?.cancel()
            controlJob = null
            controlJob = scope.launch(Dispatchers.Default) {
                runCatching { handle.stop() }
            }
        }

        fun release() {
            jobs.forEach(Job::cancel)
            jobs.clear()
            controlJob?.cancel()
            controlJob = null
            renderedMessages.clear()
            timelineVersion = -1L
            handle.closeAsync()
        }

    }

    companion object {
        private const val MAX_MESSAGES = 500

        val Factory = viewModelFactory {
            initializer {
                val application = this[APPLICATION_KEY] as XtraApp
                val module = application.xtraModule
                CombinedChatViewModel(
                    applicationContext = application.applicationContext,
                    createSession = module.chatSessionManager::createLive,
                )
            }
        }
    }
}

/** Access under the same lock as the combined timeline. */
internal class FilteredChatRows {
    private var identity: String? = null
    private var generation: Long? = null
    private var rows: List<CombinedChatMessage> = emptyList()

    fun clear() {
        identity = null
        rows = emptyList()
    }

    fun invalidate(channel: String) {
        if (channel == identity) clear()
    }

    fun snapshot(
        messages: MutableMap<CombinedChatMessage, CombinedChatMessage>,
        channel: String,
        renderGeneration: Long?,
    ): List<CombinedChatMessage> {
        if (identity != channel || generation != renderGeneration) {
            rows = messages.snapshotRows(channel) { renderGeneration }
            identity = channel
            generation = renderGeneration
        }
        return rows
    }
}

/** A published row is immutable. A render invalidation must never mutate a list
 * that ListAdapter is still comparing on its worker thread. */
internal inline fun MutableMap<CombinedChatMessage, CombinedChatMessage>.snapshotRows(
    filterIdentity: String?,
    generationFor: (String) -> Long?,
): List<CombinedChatMessage> = buildList(if (filterIdentity == null) size else minOf(size, 32)) {
    val filteredGeneration = filterIdentity?.let(generationFor)
    for (entry in this@snapshotRows.entries) {
        val row = entry.value
        if (filterIdentity != null && row.identity != filterIdentity) continue
        val generation = (if (filterIdentity == null) generationFor(row.identity) else filteredGeneration) ?: row.renderGeneration
        // Keep the original sort key and replace only the published value.
        if (generation != row.renderGeneration) entry.setValue(row.copy(renderGeneration = generation))
        add(entry.value)
    }
}

data class CombinedChatMessage(
    val identity: String,
    val channelName: String,
    val message: ChatMessage,
    val sequence: Long,
    val renderGeneration: Long = 0L,
)

data class CombinedChatStreamInfo(
    val identity: String,
    val title: String?,
    val categoryId: String?,
    val categoryName: String?,
)
