package com.github.andreyasadchy.xtra.model

import com.github.andreyasadchy.xtra.model.ui.Stream

internal fun NotificationEvent.toStream() = Stream(
    id = streamId,
    channelId = channelId,
    channelLogin = channelLogin,
    channelName = channelName,
    channelImageURL = channelImageURL,
    gameName = gameName,
    title = title,
    thumbnailURL = thumbnailURL,
    createdAt = createdAt,
    viewerCount = viewerCount,
)

internal fun notificationEventFromStream(stream: Stream, startedAt: Long): NotificationEvent? {
    val channelId = stream.channelId?.takeIf { it.isNotBlank() } ?: return null
    return NotificationEvent(
        eventId = "$channelId:${stream.id ?: startedAt}",
        channelId = channelId,
        streamId = stream.id,
        channelLogin = stream.channelLogin,
        channelName = stream.channelName,
        channelImageURL = stream.channelImageURL,
        gameName = stream.gameName,
        title = stream.title,
        thumbnailURL = stream.thumbnailURL,
        createdAt = stream.createdAt,
        viewerCount = stream.viewerCount,
        startedAt = startedAt,
        queuedAt = System.currentTimeMillis(),
    )
}
