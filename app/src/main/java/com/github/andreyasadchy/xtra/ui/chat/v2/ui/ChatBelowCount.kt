package com.github.andreyasadchy.xtra.ui.chat.v2.ui

internal fun countBelow(lastVisible: Int, size: Int, pageStart: Long?, archiveEnd: Long, tailSize: Int): Long {
    if (lastVisible !in 0 until size) return 0
    val available = if (pageStart == null) size.toLong() else archiveEnd + tailSize - pageStart
    return (available - lastVisible - 1).coerceAtLeast(0)
}
