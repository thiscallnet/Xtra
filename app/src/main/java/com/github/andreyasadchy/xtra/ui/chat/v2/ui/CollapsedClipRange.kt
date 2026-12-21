package com.github.andreyasadchy.xtra.ui.chat.v2.ui

private val clipUrl = Regex(
    """(?i)(?:https?://)?(?:(?:www\.)?twitch\.tv/(?:[^/\s]+/)?clip/|clips\.twitch\.tv/)([\w-]+)/?(?:[?#]\S*)?""",
)

// Use Linkify's bounds so tracking parameters disappear but surrounding prose stays.
internal fun collapsedClipRange(text: CharSequence, start: Int, end: Int, resolved: Set<String>): IntRange? {
    val match = clipUrl.matchEntire(text.subSequence(start, end)) ?: return null
    if (match.groupValues[1] !in resolved) return null
    val trimSpace = start > 0 && text[start - 1] == ' ' &&
        (end == text.length || text[end].isWhitespace() || text[end] in ".,!?;:")
    return (if (trimSpace) start - 1 else start) until end
}
