package com.github.andreyasadchy.xtra.ui.chat.v2.transport

import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatEvent
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatCommunityGift
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessage
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessageId
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessageKind
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatModerationDisplayMode
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatSessionKey
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatUserClearReason
import com.github.andreyasadchy.xtra.util.chat.ChatReadWebSocket
import com.github.andreyasadchy.xtra.util.chat.ChatUtils
import com.github.andreyasadchy.xtra.util.chat.EventSubWebSocket
import com.github.andreyasadchy.xtra.util.chat.HermesWebSocket
import com.github.andreyasadchy.xtra.util.chat.PubSubUtils
import com.github.andreyasadchy.xtra.util.chat.STVEventApiUtils
import com.github.andreyasadchy.xtra.util.chat.STVEventApiWebSocket
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogBadge
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatDecorationUpdate
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatNamePaint
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatNamePaintShadow
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetKey
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetSpec
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetDimensionsResolver
import com.github.andreyasadchy.xtra.model.chat.Emote as LegacyEmote
import com.github.andreyasadchy.xtra.ui.chat.HappeningNowGiftParser
import com.github.andreyasadchy.xtra.ui.chat.HappeningNowGift
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsLogger
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsCategory
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsField
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsFieldKey
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsPhase
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsSeverity
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsTransport
import com.github.andreyasadchy.xtra.repository.EventSubSubscriptionResult
import com.github.andreyasadchy.xtra.repository.EventSubSubscriptionSpec
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.net.ssl.X509TrustManager
import java.util.concurrent.atomic.AtomicLong

internal fun eventSubSubscriptions(
    channelId: String,
    userId: String?,
    enableRewardRedemptions: Boolean,
    enableModerationActionNotices: Boolean,
    enableAutoModUserEvents: Boolean = false,
): List<EventSubSubscriptionSpec> = buildList {
    val chatCondition = buildMap {
        put("broadcaster_user_id", channelId)
        userId?.takeIf(String::isNotBlank)?.let { put("user_id", it) }
    }
    listOf(
        "channel.chat.message",
        "channel.chat.notification",
        "channel.chat.clear",
        "channel.chat.clear_user_messages",
        "channel.chat.message_delete",
        "channel.chat_settings.update",
    ).forEach { add(EventSubSubscriptionSpec(type = it, condition = chatCondition)) }
    if (enableRewardRedemptions) {
        add(
            EventSubSubscriptionSpec(
                type = "channel.channel_points_custom_reward_redemption.add",
                condition = chatCondition,
            ),
        )
    }
    if (enableAutoModUserEvents && !userId.isNullOrBlank()) {
        add(EventSubSubscriptionSpec(type = "channel.chat.user_message_hold", condition = chatCondition))
        add(EventSubSubscriptionSpec(type = "channel.chat.user_message_update", condition = chatCondition))
    }
    if (enableModerationActionNotices) {
        val channelCondition = mapOf("broadcaster_user_id" to channelId)
        add(EventSubSubscriptionSpec(type = "channel.ban", condition = channelCondition))
        add(EventSubSubscriptionSpec(type = "channel.unban", condition = channelCondition))
    }
}

data class TwitchChatTransportConfig(
    val channelId: String,
    val channelLogin: String,
    val useEventSub: Boolean,
    val accountId: String? = null,
    val gqlClientId: String? = null,
    val gqlToken: String? = null,
    val diagnosticsLogger: DiagnosticsLogger? = null,
    /** Hermes channel rewards preserve the unrestricted legacy no-input path. */
    val enableHermesRewards: Boolean = true,
    /** EventSub redemption events require broadcaster/moderator redemption scopes. */
    val enableRewardRedemptions: Boolean = false,
    /** Actor-attributed ban notices use the optional channel:moderate EventSub scope. */
    val enableModerationActionNotices: Boolean = false,
    /** Sender-side AutoMod events require the authenticated user's user:read:chat scope. */
    val enableAutoModUserEvents: Boolean = false,
    val enableSevenTv: Boolean = true,
    /** Reports this channel's presence through the v2-owned 7TV socket. */
    val updateSevenTvPresence: (suspend (sessionId: String?, self: Boolean) -> Unit)? = null,
    val helixHeaders: Map<String, String> = emptyMap(),
    val networkLibrary: String? = null,
    val showUserNotices: Boolean = true,
    /** Master toggle for single-message deletion notices and retained deleted rows. */
    val showClearMessages: Boolean = true,
    val showClearChat: Boolean = true,
    /** Shared display policy for single deletions and user-level moderation clears. */
    val moderationDisplayMode: () -> ChatModerationDisplayMode = { ChatModerationDisplayMode.NOTICE },
    val joinedMessage: String? = null,
    val viewerNotices: ViewerChatNotices? = null,
    val messageDeletedMessage: String? = null,
    val chatClearedMessage: String? = null,
    val chatTimeoutMessage: ((String, Int) -> String)? = null,
    val chatBanMessage: ((String) -> String)? = null,
    val chatUserMessagesClearedMessage: ((String) -> String)? = null,
    val moderatorBanMessage: ((String, String) -> String)? = null,
    val moderatorTimeoutMessage: ((String, String, Long?) -> String)? = null,
    val moderatorUnbanMessage: ((String, String) -> String)? = null,
    val moderatorActionReason: ((String) -> String)? = null,
)

/**
 * Adapts the existing protocol sockets to the lossless v2 ingress contract.
 * Protocol callbacks only normalize and suspend-send an event; no catalog,
 * image, RecyclerView, or presentation work is performed here.
 */
class TwitchChatTransport(
    private val config: TwitchChatTransportConfig,
    private val trustManager: Lazy<X509TrustManager>,
    private val createSubscription: suspend (Map<String, String>, EventSubSubscriptionSpec, String?) -> EventSubSubscriptionResult? = { _, _, _ -> null },
) : com.github.andreyasadchy.xtra.ui.chat.v2.transport.ChatTransport {
    private val parseDropCount = AtomicLong()
    private val viewerJoinSequence = AtomicLong()
    override suspend fun recheckViewerTimeout() {
        config.viewerNotices?.recheckTimeout()
    }

    override val viewerTimeoutSeconds: Flow<Int>
        get() = config.viewerNotices?.timeoutSeconds ?: super.viewerTimeoutSeconds

    override fun events(session: ChatSessionKey): Flow<ChatEvent> = flow {
        var source = if (config.useEventSub) "eventsub" else "irc"
        val upstream = if (config.useEventSub) eventSubEvents(session).catch { error ->
            // EventSub chat subscriptions are capability-gated per channel. A token can have
            // the scopes but still be unable to subscribe to a channel it does not moderate.
            // Keep the v2 session live by falling back to the same normalized IRC stream.
            if (error is CancellationException) throw error
            source = "irc"
            config.diagnosticsLogger?.takeIf { it.isEnabled }?.event(
                category = DiagnosticsCategory.CHAT,
                severity = DiagnosticsSeverity.WARN,
                transport = DiagnosticsTransport.LOCAL,
                operation = "chat_transport",
                event = "eventsub_fallback",
                phase = DiagnosticsPhase.ERROR,
                code = error.javaClass.simpleName,
            )
            emitAll(ircEvents(session))
        }
        else ircEvents(session)
        var eventCount = 0L
        var messageCount = 0L
        var noticeCount = 0L
        var disconnectCount = 0L
        var reportAtMs = 0L
        try {
            upstream.collect { event ->
                if (config.diagnosticsLogger?.isEnabled == true) {
                    eventCount++
                    if (event is ChatEvent.TransportDisconnected) disconnectCount++
                    if (event is ChatEvent.Message) {
                        messageCount++
                        if (event.message.kind == ChatMessageKind.NOTICE) noticeCount++
                    }
                    val nowMs = System.nanoTime() / 1_000_000L
                    if (reportAtMs == 0L || nowMs - reportAtMs >= CHAT_DIAGNOSTIC_INTERVAL_MS) {
                        reportTransportSummary(source, eventCount, messageCount, noticeCount, disconnectCount)
                        eventCount = 0L
                        messageCount = 0L
                        noticeCount = 0L
                        disconnectCount = 0L
                        reportAtMs = nowMs
                    }
                } else {
                    eventCount = 0L
                    messageCount = 0L
                    noticeCount = 0L
                    disconnectCount = 0L
                    parseDropCount.set(0L)
                    reportAtMs = 0L
                }
                emit(event)
            }
        } finally {
            reportTransportSummary(source, eventCount, messageCount, noticeCount, disconnectCount)
        }
    }

    private fun ircEvents(session: ChatSessionKey): Flow<ChatEvent> = callbackFlow {
        val flowScope = this
        var viewerLookup: Job? = null
        val socket = ChatReadWebSocket(
            channelLogin = config.channelLogin,
            trustManager = trustManager,
            listener = object : ChatReadWebSocket.Listener {
                override suspend fun onConnect() {
                    systemMessage(
                        session,
                        "join",
                        config.joinedMessage,
                        noticeType = "chat_join",
                    )?.let { flowScope.send(it) }
                    viewerLookup?.cancel()
                    viewerLookup = flowScope.launchViewerNotice(session)
                }

                override suspend fun onChatMessage(message: ChatUtils.IRCMessage, userNotice: Boolean) {
                    if (userNotice) {
                        HappeningNowGiftParser.fromIrc(message)?.let { gift ->
                            flowScope.send(ChatEvent.CommunityGift(gift.toChatCommunityGift()))
                        }
                    }
                    if (userNotice && !config.showUserNotices) return
                    val event = TwitchChatEventParser.fromIrc(message, config.channelId)
                    if (event == null) {
                        if (config.diagnosticsLogger?.isEnabled == true) parseDropCount.incrementAndGet()
                    } else {
                        send(event)
                        notifySevenTvPresence(flowScope, event)
                    }
                }

                override suspend fun onClearMessage(message: ChatUtils.IRCMessage) {
                    TwitchChatEventParser.fromIrc(message, config.channelId)?.let { parsedEvent ->
                        val event = applyDeletionDisplay(parsedEvent)
                        send(event)
                        if (shouldShowDeletionNotice(event)) {
                            val eventKey = message.tags["target-msg-id"]
                                ?: message.tags["tmi-sent-ts"]
                                ?: System.nanoTime().toString()
                            systemMessage(session, "delete-$eventKey", config.messageDeletedMessage)?.let { flowScope.send(it) }
                        }
                    }
                }

                override suspend fun onClearChat(message: ChatUtils.IRCMessage) {
                    TwitchChatEventParser.fromIrc(message, config.channelId)?.let { parsedEvent ->
                        val event = applyModerationDisplay(parsedEvent)
                        send(event)
                        if (event is ChatEvent.ClearUser && config.viewerNotices?.targetsViewer(event) == true) {
                            viewerLookup?.cancel()
                            viewerLookup = flowScope.launchViewerNotice(session, event)
                        } else {
                            moderationSystemMessage(session, event)?.let { flowScope.send(it) }
                        }
                    }
                }

                override suspend fun onNotice(message: ChatUtils.IRCMessage) {
                    TwitchChatEventParser.fromIrc(message, config.channelId)?.let { event -> send(event) }
                }

                override suspend fun onRoomState(message: ChatUtils.IRCMessage) {
                    TwitchChatEventParser.fromIrc(message, config.channelId)?.let { event -> send(event) }
                }

                override suspend fun onDisconnect(message: String, fullMsg: String?) {
                    flowScope.send(ChatEvent.TransportDisconnected(message))
                }
            },
        )
        val sevenTv = attachSevenTv(this) { event -> send(event) }
        val hermes = attachHermesRewards(this) { event -> send(event) }
        val connectionJob = socket.connect(this)
        try {
            awaitClose()
        } finally {
            withContext(NonCancellable) {
                socket.disconnect(connectionJob)
                sevenTv?.let { (stv, job) -> stv.disconnect(job) }
                hermes?.let { (hermesSocket, job) -> hermesSocket.disconnect(job) }
            }
        }
    }.buffer(4096, kotlinx.coroutines.channels.BufferOverflow.SUSPEND)

    private fun eventSubEvents(session: ChatSessionKey): Flow<ChatEvent> = callbackFlow {
        val flowScope = this
        var viewerLookup: Job? = null
        val moderationNotices = ModerationNoticeCoalescer(flowScope)
        val socket = EventSubWebSocket(
            trustManager = trustManager,
            listener = object : EventSubWebSocket.Listener {
                override suspend fun onConnect() {
                    systemMessage(
                        session,
                        "join",
                        config.joinedMessage,
                        noticeType = "chat_join",
                    )?.let { flowScope.send(it) }
                    viewerLookup?.cancel()
                    viewerLookup = flowScope.launchViewerNotice(session)
                }

                override suspend fun onWelcomeMessage(sessionId: String) {
                    flowScope.launch {
                        eventSubSubscriptions(
                            channelId = config.channelId,
                            userId = config.accountId,
                            enableRewardRedemptions = config.enableRewardRedemptions,
                            enableModerationActionNotices = config.enableModerationActionNotices,
                            enableAutoModUserEvents = config.enableAutoModUserEvents,
                        ).forEach { subscription ->
                            try {
                                val result = createSubscription(config.helixHeaders, subscription, sessionId)
                                if (result != null && subscription.type in AUTO_MOD_USER_SUBSCRIPTIONS) {
                                    recordAutoModSubscriptionResult(subscription.type, result)
                                }
                                if (result != null && !result.success &&
                                    subscription.type !in OPTIONAL_SUBSCRIPTIONS
                                ) {
                                    error("EventSub ${subscription.type} rejected (HTTP ${result.statusCode})")
                                }
                            } catch (error: CancellationException) {
                                throw error
                            } catch (error: Throwable) {
                                if (subscription.type in AUTO_MOD_USER_SUBSCRIPTIONS) {
                                    recordAutoModSubscriptionFailure(subscription.type, error)
                                }
                                if (subscription.type !in OPTIONAL_SUBSCRIPTIONS) throw error
                                // Optional capabilities must not tear down otherwise valid chat.
                            }
                        }
                    }
                }

                override suspend fun onChatMessage(event: org.json.JSONObject, timestamp: String?) {
                    val chatEvent = TwitchChatEventParser.fromEventSub(event, timestamp)
                    flowScope.send(chatEvent)
                    notifySevenTvPresence(flowScope, chatEvent)
                }

                override suspend fun onUserMessageHold(event: org.json.JSONObject, timestamp: String?) {
                    if (event.optString("broadcaster_user_id") != config.channelId ||
                        config.accountId.isNullOrBlank() || event.optString("user_id") != config.accountId
                    ) {
                        recordAutoModEvent("channel.chat.user_message_hold", "filtered", "identity_mismatch")
                        return
                    }
                    val autoModEvent = TwitchChatEventParser.fromEventSubAutoModHold(event, timestamp)
                    if (autoModEvent == null) {
                        recordAutoModEvent("channel.chat.user_message_hold", "parse_dropped", "invalid_payload")
                        return
                    }
                    flowScope.send(autoModEvent)
                    recordAutoModEvent("channel.chat.user_message_hold", "held", "forwarded")
                }

                override suspend fun onUserMessageUpdate(event: org.json.JSONObject, timestamp: String?) {
                    if (event.optString("broadcaster_user_id") != config.channelId ||
                        config.accountId.isNullOrBlank() || event.optString("user_id") != config.accountId
                    ) {
                        recordAutoModEvent("channel.chat.user_message_update", "filtered", "identity_mismatch")
                        return
                    }
                    val autoModEvent = TwitchChatEventParser.fromEventSubAutoModUpdate(event, timestamp)
                    if (autoModEvent == null) {
                        recordAutoModEvent("channel.chat.user_message_update", "parse_dropped", "invalid_payload")
                        return
                    }
                    flowScope.send(autoModEvent)
                    recordAutoModEvent(
                        "channel.chat.user_message_update",
                        autoModEvent.message.autoModStatus?.name?.lowercase() ?: "unknown",
                        "forwarded",
                    )
                }

                override suspend fun onChannelPointsRewardRedemption(event: org.json.JSONObject, timestamp: String?) {
                    flowScope.send(TwitchChatEventParser.fromEventSubRewardRedemption(event, timestamp))
                }

                override suspend fun onUserNotice(event: org.json.JSONObject, timestamp: String?) {
                    HappeningNowGiftParser.fromEventSub(event, timestamp)?.let { gift ->
                        flowScope.send(ChatEvent.CommunityGift(gift.toChatCommunityGift()))
                    }
                    if (!config.showUserNotices) return
                    flowScope.send(TwitchChatEventParser.fromEventSub(event, timestamp, notice = true))
                }

                override suspend fun onClearChat(event: org.json.JSONObject, timestamp: String?, notificationId: String?) {
                    val clearEvent = applyModerationDisplay(
                        TwitchChatEventParser.fromEventSubClear(event, timestamp, notificationId),
                    )
                    flowScope.send(clearEvent)
                    moderationSystemMessage(session, clearEvent)?.let { flowScope.send(it) }
                }

                override suspend fun onClearUserMessages(event: org.json.JSONObject, timestamp: String?, notificationId: String?) {
                    val clearEvent = applyModerationDisplay(
                        TwitchChatEventParser.fromEventSubClear(event, timestamp, notificationId),
                    )
                    if (clearEvent is ChatEvent.ClearUser && config.viewerNotices?.targetsViewer(clearEvent) == true) {
                        flowScope.send(clearEvent)
                        viewerLookup?.cancel()
                        viewerLookup = flowScope.launchViewerNotice(session, clearEvent)
                    } else if (config.enableModerationActionNotices && clearEvent is ChatEvent.ClearUser) {
                        moderationNotices.clear(
                            event = clearEvent,
                            emitClear = { flowScope.send(clearEvent) },
                            emitFallback = { moderationSystemMessage(session, clearEvent)?.let { flowScope.send(it) } },
                        )
                    } else {
                        flowScope.send(clearEvent)
                        moderationSystemMessage(session, clearEvent)?.let { flowScope.send(it) }
                    }
                }

                override suspend fun onMessageDelete(event: org.json.JSONObject, timestamp: String?) {
                    val deleteEvent = applyDeletionDisplay(
                        TwitchChatEventParser.fromEventSubClear(event, timestamp),
                    )
                    flowScope.send(deleteEvent)
                    if (shouldShowDeletionNotice(deleteEvent)) {
                        systemMessage(session, "delete-${deleteEvent.eventId ?: timestamp ?: System.nanoTime()}", config.messageDeletedMessage)?.let { flowScope.send(it) }
                    }
                }

                override suspend fun onChannelBan(
                    event: org.json.JSONObject,
                    timestamp: String?,
                    notificationId: String?,
                ) {
                    if (!config.enableModerationActionNotices) return
                    val action = TwitchChatEventParser.fromEventSubBan(event, timestamp, notificationId) ?: return
                    val message = moderatorActionSystemMessage(session, action) ?: return
                    moderationNotices.action(action) {
                        flowScope.send(message)
                    }
                }

                override suspend fun onChannelUnban(
                    event: org.json.JSONObject,
                    timestamp: String?,
                    notificationId: String?,
                ) {
                    val targetId = event.optString("user_id")
                    if (config.viewerNotices?.isViewer(targetId) == true) {
                        viewerLookup?.cancel()
                        config.viewerNotices.onUnban(targetId)
                    }
                    if (!config.enableModerationActionNotices) return
                    val action = TwitchChatEventParser.fromEventSubUnban(event, timestamp, notificationId) ?: return
                    moderatorActionSystemMessage(session, action)?.let { message ->
                        moderationNotices.action(action) { flowScope.send(message) }
                    }
                }

                override suspend fun onRoomState(event: org.json.JSONObject, timestamp: String?) {
                    flowScope.send(TwitchChatEventParser.fromEventSubSettings(event, timestamp, config.channelId))
                }

                override suspend fun onDisconnect(message: String, fullMsg: String?) {
                    flowScope.send(ChatEvent.TransportDisconnected(message))
                }
            },
        )
        val sevenTv = attachSevenTv(this) { event -> send(event) }
        val hermes = attachHermesRewards(this) { event -> send(event) }
        val connectionJob = socket.connect(this)
        try {
            awaitClose()
        } finally {
            withContext(NonCancellable) {
                socket.disconnect(connectionJob)
                sevenTv?.let { (stv, job) -> stv.disconnect(job) }
                hermes?.let { (hermesSocket, job) -> hermesSocket.disconnect(job) }
            }
        }
    }.buffer(4096, kotlinx.coroutines.channels.BufferOverflow.SUSPEND)

    private fun attachSevenTv(
        scope: kotlinx.coroutines.CoroutineScope,
        sendEvent: suspend (ChatEvent) -> Unit,
    ): Pair<STVEventApiWebSocket, Job>? {
        if (!config.enableSevenTv) return null
        val socket = STVEventApiWebSocket(
            channelId = config.channelId,
            trustManager = trustManager,
            listener = object : STVEventApiWebSocket.Listener {
                override suspend fun onUpdatePresence(sessionId: String) {
                    notifySevenTvPresence(scope, sessionId, self = true)
                }

                override suspend fun onEmoteSetUpdate(body: org.json.JSONObject) {
                    val result = STVEventApiUtils.parseEmoteSetUpdate(body, useWebp = true, channelSTVEmoteSetId = null)
                        ?: return
                    // The event payload alone does not establish ownership. The catalog
                    // repository routes the set using the actual channel set ID and keeps
                    // unknown sets isolated until an entitlement identifies them.
                    val added = (result.added + result.updated.map { it.second }).mapNotNull {
                        it.toV2Emote(com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatEmoteScope.PERSONAL)
                    }
                        .associateBy { it.name }
                    val removed = (result.removed + result.updated.map { it.first }).mapNotNull { it.name }.toSet()
                    sendEvent(
                        ChatEvent.DecorationUpdated(
                            ChatDecorationUpdate.EmoteSet(
                                setId = result.setId,
                                added = added,
                                removedNames = removed,
                            ),
                        ),
                    )
                }

                override suspend fun onCosmetic(body: org.json.JSONObject) {
                    when (val cosmetic = STVEventApiUtils.parseCosmetic(body, useWebp = true)) {
                        is STVEventApiUtils.Cosmetic.Paint -> sendEvent(
                            ChatEvent.DecorationUpdated(
                                ChatDecorationUpdate.Paint(cosmetic.paint.id ?: return, cosmetic.paint.toChatPaint()),
                            ),
                        )
                        is STVEventApiUtils.Cosmetic.Badge -> sendEvent(
                            cosmetic.badge.toChatBadge()?.let {
                                ChatEvent.DecorationUpdated(ChatDecorationUpdate.Badge(cosmetic.badge.id, it))
                            } ?: return,
                        )
                        null -> Unit
                    }
                }

                override suspend fun onEntitlement(body: org.json.JSONObject) {
                    when (val entitlement = STVEventApiUtils.parseEntitlement(body)) {
                        is STVEventApiUtils.Entitlement.Paint -> sendEvent(
                            ChatEvent.DecorationUpdated(ChatDecorationUpdate.User(entitlement.userId, paintId = entitlement.paintId)),
                        )
                        is STVEventApiUtils.Entitlement.Badge -> sendEvent(
                            ChatEvent.DecorationUpdated(ChatDecorationUpdate.User(entitlement.userId, badgeId = entitlement.badgeId)),
                        )
                        is STVEventApiUtils.Entitlement.EmoteSet -> sendEvent(
                            ChatEvent.DecorationUpdated(ChatDecorationUpdate.User(entitlement.userId, personalEmoteSetId = entitlement.setId)),
                        )
                        null -> Unit
                    }
                }
            },
        )
        return socket to socket.connect(scope)
    }

    private fun reportTransportSummary(
        source: String,
        eventCount: Long,
        messageCount: Long,
        noticeCount: Long,
        disconnectCount: Long,
    ) {
        val logger = config.diagnosticsLogger?.takeIf { it.isEnabled } ?: return
        val parseDrops = parseDropCount.getAndSet(0L)
        if (eventCount == 0L && messageCount == 0L && noticeCount == 0L &&
            disconnectCount == 0L && parseDrops == 0L
        ) return
        logger.event(
            category = DiagnosticsCategory.CHAT,
            severity = if (parseDrops > 0L) DiagnosticsSeverity.WARN else DiagnosticsSeverity.INFO,
            transport = DiagnosticsTransport.LOCAL,
            operation = "chat_transport",
            event = "event_summary",
            phase = DiagnosticsPhase.EVENT,
            fields = listOf(
                DiagnosticsField(DiagnosticsFieldKey.REQUEST_TYPE, source),
                DiagnosticsField(DiagnosticsFieldKey.COUNT, eventCount.toString()),
                DiagnosticsField(DiagnosticsFieldKey.MESSAGE_COUNT, messageCount.toString()),
                DiagnosticsField(DiagnosticsFieldKey.NOTICE_COUNT, noticeCount.toString()),
                DiagnosticsField(DiagnosticsFieldKey.ERROR_COUNT, disconnectCount.toString()),
                DiagnosticsField(DiagnosticsFieldKey.PARSE_DROP_COUNT, parseDrops.toString()),
            ),
        )
    }

    private fun HappeningNowGift.toChatCommunityGift() =
        ChatCommunityGift(
            stableId = stableId,
            occurredAt = occurredAt,
            gifterDisplayName = gifterDisplayName,
            gifterUserId = gifterUserId,
            gifterLogin = gifterLogin,
            isAnonymous = isAnonymous,
            count = count,
            source = source,
        )

    private fun notifySevenTvPresence(scope: kotlinx.coroutines.CoroutineScope, event: ChatEvent) {
        val message = (event as? ChatEvent.Message)?.message ?: return
        val accountId = config.accountId ?: return
        if (message.user?.id != accountId) return
        notifySevenTvPresence(scope, sessionId = null, self = false)
    }

    private fun notifySevenTvPresence(
        scope: kotlinx.coroutines.CoroutineScope,
        sessionId: String?,
        self: Boolean,
    ) {
        val update = config.updateSevenTvPresence ?: return
        scope.launch {
            try {
                update(sessionId, self)
            } catch (e: Throwable) {
                if (e is CancellationException) throw e
                // Presence is advisory and must not affect chat transport health.
            }
        }
    }

    private fun LegacyEmote.toV2Emote(scope: com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatEmoteScope): com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogEmote? {
        val emoteName = name?.takeIf { it.isNotBlank() } ?: return null
        val url = url4x ?: url3x ?: url2x ?: url1x ?: return null
        val hasProviderDimensions = width?.let { it > 0 } == true && height?.let { it > 0 } == true
        val dimensions = ChatAssetDimensionsResolver.resolve(ChatAssetKey(url), width, height)
        return com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogEmote(
            name = emoteName,
            id = id?.takeIf { it.isNotBlank() } ?: emoteName,
            asset = ChatAssetSpec(
                key = ChatAssetKey(url),
                sourceWidth = dimensions.width,
                sourceHeight = dimensions.height,
                targetHeight = 28,
                dimensionsAreAuthoritative = hasProviderDimensions,
                compactUrl = url2x,
                previewKey = previewUrl?.let(::ChatAssetKey),
            ),
            provider = com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatAssetProvider.SEVEN_TV,
            animated = isAnimated,
            zeroWidth = isOverlayEmote,
            scope = scope,
        )
    }

    private fun attachHermesRewards(
        scope: kotlinx.coroutines.CoroutineScope,
        sendEvent: suspend (ChatEvent) -> Unit,
    ): Pair<HermesWebSocket, Job>? {
        if (!config.enableHermesRewards || config.channelId.isBlank()) return null
        val authenticated = !config.accountId.isNullOrBlank() && !config.gqlToken.isNullOrBlank()
        val socket = HermesWebSocket(
            channelId = config.channelId,
            userId = config.accountId,
            gqlClientId = config.gqlClientId,
            gqlToken = config.gqlToken,
            collectPoints = false,
            listenForPoints = authenticated,
            showRaids = false,
            showPolls = false,
            showPredictions = false,
            includeChannelTopics = true,
            trustManager = trustManager,
            diagnosticsLogger = config.diagnosticsLogger,
            listener = object : HermesWebSocket.Listener {
                override suspend fun onRewardMessage(message: org.json.JSONObject) {
                    sendEvent(
                        TwitchChatEventParser.fromPubSubReward(
                            PubSubUtils.parseRewardMessage(message),
                            config.channelId,
                        ),
                    )
                }
            },
        )
        return socket to socket.connect(scope)
    }

    private fun com.github.andreyasadchy.xtra.model.chat.NamePaint.toChatPaint() = ChatNamePaint(
        colors = colors?.toList().orEmpty(),
        imageUrl = imageUrl,
        colorPositions = colorPositions?.toList().orEmpty(),
        type = type,
        angle = angle,
        repeat = repeat == true,
        shadows = shadows.orEmpty().map { ChatNamePaintShadow(it.xOffset, it.yOffset, it.radius, it.color) },
    )

    private fun com.github.andreyasadchy.xtra.model.chat.STVBadge.toChatBadge(): ChatCatalogBadge? {
        val url = url4x ?: url3x ?: url2x ?: url1x ?: return null
        return ChatCatalogBadge(
            name = id,
            asset = ChatAssetSpec(ChatAssetKey(url), 18, 18, 18),
            provider = com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatAssetProvider.SEVEN_TV,
            setId = id,
            versionId = "default",
            info = name,
        )
    }

    private fun ProducerScope<ChatEvent>.launchViewerNotice(
        session: ChatSessionKey,
        event: ChatEvent.ClearUser? = null,
    ): Job? {
        if (config.viewerNotices == null) return null
        return launch { viewerSystemMessage(session, event)?.let { send(it) } }
    }

    internal suspend fun viewerSystemMessage(
        session: ChatSessionKey,
        event: ChatEvent.ClearUser?,
    ): ChatEvent.Message? {
        val text = config.viewerNotices?.notice(event)
            ?: return event?.let { moderationSystemMessage(session, it) }
        // A socket reconnect keeps the session generation. Never deduplicate a new lookup
        // against the old notice, which may have described a different restriction.
        val id = event?.eventId ?: "join-${viewerJoinSequence.incrementAndGet()}"
        return systemMessage(session, "viewer-restriction-$id", text)
    }

    internal fun moderationSystemMessage(session: ChatSessionKey, event: ChatEvent): ChatEvent.Message? {
        if (!config.showClearChat) return null
        if (event is ChatEvent.ClearUser && event.displayMode == ChatModerationDisplayMode.STRIKETHROUGH) return null
        val text = when (event) {
            is ChatEvent.Clear -> config.chatClearedMessage
            is ChatEvent.ClearUser -> {
                val target = event.userName ?: event.userLogin ?: event.userId ?: return null
                when (event.reason) {
                    ChatUserClearReason.TIMEOUT -> event.timeoutSeconds?.let { seconds ->
                        config.chatTimeoutMessage?.invoke(target, seconds)
                    } ?: config.chatUserMessagesClearedMessage?.invoke(target)
                    ChatUserClearReason.BAN -> config.chatBanMessage?.invoke(target)
                        ?: config.chatUserMessagesClearedMessage?.invoke(target)
                    ChatUserClearReason.MESSAGES_CLEARED -> config.chatUserMessagesClearedMessage?.invoke(target)
                    ChatUserClearReason.MESSAGE_DELETED -> config.messageDeletedMessage
                }
            }
            else -> null
        }
        val prefix = if (event is ChatEvent.ClearUser) "clear-user" else "clear"
        return systemMessage(
            session = session,
            suffix = "$prefix-${event.eventId ?: event.receivedAtMs}",
            text = text,
            timestampMs = event.receivedAtMs + 1,
        )
    }

    internal fun moderatorActionSystemMessage(
        session: ChatSessionKey,
        action: TwitchModeratorActionNotice,
    ): ChatEvent.Message? {
        if (!config.showClearChat || !config.enableModerationActionNotices) return null
        val message = when (action.kind) {
            TwitchModeratorActionKind.BAN -> config.moderatorBanMessage?.invoke(action.moderator, action.target)
            TwitchModeratorActionKind.TIMEOUT -> config.moderatorTimeoutMessage?.invoke(
                action.moderator,
                action.target,
                action.durationSeconds,
            )
            TwitchModeratorActionKind.REMOVE -> config.moderatorUnbanMessage?.invoke(action.moderator, action.target)
        } ?: return null
        val text = action.reason?.let { reason ->
            message + (config.moderatorActionReason?.invoke(reason) ?: "\nReason: $reason")
        } ?: message
        return systemMessage(
            session = session,
            suffix = "moderator-action-${action.eventId ?: "${action.kind.name}-${action.occurredAtMs}"}",
            text = text,
            timestampMs = action.occurredAtMs,
            noticeType = "moderator_action",
            messageId = "moderator-action-${action.eventId ?: "${action.kind.name}-${action.targetId ?: action.targetLogin}-${action.occurredAtMs}"}",
        )
    }

    private fun applyModerationDisplay(event: ChatEvent): ChatEvent =
        if (event is ChatEvent.ClearUser) {
            event.copy(displayMode = config.moderationDisplayMode())
        } else {
            event
        }

    private fun applyDeletionDisplay(event: ChatEvent): ChatEvent =
        if (event is ChatEvent.Delete) {
            event.copy(
                displayMode = if (config.showClearMessages) {
                    config.moderationDisplayMode()
                } else {
                    ChatModerationDisplayMode.HIDE
                },
            )
        } else {
            event
        }

    private fun shouldShowDeletionNotice(event: ChatEvent): Boolean =
        event is ChatEvent.Delete &&
            config.showClearMessages &&
            event.displayMode != ChatModerationDisplayMode.STRIKETHROUGH

    private fun systemMessage(
        session: ChatSessionKey,
        suffix: String,
        text: String?,
        timestampMs: Long? = null,
        noticeType: String? = null,
        messageId: String? = null,
    ): ChatEvent.Message? =
        text?.takeIf { it.isNotBlank() }?.let {
            ChatEvent.Message(
                message = ChatMessage(
                    id = ChatMessageId(messageId ?: "system-$suffix-${session.generation}"),
                    channelId = config.channelId,
                    timestampMs = timestampMs ?: System.currentTimeMillis(),
                    user = null,
                    badges = emptyList(),
                    segments = emptyList(),
                    kind = ChatMessageKind.SYSTEM,
                    systemText = it,
                    noticeType = noticeType,
                ),
            )
        }

    private companion object {
        const val CHAT_DIAGNOSTIC_INTERVAL_MS = 60_000L
        val AUTO_MOD_USER_SUBSCRIPTIONS = setOf(
            "channel.chat.user_message_hold",
            "channel.chat.user_message_update",
        )
        val OPTIONAL_SUBSCRIPTIONS = setOf(
            "channel.channel_points_custom_reward_redemption.add",
            "channel.ban",
            "channel.unban",
            "channel.chat.user_message_hold",
            "channel.chat.user_message_update",
        )
    }

    private fun recordAutoModSubscriptionResult(
        subscriptionType: String,
        result: EventSubSubscriptionResult,
    ) {
        config.diagnosticsLogger?.event(
            category = DiagnosticsCategory.CHAT,
            severity = if (result.success) DiagnosticsSeverity.INFO else DiagnosticsSeverity.WARN,
            transport = DiagnosticsTransport.HELIX,
            operation = "chat_automod_subscription",
            event = if (result.success) "subscription_accepted" else "subscription_rejected",
            phase = if (result.success) DiagnosticsPhase.RESULT else DiagnosticsPhase.ERROR,
            httpStatus = result.statusCode,
            code = if (result.success) null else when (result.statusCode) {
                400 -> "invalid_subscription"
                401, 403 -> "authorization_rejected"
                429 -> "rate_limited"
                else -> "http_error"
            },
            fields = listOf(
                DiagnosticsField(DiagnosticsFieldKey.REQUEST_TYPE, subscriptionType),
                DiagnosticsField(
                    DiagnosticsFieldKey.STATE,
                    if (result.success) "enabled" else "rejected",
                ),
            ),
        )
    }

    private fun recordAutoModSubscriptionFailure(subscriptionType: String, error: Throwable) {
        config.diagnosticsLogger?.event(
            category = DiagnosticsCategory.CHAT,
            severity = DiagnosticsSeverity.WARN,
            transport = DiagnosticsTransport.HELIX,
            operation = "chat_automod_subscription",
            event = "subscription_failed",
            phase = DiagnosticsPhase.ERROR,
            code = if (error is java.io.IOException) "network_error" else "request_failed",
            fields = listOf(
                DiagnosticsField(DiagnosticsFieldKey.REQUEST_TYPE, subscriptionType),
                DiagnosticsField(DiagnosticsFieldKey.STATE, "failed"),
            ),
        )
    }

    private fun recordAutoModEvent(subscriptionType: String, state: String, outcome: String) {
        config.diagnosticsLogger?.event(
            category = DiagnosticsCategory.CHAT,
            severity = if (outcome == "forwarded") DiagnosticsSeverity.INFO else DiagnosticsSeverity.WARN,
            transport = DiagnosticsTransport.EVENTSUB,
            operation = "chat_automod_event",
            event = outcome,
            phase = if (outcome == "forwarded") DiagnosticsPhase.EVENT else DiagnosticsPhase.ERROR,
            code = outcome.takeIf { it != "forwarded" },
            fields = listOf(
                DiagnosticsField(DiagnosticsFieldKey.REQUEST_TYPE, subscriptionType),
                DiagnosticsField(DiagnosticsFieldKey.STATE, state),
            ),
        )
    }
}

/** Delays only generic clear text while pairing it one-to-one with an actor ban event. */
internal class ModerationNoticeCoalescer(
    private val scope: CoroutineScope,
    private val gracePeriodMs: Long = 1_000L,
    private val correlationWindowMs: Long = 5_000L,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private data class PendingClear(
        val eventId: String?,
        val targetId: String?,
        val targetLogin: String?,
        val eventTimestampMs: Long,
        val emit: suspend () -> Unit,
        var job: Job? = null,
    )

    private data class ActionRecord(
        val id: String?,
        val targetId: String?,
        val targetLogin: String?,
        val eventTimestampMs: Long,
        val observedAtMs: Long,
    )

    private val mutex = Mutex()
    private val pendingClears = mutableListOf<PendingClear>()
    private val recentActions = mutableListOf<ActionRecord>()
    private val recentClearIds = linkedSetOf<String>()
    private val recentActionIds = linkedSetOf<String>()

    suspend fun clear(
        event: ChatEvent.ClearUser,
        emitClear: suspend () -> Unit,
        emitFallback: suspend () -> Unit,
    ) {
        var isDuplicate = false
        var fallbackImmediately = false
        mutex.withLock {
            pruneRecentActions(now())
            if (rememberId(recentClearIds, event.eventId)) {
                isDuplicate = true
                return@withLock
            }
            val target = ModerationTarget(event.userId, event.userLogin)
            val matchedAction = recentActions
                .asSequence()
                .filter {
                    ModerationTarget(it.targetId, it.targetLogin).matches(target) &&
                        withinWindow(it.eventTimestampMs, event.receivedAtMs)
                }
                .minByOrNull { kotlin.math.abs(it.eventTimestampMs - event.receivedAtMs) }
            if (matchedAction != null) {
                recentActions.remove(matchedAction)
            } else if (target.isKnown) {
                val pending = PendingClear(
                    eventId = event.eventId,
                    targetId = event.userId,
                    targetLogin = event.userLogin,
                    eventTimestampMs = event.receivedAtMs,
                    emit = emitFallback,
                )
                pendingClears += pending
                pending.job = scope.launch {
                    delay(gracePeriodMs)
                    val shouldEmit = mutex.withLock { pendingClears.remove(pending) }
                    if (shouldEmit) pending.emit()
                }
            } else {
                // Without an identity we cannot safely pair the events; preserve the generic notice.
                fallbackImmediately = true
            }
        }
        if (isDuplicate) return
        emitClear()
        if (fallbackImmediately) emitFallback()
    }

    suspend fun action(action: TwitchModeratorActionNotice, emitAction: suspend () -> Unit) {
        val isDuplicate = mutex.withLock {
            pruneRecentActions(now())
            if (rememberId(recentActionIds, action.eventId)) {
                true
            } else if (action.kind == TwitchModeratorActionKind.REMOVE) {
                false
            } else {
                val target = ModerationTarget(action.targetId, action.targetLogin)
                val matchingClear = pendingClears
                    .asSequence()
                    .filter {
                        ModerationTarget(it.targetId, it.targetLogin).matches(target) &&
                            withinWindow(it.eventTimestampMs, action.occurredAtMs)
                    }
                    .minByOrNull { kotlin.math.abs(it.eventTimestampMs - action.occurredAtMs) }
                if (matchingClear != null) {
                    pendingClears.remove(matchingClear)
                    matchingClear.job?.cancel()
                } else if (target.isKnown) {
                    recentActions += ActionRecord(
                        id = action.eventId,
                        targetId = action.targetId,
                        targetLogin = action.targetLogin,
                        eventTimestampMs = action.occurredAtMs,
                        observedAtMs = now(),
                    )
                }
                false
            }
        }
        if (!isDuplicate) emitAction()
    }

    private fun pruneRecentActions(timestampMs: Long) {
        recentActions.removeAll { timestampMs - it.observedAtMs > correlationWindowMs }
        if (recentActions.size > MAX_RECENT_EVENTS) {
            recentActions.subList(0, recentActions.size - MAX_RECENT_EVENTS).clear()
        }
    }

    private fun rememberId(ids: LinkedHashSet<String>, id: String?): Boolean {
        if (id.isNullOrBlank()) return false
        if (!ids.add(id)) return true
        while (ids.size > MAX_RECENT_IDS) ids.remove(ids.first())
        return false
    }

    private fun withinWindow(firstMs: Long, secondMs: Long): Boolean =
        kotlin.math.abs(firstMs - secondMs) <= correlationWindowMs

    private data class ModerationTarget(val id: String?, val login: String?) {
        val isKnown: Boolean get() = !id.isNullOrBlank() || !login.isNullOrBlank()

        fun matches(other: ModerationTarget): Boolean {
            val ownId = id?.takeIf(String::isNotBlank)
            val otherId = other.id?.takeIf(String::isNotBlank)
            if (ownId != null && otherId != null) return ownId == otherId
            val ownLogin = login?.takeIf(String::isNotBlank)
            val otherLogin = other.login?.takeIf(String::isNotBlank)
            return ownLogin != null && otherLogin != null && ownLogin.equals(otherLogin, ignoreCase = true)
        }
    }

    private companion object {
        const val MAX_RECENT_IDS = 128
        const val MAX_RECENT_EVENTS = 64
    }
}

/** Preserves legacy 7TV presence semantics without creating a second Event API socket. */
internal class SevenTvPresenceReporter(
    private val channelId: String,
    private val resolveStvUserId: suspend () -> String?,
    private val sendPresence: suspend (stvUserId: String, channelId: String, sessionId: String?, self: Boolean) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()
    private var stvUserId: String? = null
    private var lastPresenceUpdate: Long? = null

    suspend fun update(sessionId: String?, self: Boolean) {
        if (channelId.isBlank() || (self && sessionId.isNullOrBlank())) return
        val timestamp = now()
        val allowed = mutex.withLock {
            if (lastPresenceUpdate?.let { timestamp - it > 10_000L } != false) {
                lastPresenceUpdate = timestamp
                true
            } else {
                false
            }
        }
        if (!allowed) return

        val userId = mutex.withLock { stvUserId } ?: runCatching { resolveStvUserId() }.getOrNull()
        if (userId.isNullOrBlank()) return
        mutex.withLock { if (stvUserId == null) stvUserId = userId }
        sendPresence(userId, channelId, sessionId, self)
    }
}
