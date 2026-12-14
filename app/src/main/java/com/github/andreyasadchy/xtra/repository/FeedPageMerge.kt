package com.github.andreyasadchy.xtra.repository

/**
 * Keep the first occurrence of each incoming key. An overlap updates its original
 * slot. Only the incoming rows need to be persisted, even for a long feed.
 */
internal inline fun <T, P> mergeFeedPage(
    active: List<T>,
    page: List<P>,
    activeKey: (T) -> String?,
    pageKey: (P) -> String?,
    update: (P, Int) -> T,
): List<T> {
    val pending = LinkedHashMap<String, P>()
    for (item in page) {
        val key = pageKey(item) ?: continue
        pending.putIfAbsent(key, item)
    }
    if (pending.isEmpty()) return active
    val result = ArrayList<T>(active.size + pending.size)
    for (item in active) {
        val replacement = pending.remove(activeKey(item))
        result.add(if (replacement == null) item else update(replacement, result.size))
    }
    for (item in pending.values) result.add(update(item, result.size))
    return result
}
