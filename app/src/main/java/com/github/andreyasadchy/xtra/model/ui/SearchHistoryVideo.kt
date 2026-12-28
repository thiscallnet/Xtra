package com.github.andreyasadchy.xtra.model.ui

import org.json.JSONException
import org.json.JSONObject

/** Rebuilds the video this entry was saved from; null for other kinds or unreadable data. */
internal fun SearchHistoryItem.toVideo(): Video? {
    if (!isVideo) return null
    val json = try { JSONObject(payload ?: return null) } catch (_: JSONException) { return null }
    fun str(key: String) = json.optString(key, "").takeIf { it.isNotEmpty() }
    return Video(
        id = refId,
        channelId = str("channelId"),
        channelLogin = str("channelLogin"),
        channelName = str("channelName"),
        channelImageURL = str("channelImageURL"),
        gameId = str("gameId"),
        gameSlug = str("gameSlug"),
        gameName = str("gameName"),
        title = title,
        thumbnailURL = str("thumbnailURL"),
        createdAt = str("createdAt"),
        durationSeconds = if (json.has("durationSeconds")) json.optInt("durationSeconds") else null,
        type = str("type"),
        animatedPreviewURL = str("animatedPreviewURL"),
    )
}

internal fun SearchHistoryItem.Companion.video(video: Video): SearchHistoryItem? {
    val id = video.id?.takeIf { it.isNotBlank() } ?: return null
    val title = video.title?.takeIf { it.isNotBlank() } ?: return null
    val payload = JSONObject().apply {
        put("channelId", video.channelId)
        put("channelLogin", video.channelLogin)
        put("channelName", video.channelName)
        put("channelImageURL", video.channelImageURL)
        put("gameId", video.gameId)
        put("gameSlug", video.gameSlug)
        put("gameName", video.gameName)
        put("thumbnailURL", video.thumbnailURL)
        put("createdAt", video.createdAt)
        video.durationSeconds?.let { put("durationSeconds", it) }
        put("type", video.type)
        put("animatedPreviewURL", video.animatedPreviewURL)
    }.toString()
    return SearchHistoryItem(SearchHistoryItem.KIND_VIDEO, id, title, null, video.thumbnail, 1, System.currentTimeMillis(), payload)
}
