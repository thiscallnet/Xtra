package com.github.andreyasadchy.xtra.ui.download

import com.github.andreyasadchy.xtra.model.chat.Emote

/** Same winner as a stable sort by source followed by a first-name lookup. */
internal fun indexDownloadEmotes(emotes: List<Emote>): Map<String, Emote> = buildMap {
    for (emote in emotes) {
        val name = emote.name ?: continue
        val current = get(name)
        if (current == null || compareValues(emote.source, current.source) < 0) put(name, emote)
    }
}
