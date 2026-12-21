package com.github.andreyasadchy.xtra.ui.chat.v2.session

import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatSessionKey
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsLogger
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatEvent
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatCommunityGift
import com.github.andreyasadchy.xtra.ui.chat.v2.transport.ChatTransport
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatDecorationUpdate
import com.github.andreyasadchy.xtra.util.DEFAULT_CHAT_UI_BATCH_INTERVAL_MS
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.cancelAndJoin

/** Owns transport and timeline state. A Fragment can subscribe and disappear without replaying UI work. */
class ChatSession(
    parentScope: CoroutineScope,
    private val transport: ChatTransport,
    maxTimelineSize: Int = 600,
    scrollbackLimit: Int = maxTimelineSize,
    private val onTransportDisconnected: suspend (ChatSessionKey, String?) -> Unit = { _, _ -> },
    private val onDecorationUpdated: suspend (ChatDecorationUpdate) -> Unit = {},
    private val allowMessage: suspend (com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessage) -> Boolean = { true },
    diagnosticsLogger: DiagnosticsLogger? = null,
    private val compressCommunityGiftRecipients: suspend () -> Boolean = { false },
) {
    private val job = SupervisorJob(parentScope.coroutineContext[Job])
    private val scope = CoroutineScope(parentScope.coroutineContext + job)
    suspend fun recheckViewerTimeout() = transport.recheckViewerTimeout()
    val viewerTimeoutSeconds get() = transport.viewerTimeoutSeconds
    val timeline = ChatTimelineStore(scope, maxTimelineSize, scrollbackLimit)
    private val processor = ChatEventProcessor(
        scope = scope,
        store = timeline,
        allowMessage = allowMessage,
        diagnosticsLogger = diagnosticsLogger,
        compressCommunityGiftRecipients = compressCommunityGiftRecipients,
    )
    private val transitionMutex = Mutex()
    private var transportJob: Job? = null
    private var desiredKey: ChatSessionKey? = null
    private var highestAcceptedGeneration = Long.MIN_VALUE
    private var highestAcceptedKey: ChatSessionKey? = null
    private var closed = false

    private val _communityGifts = MutableSharedFlow<ChatCommunityGift>(
        replay = 16,
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val communityGifts: SharedFlow<ChatCommunityGift> = _communityGifts.asSharedFlow()

    val isActive: Boolean
        get() = job.isActive && !closed

    suspend fun start(key: ChatSessionKey) {
        transitionMutex.withLock {
            check(!closed && job.isActive) { "ChatSession is closed" }
            if (key.generation < highestAcceptedGeneration) return
            if (key.generation == highestAcceptedGeneration &&
                highestAcceptedGeneration != Long.MIN_VALUE &&
                key != highestAcceptedKey
            ) return
            if (key == desiredKey && transportJob?.isActive == true) return
            highestAcceptedGeneration = maxOf(highestAcceptedGeneration, key.generation)
            highestAcceptedKey = key
            desiredKey = key
            transportJob?.cancelAndJoin()
            transportJob = null
            processor.activate(key)
            if (desiredKey == key) {
                transportJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        transport.events(key).collect { event ->
                            if (event is ChatEvent.TransportDisconnected) {
                                launch { onTransportDisconnected(key, event.reason) }
                            } else if (event is ChatEvent.DecorationUpdated) {
                                onDecorationUpdated(event.update)
                            } else if (event is ChatEvent.CommunityGift) {
                                processor.submit(key, event)
                                _communityGifts.emit(event.gift)
                            } else {
                                processor.submit(key, event)
                            }
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        onTransportDisconnected(key, e.message)
                    }
                }
            }
        }
    }

    suspend fun stop(key: ChatSessionKey? = null) {
        transitionMutex.withLock {
            if (closed) return
            if (key != null && key != desiredKey) return
            desiredKey = null
            transportJob?.cancelAndJoin()
            transportJob = null
            processor.deactivate()
        }
    }

    suspend fun snapshot(): List<com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessage> = timeline.snapshot()

    fun attachUi(
        batchIntervalMsFlow: StateFlow<Long>? = null,
    ) = ChatUiBatcher(
        versions = timeline.versions,
        snapshot = timeline::versionedSnapshot,
        versionOf = VersionedTimelineSnapshot::version,
        snapshotAfter = timeline::versionedSnapshotAfter,
        batchIntervalMs = DEFAULT_CHAT_UI_BATCH_INTERVAL_MS,
        batchIntervalMsFlow = batchIntervalMsFlow,
    ).flow()

    suspend fun reconcile(key: ChatSessionKey, recent: List<com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessage>) = processor.reconcile(key, recent)

    /** Injects non-message session state through the same generation-aware writer. */
    suspend fun submit(key: ChatSessionKey, event: ChatEvent) = processor.submit(key, event)

    suspend fun close() {
        transitionMutex.withLock {
            if (closed) return
            closed = true
            desiredKey = null
            transportJob?.cancelAndJoin()
            transportJob = null
            // The parent may already have cancelled the processor actor. Its control queue cannot
            // be acknowledged in that state, so deactivate only while the session is alive.
            if (job.isActive && processor.isActive) processor.deactivate()
            job.cancel()
        }
    }
}

interface ChatClock { fun nowMs(): Long }

class WallChatClock : ChatClock { override fun nowMs(): Long = System.currentTimeMillis() }
