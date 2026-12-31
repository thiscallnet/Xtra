package com.github.andreyasadchy.xtra.ui.multiview.ui

import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.ui.multiview.MultiviewSessionReducer.stableIdentity

/** Shared by restored selections, followed rows and asynchronous login lookups. */
internal class MultiviewSelection(private val excluded: Set<String>, val limit: Int) {
    private val selections = linkedMapOf<String, Stream>()
    val streams: Collection<Stream> get() = selections.values
    val full: Boolean get() = selections.size >= limit

    enum class Result { ADDED, DUPLICATE, FULL, UNAVAILABLE }

    fun isExcluded(stream: Stream) = stableIdentity(stream) in excluded || loginKey(stream) in excluded

    private fun loginKey(stream: Stream) = stream.channelLogin?.trim()?.takeIf { it.isNotEmpty() }?.let {
        "login:${it.lowercase()}"
    }

    private fun selectionKey(stream: Stream): String? {
        stableIdentity(stream)?.takeIf(selections::containsKey)?.let { return it }
        val login = loginKey(stream) ?: return null
        return selections.entries.firstOrNull { loginKey(it.value) == login }?.key
    }

    fun contains(stream: Stream) = selectionKey(stream) != null

    fun remove(stream: Stream) = selections.remove(selectionKey(stream)) != null

    fun add(stream: Stream): Result {
        val key = stableIdentity(stream) ?: return Result.UNAVAILABLE
        if (isExcluded(stream) || contains(stream)) return Result.DUPLICATE
        if (full) return Result.FULL
        selections[key] = stream
        return Result.ADDED
    }
}
