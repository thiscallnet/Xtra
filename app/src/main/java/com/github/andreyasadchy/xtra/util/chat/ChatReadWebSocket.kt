package com.github.andreyasadchy.xtra.util.chat

import com.github.andreyasadchy.xtra.util.WebSocket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.net.ssl.X509TrustManager
import kotlin.random.Random

class ChatReadWebSocket(
    private val channelLogin: String,
    private val trustManager: Lazy<X509TrustManager>,
    private val listener: Listener,
) {
    private var webSocket: WebSocket? = null

    fun connect(coroutineScope: CoroutineScope): Job {
        webSocket = WebSocket("wss://irc-ws.chat.twitch.tv", trustManager, WebSocketListener())
        return coroutineScope.launch(Dispatchers.IO) {
            webSocket?.start()
        }
    }

    suspend fun disconnect(job: Job?) = withContext(Dispatchers.IO) {
        job?.cancel()
        webSocket?.disconnect()
    }

    interface Listener {
        suspend fun onConnect() {}
        suspend fun onChatMessage(message: ChatUtils.IRCMessage, userNotice: Boolean) {}
        suspend fun onClearMessage(message: ChatUtils.IRCMessage) {}
        suspend fun onClearChat(message: ChatUtils.IRCMessage) {}
        suspend fun onNotice(message: ChatUtils.IRCMessage) {}
        suspend fun onRoomState(message: ChatUtils.IRCMessage) {}
        suspend fun onGlobalUserState(message: ChatUtils.IRCMessage) {}
        suspend fun onUserState(message: ChatUtils.IRCMessage) {}
        suspend fun onDisconnect(message: String, fullMsg: String?) {}
    }

    private inner class WebSocketListener : WebSocket.Listener {
        override suspend fun onConnect(webSocket: WebSocket) {
            webSocket.write("CAP REQ :twitch.tv/tags twitch.tv/commands")
            webSocket.write("NICK justinfan${Random.nextInt(1000, 10000)}")
            webSocket.write("JOIN #$channelLogin")
            listener.onConnect()
            webSocket.resetChatPing()
        }

        override suspend fun onMessage(webSocket: WebSocket, message: String) {
            message.removeSuffix("\r\n").split("\r\n").forEach {
                when {
                    it.startsWith("PING") -> {
                        webSocket.write("PONG${it.removePrefix("PING")}")
                    }
                    it.startsWith("PONG") -> {
                        webSocket.resetChatPing()
                    }
                    it.startsWith("RECONNECT") -> {
                        webSocket.reconnect()
                    }
                    else -> {
                        val ircMessage = ChatUtils.parseIRCMessage(it)
                        when (ircMessage.command) {
                            "PRIVMSG" -> listener.onChatMessage(ircMessage, false)
                            "USERNOTICE" -> listener.onChatMessage(ircMessage, true)
                            "CLEARMSG" -> listener.onClearMessage(ircMessage)
                            "CLEARCHAT" -> listener.onClearChat(ircMessage)
                            "NOTICE" -> listener.onNotice(ircMessage)
                            "ROOMSTATE" -> listener.onRoomState(ircMessage)
                            "GLOBALUSERSTATE" -> listener.onGlobalUserState(ircMessage)
                            "USERSTATE" -> listener.onUserState(ircMessage)
                        }
                    }
                }
            }
        }

        override suspend fun onDisconnect(webSocket: WebSocket, message: String, fullMsg: String?) {
            listener.onDisconnect(message, fullMsg)
        }
    }
}
