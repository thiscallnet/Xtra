package com.github.andreyasadchy.xtra.ui.download

import com.github.andreyasadchy.xtra.model.chat.CheerEmote
import com.github.andreyasadchy.xtra.model.chat.Emote

/** Same winner as a stable sort by source followed by a first-name lookup. */
internal fun indexDownloadEmotes(emotes: List<Emote>): Map<String, Emote> = buildMap {
    for (emote in emotes) {
        val name = emote.name ?: continue
        val current = get(name)
        if (current == null || compareValues(emote.source, current.source) < 0) put(name, emote)
    }
}

internal fun collectRecordingEmotes(
    message: String?,
    hasBits: Boolean,
    savedEmotes: MutableSet<String>,
    cheerEmoteList: List<CheerEmote>,
    emotesByName: Map<String, Emote>,
    cheerEmotes: MutableList<CheerEmote>,
    emotes: MutableList<Emote>,
) {
    message?.split(" ")?.forEach { word ->
        if (!savedEmotes.contains(word)) {
            val cheerEmote = if (hasBits) {
                val bitsCount = word.takeLastWhile { it.isDigit() }
                val parsedBits = bitsCount.toIntOrNull()
                val bitsName = word.substringBeforeLast(bitsCount)
                if (parsedBits != null) {
                    cheerEmoteList.findLast { it.name.equals(bitsName, true) && it.minBits <= parsedBits }
                } else null
            } else null
            if (cheerEmote != null) {
                savedEmotes.add(word)
                cheerEmotes.add(cheerEmote)
            } else {
                val emote = emotesByName[word]
                if (emote != null) {
                    savedEmotes.add(word)
                    emotes.add(emote)
                }
            }
        }
    }
}
