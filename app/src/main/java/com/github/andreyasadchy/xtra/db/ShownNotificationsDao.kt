package com.github.andreyasadchy.xtra.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.github.andreyasadchy.xtra.model.NotificationEvent
import com.github.andreyasadchy.xtra.model.ShownNotification

@Dao
interface ShownNotificationsDao {

    @Query("SELECT * FROM shown_notifications")
    fun getAll(): List<ShownNotification>

    @Query("SELECT * FROM shown_notifications WHERE channelId = :channelId ORDER BY startedAt DESC LIMIT 1")
    fun getById(channelId: String): ShownNotification?

    @Query("SELECT * FROM shown_notifications WHERE streamId = :streamId LIMIT 1")
    fun getByStreamId(streamId: String): ShownNotification?

    @Query("SELECT streamId FROM shown_notifications WHERE streamId IN (:ids)")
    fun seenStreamIds(ids: List<String>): List<String>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insert(item: ShownNotification): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertList(items: List<ShownNotification>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun enqueue(event: NotificationEvent)

    @Query("SELECT EXISTS(SELECT 1 FROM notifications WHERE channelId = :channelId)")
    fun isMonitored(channelId: String): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM shown_notifications WHERE channelId = :channelId AND startedAt > :startedAt)")
    fun hasNewerBroadcast(channelId: String, startedAt: Long): Boolean

    // A crash must never leave a seen marker without its pending alert.
    @Transaction
    fun claim(item: ShownNotification, event: NotificationEvent?): Boolean {
        if (event != null && !isMonitored(item.channelId)) return false
        if (insert(item) == -1L) return false
        val legacy = getByStreamId(ShownNotification.legacyStreamId(item.channelId, item.startedAt))
        if (legacy != null) {
            deleteList(listOf(legacy))
            return false
        }
        if (event != null) {
            // Remember stale IDs too. Repeated late snapshots must not re-alert after a restart.
            if (hasNewerBroadcast(item.channelId, item.startedAt)) return false
            enqueue(event)
        }
        return true
    }

    @Delete
    fun deleteList(items: List<ShownNotification>)
}
