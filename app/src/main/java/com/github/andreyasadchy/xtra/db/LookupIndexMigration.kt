package com.github.andreyasadchy.xtra.db

import androidx.room.migration.Migration

internal val lookupIndexMigration = Migration(56, 57) { db ->
    db.execSQL("CREATE INDEX IF NOT EXISTS index_videos_chatUrl ON videos(chatUrl)")
    db.execSQL(
        "CREATE INDEX IF NOT EXISTS index_shown_notifications_channelId_startedAt " +
            "ON shown_notifications(channelId, startedAt)"
    )
}
