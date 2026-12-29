package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessage
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatSegment

internal fun ChatMessage.chatBodyText(): String = rawText ?: segments.joinToString("") { segment ->
    when (segment) {
        is ChatSegment.Text -> segment.text
        is ChatSegment.Mention -> segment.text
        is ChatSegment.Emote -> segment.fallbackText
        is ChatSegment.Gif -> segment.fallbackText
        is ChatSegment.Cheermote -> segment.text
    }
}

internal fun ChatMessage.translationText(): String? = chatBodyText().ifEmpty { systemText }

internal data class ChatTranslationResult(val source: String?, val text: String?)

// Confined to the main thread, including ML Kit's default completion listeners.
internal class ChatTranslationRequests(val target: String, private val capacity: Int = 128) {
    private data class Key(val text: String, val source: String?)
    private class Work {
        val listeners = mutableMapOf<Any, (ChatTranslationResult) -> Unit>()
    }

    private val successes = LinkedHashMap<Key, ChatTranslationResult>(16, 0.75f, true)
    private val pending = mutableMapOf<Key, Work>()
    private val latest = mutableMapOf<Any, Work>()
    var closed = false
        private set

    fun request(
        id: String?,
        text: String,
        source: String?,
        automatic: Boolean,
        deliver: (ChatTranslationResult) -> Unit,
        start: (complete: (ChatTranslationResult?) -> Unit) -> Unit,
    ) {
        if (closed) return
        val recipient = id?.takeIf { it.isNotBlank() } ?: Any()
        val key = Key(text, source)
        // A manual retry supersedes only this row's subscription to earlier work.
        latest.remove(recipient)?.listeners?.remove(recipient)
        if (automatic) {
            successes[key]?.let {
                deliver(it)
                return
            }
        }
        val shared = if (automatic) pending[key] else null
        val work = shared ?: Work()
        latest[recipient] = work
        work.listeners[recipient] = deliver
        if (shared != null) return
        if (automatic) pending[key] = work
        start { result ->
            if (!closed) {
                if (automatic) {
                    pending.remove(key)
                    if (result?.text != null) {
                        successes[key] = result
                        if (successes.size > capacity) successes.remove(successes.keys.first())
                    }
                }
                // A null result keeps the row unchanged (e.g. unsupported language).
                for (row in work.listeners.keys.toList()) {
                    if (closed) break
                    val listener = work.listeners.remove(row) ?: continue
                    latest.remove(row)
                    if (result != null) listener(result)
                }
            }
        }
    }

    fun close() {
        closed = true
        latest.values.forEach { it.listeners.clear() }
        latest.clear()
        pending.clear()
        successes.clear()
    }
}

// Eviction retires a client immediately, but its last outstanding task closes it.
internal class TranslationClients<T>(private val capacity: Int, private val close: (T) -> Unit) {
    private class Entry<T>(val client: T, var users: Int = 0)
    private val clients = LinkedHashMap<String, Entry<T>>(4, 0.75f, true)

    fun acquire(key: String, create: () -> T, use: (T, release: () -> Unit) -> Unit) {
        val entry = clients.getOrPut(key) { Entry(create()) }
        if (clients.size > capacity) {
            val oldest = clients.remove(clients.keys.first())!!
            if (oldest.users == 0) close(oldest.client)
        }
        entry.users++
        use(entry.client) {
            if (--entry.users == 0 && clients[key] !== entry) close(entry.client)
        }
    }

    fun clear() {
        clients.values.forEach { if (it.users == 0) close(it.client) }
        clients.clear()
    }
}
