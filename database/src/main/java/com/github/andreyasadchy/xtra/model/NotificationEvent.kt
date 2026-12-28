package com.github.andreyasadchy.xtra.model

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "notification_events", indices = [Index("channelId"), Index("queuedAt")])
data class NotificationEvent(
    @PrimaryKey
    val eventId: String,
    val channelId: String,
    val streamId: String?,
    val channelLogin: String?,
    val channelName: String?,
    val channelImageURL: String?,
    val gameName: String?,
    val title: String?,
    val thumbnailURL: String?,
    val createdAt: String?,
    val viewerCount: Int?,
    val startedAt: Long,
    val queuedAt: Long,
)
