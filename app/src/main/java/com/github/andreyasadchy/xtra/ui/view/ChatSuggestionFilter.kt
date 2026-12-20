package com.github.andreyasadchy.xtra.ui.view

import com.github.andreyasadchy.xtra.model.chat.Chatter
import com.github.andreyasadchy.xtra.model.chat.Emote
import com.github.andreyasadchy.xtra.ui.chat.EmojiPickerItem
import java.util.Locale
import java.util.regex.Pattern

/** Keep the mutable source for the initial dropdown. Filter workers only read snapshots.
 * Adding a chatter never invalidates the much larger emote and emoji snapshot. */
internal class ChatSuggestions {
    private val source = mutableListOf<Any?>()
    val items: List<Any?> get() = source
    private val chatters = mutableListOf<Chatter>()
    private var mentions: List<Chatter>? = null
    private var emotes: List<Any>? = null

    @Synchronized
    fun add(chatter: Chatter) {
        source.add(chatter)
        chatters.add(chatter)
        mentions = null
    }

    @Synchronized
    fun updateCatalog(update: MutableList<Any?>.() -> Unit) {
        source.update()
        emotes = null
    }

    @Synchronized
    fun candidates(token: String): List<Any> = when (token.firstOrNull()) {
        '@' -> mentions ?: chatters.toList().also { mentions = it }
        ':' -> emotes ?: source.mapNotNull { if (it is Chatter) null else it }.also { emotes = it }
        else -> emptyList()
    }
}

internal fun filterChatSuggestions(items: List<*>, token: String): List<Any> {
    if (token.isBlank()) return emptyList()
    val prefix = if (token.startsWith(':')) {
        token.drop(1).removeSuffix(":").takeUnless { it.isBlank() }
    } else null
    // Keep the original matching rules for Unicode, whitespace and unusual tokens.
    val pattern by lazy(LazyThreadSafetyMode.NONE) {
        token.asIterable().joinToString("") { Pattern.quote(it.lowercase(Locale.ROOT)) + "\\S*?" }.toRegex()
    }
    fun matches(text: String) = pattern.matches(text.lowercase(Locale.ROOT))
    val mention = token.startsWith('@') && token.all { it in '!'..'~' }
    val query = if (mention) token.drop(1).lowercase(Locale.ROOT) else ""
    return items.mapNotNull { item ->
        when (item) {
            is EmojiPickerItem -> if (token.first() != ':') null else {
                item.aliases.firstOrNull { alias ->
                    when {
                        prefix != null -> alias.startsWith(prefix, ignoreCase = true)
                        token == ":" && alias.all { it in '!'..'~' } -> true
                        else -> matches(":$alias:")
                    }
                }?.let { item.copy(matchedAlias = it) }
            }
            is Emote -> item.takeIf {
                when {
                    token.first() != ':' -> false
                    prefix != null -> item.name?.startsWith(prefix, ignoreCase = true) == true
                    token == ":" && item.name.orEmpty().all { it in '!'..'~' } -> true
                    else -> matches(item.toString())
                }
            }
            is Chatter -> item.takeIf {
                token.first() == '@' && if (mention && item.name != null && item.name.all { it in '!'..'~' }) {
                    // The initial @ is anchored. Remaining letters can skip non-space characters.
                    var index = 0
                    for (ch in item.name) {
                        if (index == query.length) break
                        if (ch.lowercaseChar() == query[index]) index++
                    }
                    index == query.length
                } else matches(item.toString())
            }
            null -> null
            else -> item.takeIf { prefix == null && matches(item.toString()) }
        }
    }
}
