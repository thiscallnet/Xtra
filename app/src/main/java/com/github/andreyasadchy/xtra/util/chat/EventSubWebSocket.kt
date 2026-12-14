package com.github.andreyasadchy.xtra.util.chat

import android.os.SystemClock
import com.github.andreyasadchy.xtra.util.WebSocket
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import javax.net.ssl.X509TrustManager

internal class EventSubReconnectState {
    fun shouldCreateSubscriptions(isReplacement: Boolean): Boolean = !isReplacement
}

internal enum class EventSubConnectionRole {
    ACTIVE,
    HANDOFF_PENDING,
}

internal enum class EventSubConnectionEvent {
    AWAITING_WELCOME,
    NORMAL_WELCOME,
    HANDOFF_WELCOME,
}

internal class EventSubConnectionState(
    initialRole: EventSubConnectionRole = EventSubConnectionRole.ACTIVE,
) {
    @Volatile
    var role = initialRole
        private set

    @Volatile
    var welcomed = false
        private set

    fun onTransportConnect(): EventSubConnectionEvent {
        welcomed = false
        return EventSubConnectionEvent.AWAITING_WELCOME
    }

    fun onSessionWelcome(): EventSubConnectionEvent {
        welcomed = true
        return if (role == EventSubConnectionRole.HANDOFF_PENDING) {
            EventSubConnectionEvent.HANDOFF_WELCOME
        } else {
            EventSubConnectionEvent.NORMAL_WELCOME
        }
    }

    fun promoteHandoff(): Boolean {
        if (role != EventSubConnectionRole.HANDOFF_PENDING) return false
        role = EventSubConnectionRole.ACTIVE
        return true
    }

    fun shouldNotifyConnected(event: EventSubConnectionEvent): Boolean =
        event == EventSubConnectionEvent.NORMAL_WELCOME

    fun shouldRestartForMissingWelcome(): Boolean = !welcomed
}

internal class EventSubConnectionAnnouncementState {
    private var announced = false

    @Synchronized
    fun shouldAnnounce(): Boolean {
        if (announced) return false
        announced = true
        return true
    }
}

internal enum class EventSubChatConnectionStatus {
    IDLE,
    CONNECTED,
    RECONNECTING,
}

internal class EventSubChatConnectionState {
    var status = EventSubChatConnectionStatus.IDLE
        private set

    fun onNormalWelcome(started: Boolean): EventSubChatConnectionStatus? {
        if (!started) return null
        status = EventSubChatConnectionStatus.CONNECTED
        return status
    }

    fun onHandoffWelcome(started: Boolean): EventSubChatConnectionStatus? {
        if (!started) return null
        status = EventSubChatConnectionStatus.CONNECTED
        return status
    }

    fun onDisconnect(started: Boolean, autoReconnect: Boolean): EventSubChatConnectionStatus {
        status = if (started && autoReconnect) {
            EventSubChatConnectionStatus.RECONNECTING
        } else {
            EventSubChatConnectionStatus.IDLE
        }
        return status
    }
}

/**
 * Generic Twitch EventSub WebSocket wrapper.
 *
 * Twitch's session_reconnect is a handoff, not an ordinary disconnect: the
 * old socket stays alive while a replacement connects, and subscriptions are
 * transferred by Twitch. Only a genuinely new session gets the normal
 * onWelcomeMessage callback that creates subscriptions.
 */
class EventSubWebSocket(
    private val trustManager: Lazy<X509TrustManager>,
    private val listener: Listener,
) {
    private val reconnectState = EventSubReconnectState()
    private class Connection(
        val socket: WebSocket,
        role: EventSubConnectionRole,
    ) {
        val sessionState = EventSubConnectionState(role)
        var job: Job? = null
        var pongWatchdogJob: Job? = null
        var pongDeadlineMs = 0L
        var welcomeWatchdogJob: Job? = null
        val welcomed: Boolean get() = sessionState.welcomed
    }

    private val lock = Any()
    private var scope: CoroutineScope? = null
    private var activeConnection: Connection? = null
    private var handoffConnection: Connection? = null
    private var handoffTimeoutJob: Job? = null
    private val connections = mutableListOf<Connection>()
    private var disconnecting = false
    private var timeout = 10000L
    private val handledMessageIds = mutableListOf<String>()

    companion object {
        private const val EVENTSUB_URL = "wss://eventsub.wss.twitch.tv/ws"
        private const val WELCOME_TIMEOUT_MILLIS = 12_000L
    }

    fun connect(coroutineScope: CoroutineScope): Job {
        synchronized(lock) {
            disconnecting = false
            scope = coroutineScope
            if (activeConnection == null) {
                activeConnection = newConnection(EVENTSUB_URL, EventSubConnectionRole.ACTIVE)
            }
            activeConnection?.let(::startConnectionLocked)
        }
        return activeConnection?.job ?: coroutineScope.launch { }
    }

    suspend fun disconnect(job: Job?) = withContext(Dispatchers.IO) {
        val toClose = synchronized(lock) {
            disconnecting = true
            handoffTimeoutJob?.cancel()
            handoffTimeoutJob = null
            val current = connections.toList()
            connections.clear()
            activeConnection = null
            handoffConnection = null
            current
        }
        job?.cancel()
        toClose.forEach { connection ->
            connection.pongWatchdogJob?.cancel()
            connection.welcomeWatchdogJob?.cancel()
            connection.job?.cancel()
            connection.socket.disconnect()
        }
    }

    private fun newConnection(url: String, role: EventSubConnectionRole): Connection {
        val connection = Connection(
            socket = WebSocket(url, trustManager, WebSocketListener()),
            role = role,
        )
        synchronized(lock) { connections += connection }
        return connection
    }

    private fun startConnectionLocked(connection: Connection) {
        if (connection.job?.isActive == true) return
        val coroutineScope = scope ?: return
        connection.job = coroutineScope.launch(Dispatchers.IO) {
            connection.socket.start()
        }
    }

    private fun refreshKeepaliveDeadline(connection: Connection) {
        synchronized(lock) {
            if (disconnecting || connection !in connections) return
            connection.pongDeadlineMs = SystemClock.elapsedRealtime() + timeout
            if (connection.pongWatchdogJob?.isActive == true) return
            val coroutineScope = scope ?: return
            // Notifications only extend the deadline. Do not create a Timer thread or
            // cancel/reschedule a coroutine for every chat message.
            connection.pongWatchdogJob = coroutineScope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
                val thisJob = currentCoroutineContext()[Job]
                try {
                    while (true) {
                        val remainingMs = synchronized(lock) {
                            if (disconnecting || connection !in connections ||
                                connection.pongWatchdogJob !== thisJob
                            ) return@launch
                            connection.pongDeadlineMs - SystemClock.elapsedRealtime()
                        }
                        if (remainingMs <= 0L) {
                            connection.socket.disconnect()
                            return@launch
                        }
                        delay(remainingMs)
                    }
                } finally {
                    synchronized(lock) {
                        if (connection.pongWatchdogJob === thisJob) connection.pongWatchdogJob = null
                    }
                }
            }.also { it.start() }
        }
    }

    private fun startWelcomeWatchdog(connection: Connection) {
        connection.welcomeWatchdogJob?.cancel()
        val coroutineScope = scope ?: return
        connection.welcomeWatchdogJob = coroutineScope.launch {
            delay(WELCOME_TIMEOUT_MILLIS)
            val shouldRestart = synchronized(lock) {
                !disconnecting && connections.contains(connection) && connection.sessionState.shouldRestartForMissingWelcome() &&
                        (activeConnection === connection || handoffConnection === connection)
            }
            if (shouldRestart) {
                restartAfterWelcomeTimeout(connection)
            }
        }
    }

    private suspend fun restartAfterWelcomeTimeout(failed: Connection) {
        val toClose = synchronized(lock) {
            if (disconnecting || !connections.contains(failed) || failed.welcomed) return
            if (activeConnection !== failed && handoffConnection !== failed) return
            // A handoff replacement that never welcomes invalidates the old
            // session as well. Start one normal session so subscriptions are
            // recreated exactly once by its welcome callback.
            handoffTimeoutJob?.cancel()
            handoffTimeoutJob = null
            connections.toList().also {
                connections.clear()
                activeConnection = null
                handoffConnection = null
            }
        }
        toClose.forEach { connection ->
            connection.pongWatchdogJob?.cancel()
            connection.welcomeWatchdogJob?.cancel()
            connection.job?.cancel()
            connection.socket.disconnect()
        }
        startFreshConnection()
    }

    private suspend fun startHandoff(old: Connection, reconnectUrl: String) {
        val replacement = synchronized(lock) {
            if (disconnecting || activeConnection !== old || handoffConnection != null ||
                old.sessionState.role != EventSubConnectionRole.ACTIVE
            ) return
            newConnection(reconnectUrl, EventSubConnectionRole.HANDOFF_PENDING).also {
                handoffConnection = it
                startConnectionLocked(it)
            }
        }
        handoffTimeoutJob?.cancel()
        handoffTimeoutJob = scope?.launch {
            // Twitch's reconnect URL is valid for roughly 30 seconds. Leave a
            // little margin, then use a genuinely new session if needed.
            delay(27_000L)
            val shouldFallback = synchronized(lock) {
                handoffConnection === replacement
            }
            if (shouldFallback) {
                replacement.job?.cancel()
                replacement.pongWatchdogJob?.cancel()
                replacement.socket.disconnect()
                val oldConnection = synchronized(lock) {
                    if (handoffConnection === replacement) {
                        handoffConnection = null
                        connections.remove(replacement)
                        activeConnection.takeIf { it === old }
                    } else null
                }
                oldConnection?.let {
                    synchronized(lock) { connections.remove(it) }
                    it.pongWatchdogJob?.cancel()
                    it.welcomeWatchdogJob?.cancel()
                    it.job?.cancel()
                    it.socket.disconnect()
                }
                startFreshConnection()
            }
        }
    }

    private suspend fun promoteHandoff(connection: Connection, sessionId: String) {
        val old = synchronized(lock) {
            if (handoffConnection !== connection || disconnecting) return
            val previous = activeConnection
            if (!connection.sessionState.promoteHandoff()) return
            activeConnection = connection
            handoffConnection = null
            previous?.let { connections.remove(it) }
            connection.socket.updateUrl(EVENTSUB_URL)
            previous
        }
        handoffTimeoutJob?.cancel()
        handoffTimeoutJob = null
        old?.pongWatchdogJob?.cancel()
        old?.welcomeWatchdogJob?.cancel()
        old?.job?.cancel()
        old?.socket?.disconnect()
        // Twitch transferred the subscriptions. Do not call onWelcomeMessage.
        listener.onReconnectWelcome(sessionId)
    }

    private fun startFreshConnection() {
        synchronized(lock) {
            if (disconnecting) return
            activeConnection = newConnection(EVENTSUB_URL, EventSubConnectionRole.ACTIVE)
            activeConnection?.let(::startConnectionLocked)
        }
    }

    private fun connectionFor(socket: WebSocket): Connection? = synchronized(lock) {
        connections.firstOrNull { it.socket === socket }
    }

    interface Listener {
        /** Called after a normal EventSub session receives a welcome message. */
        suspend fun onConnect() {}
        suspend fun onWelcomeMessage(sessionId: String) {}
        /** Called after a Twitch reconnect handoff; subscriptions were transferred. */
        suspend fun onReconnectWelcome(sessionId: String) {}
        suspend fun onChatMessage(event: JSONObject, timestamp: String?) {}
        suspend fun onUserMessageHold(event: JSONObject, timestamp: String?) {}
        suspend fun onUserMessageUpdate(event: JSONObject, timestamp: String?) {}
        suspend fun onChannelPointsRewardRedemption(event: JSONObject, timestamp: String?) {}
        suspend fun onUserNotice(event: JSONObject, timestamp: String?) {}
        suspend fun onClearChat(event: JSONObject, timestamp: String?, notificationId: String?) {}
        suspend fun onClearUserMessages(event: JSONObject, timestamp: String?, notificationId: String?) {}
        suspend fun onMessageDelete(event: JSONObject, timestamp: String?) {}
        suspend fun onChannelBan(event: JSONObject, timestamp: String?, notificationId: String?) {}
        suspend fun onChannelUnban(event: JSONObject, timestamp: String?, notificationId: String?) {}
        suspend fun onRoomState(event: JSONObject, timestamp: String?) {}
        suspend fun onStreamOnline(event: JSONObject, timestamp: String?) {}
        suspend fun onDisconnect(message: String, fullMsg: String?) {}
    }

    private inner class WebSocketListener : WebSocket.Listener {
        override suspend fun onConnect(webSocket: WebSocket) {
            val connection = connectionFor(webSocket) ?: return
            connection.sessionState.onTransportConnect()
            synchronized(lock) {
                connection.pongWatchdogJob?.cancel()
                connection.pongWatchdogJob = null
            }
            startWelcomeWatchdog(connection)
        }

        override suspend fun onMessage(webSocket: WebSocket, message: String) {
            try {
                val connection = connectionFor(webSocket) ?: return
                val isCurrentConnection = synchronized(lock) {
                    !disconnecting && (connection === activeConnection || connection === handoffConnection)
                }
                if (!isCurrentConnection) return
                val json = if (message.isNotBlank()) JSONObject(message) else null
                if (json != null) {
                    val metadata = json.optJSONObject("metadata")
                    val messageId = if (metadata?.isNull("message_id") == false) metadata.optString("message_id").takeIf { it.isNotBlank() } else null
                    val timestamp = if (metadata?.isNull("message_timestamp") == false) metadata.optString("message_timestamp").takeIf { it.isNotBlank() } else null
                    if (!messageId.isNullOrBlank()) {
                        synchronized(handledMessageIds) {
                            if (handledMessageIds.contains(messageId)) return
                            handledMessageIds.add(messageId)
                            if (handledMessageIds.size > 200) handledMessageIds.removeAt(0)
                        }
                    }
                    when (metadata?.optString("message_type")) {
                        "notification" -> {
                            refreshKeepaliveDeadline(connection)
                            val payload = json.optJSONObject("payload")
                            val event = payload?.optJSONObject("event")
                            if (event != null) {
                                when (metadata.optString("subscription_type")) {
                                    "channel.chat.message" -> listener.onChatMessage(event, timestamp)
                                    "channel.chat.user_message_hold" -> listener.onUserMessageHold(event, timestamp)
                                    "channel.chat.user_message_update" -> listener.onUserMessageUpdate(event, timestamp)
                                    "channel.channel_points_custom_reward_redemption.add" -> listener.onChannelPointsRewardRedemption(event, timestamp)
                                    "channel.chat.notification" -> listener.onUserNotice(event, timestamp)
                                    "channel.chat.clear" -> listener.onClearChat(event, timestamp, messageId)
                                    "channel.chat.clear_user_messages" -> listener.onClearUserMessages(event, timestamp, messageId)
                                    "channel.chat.message_delete" -> listener.onMessageDelete(event, timestamp)
                                    "channel.ban" -> listener.onChannelBan(event, timestamp, messageId)
                                    "channel.unban" -> listener.onChannelUnban(event, timestamp, messageId)
                                    "channel.chat_settings.update" -> listener.onRoomState(event, timestamp)
                                    "stream.online" -> listener.onStreamOnline(event, timestamp)
                                }
                            }
                        }
                        "session_keepalive" -> refreshKeepaliveDeadline(connection)
                        "session_reconnect" -> {
                            val payload = json.optJSONObject("payload")
                            val session = payload?.optJSONObject("session")
                            val reconnectUrl = if (session?.isNull("reconnect_url") == false) {
                                session.optString("reconnect_url").takeIf { it.isNotBlank() }
                            } else null
                            if (connection.sessionState.role == EventSubConnectionRole.ACTIVE && !reconnectUrl.isNullOrBlank()) {
                                startHandoff(connection, reconnectUrl)
                            }
                        }
                        "session_welcome" -> {
                            connection.welcomeWatchdogJob?.cancel()
                            connection.welcomeWatchdogJob = null
                            val payload = json.optJSONObject("payload")
                            val session = payload?.optJSONObject("session")
                            session?.optInt("keepalive_timeout_seconds")?.takeIf { it > 0 }?.let {
                                timeout = it * 1000L
                            }
                            refreshKeepaliveDeadline(connection)
                            val connectionEvent = connection.sessionState.onSessionWelcome()
                            val sessionId = session?.optString("id")?.takeIf { it.isNotBlank() }
                            if (!sessionId.isNullOrBlank()) {
                                if (!reconnectState.shouldCreateSubscriptions(connectionEvent == EventSubConnectionEvent.HANDOFF_WELCOME)) {
                                    promoteHandoff(connection, sessionId)
                                } else if (connection === activeConnection) {
                                    // Notify only after a successful welcome. The
                                    // raw WebSocket callback also fires for retries.
                                    if (connection.sessionState.shouldNotifyConnected(connectionEvent)) {
                                        listener.onConnect()
                                    }
                                    listener.onWelcomeMessage(sessionId)
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                // A malformed EventSub message must not kill the socket loop.
            }
        }

        override suspend fun onDisconnect(webSocket: WebSocket, message: String, fullMsg: String?) {
            val connection = connectionFor(webSocket) ?: return
            if (connection.sessionState.role == EventSubConnectionRole.HANDOFF_PENDING && !connection.welcomed) return
            if (connection === activeConnection && !disconnecting) {
                listener.onDisconnect(message, fullMsg)
            }
        }
    }
}
