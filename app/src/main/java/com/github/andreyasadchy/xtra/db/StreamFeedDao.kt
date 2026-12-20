package com.github.andreyasadchy.xtra.db

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

private const val ACTIVE_STREAMS = """
        SELECT items.*
        FROM stream_feed_items AS items
        WHERE items.feedKey = :feedKey
          AND (
            NOT EXISTS (
                SELECT 1 FROM stream_feed_states
                WHERE feedKey = :feedKey
            )
            OR items.generation = (
                SELECT activeGeneration FROM stream_feed_states
                WHERE feedKey = :feedKey
            )
          )
"""

private const val POSITIONED_STREAMS = ACTIVE_STREAMS + " ORDER BY items.position ASC, items.itemKey ASC"

// Use the channel index and sort before paging or applying the overview limit.
private const val MOST_WATCHED_STREAMS = ACTIVE_STREAMS + """
    ORDER BY COALESCE((
        SELECT SUM(watched_ms) FROM viewing_intervals
        WHERE channel_id = items.channelId AND watched_ms > 0
    ), 0) DESC, items.viewerCount DESC, items.position ASC, items.itemKey ASC
"""

@Dao
interface StreamFeedDao {

    @Query(POSITIONED_STREAMS)
    fun pagingSource(feedKey: String): PagingSource<Int, CachedStreamFeedItem>

    @Query(MOST_WATCHED_STREAMS)
    fun mostWatchedPagingSource(feedKey: String): PagingSource<Int, CachedStreamFeedItem>

    @Query(MOST_WATCHED_STREAMS + " LIMIT :limit")
    fun mostWatchedItems(feedKey: String, limit: Int): Flow<List<CachedStreamFeedItem>>

    @Query("SELECT * FROM stream_feed_items WHERE feedKey = :feedKey ORDER BY position ASC, itemKey ASC")
    fun itemsForFeed(feedKey: String): List<CachedStreamFeedItem>

    @Query(POSITIONED_STREAMS)
    fun activeItems(feedKey: String): List<CachedStreamFeedItem>

    @Query(
        """
        SELECT COUNT(*)
        FROM stream_feed_items AS items
        WHERE items.feedKey = :feedKey
          AND (
            NOT EXISTS (
                SELECT 1 FROM stream_feed_states
                WHERE feedKey = :feedKey
            )
            OR items.generation = (
                SELECT activeGeneration FROM stream_feed_states
                WHERE feedKey = :feedKey
            )
          )
        """
    )
    fun activeItemCount(feedKey: String): Int

    @Query("SELECT MAX(position) FROM stream_feed_items WHERE feedKey = :feedKey AND generation = :generation")
    fun lastPosition(feedKey: String, generation: Long): Int?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertItems(items: List<CachedStreamFeedItem>)

    @Query("DELETE FROM stream_feed_items WHERE feedKey = :feedKey")
    fun deleteItems(feedKey: String)

    @Query("DELETE FROM stream_feed_items WHERE feedKey = :feedKey AND generation != :generation")
    fun deleteItemsExceptGeneration(feedKey: String, generation: Long)

    @Query("SELECT * FROM stream_feed_states WHERE feedKey = :feedKey")
    fun state(feedKey: String): StreamFeedState?

    @Query("SELECT * FROM stream_feed_states WHERE feedKey = :feedKey")
    fun observeState(feedKey: String): Flow<StreamFeedState?>

    @Query("SELECT * FROM stream_feed_states ORDER BY lastAccessAt DESC")
    fun allStates(): List<StreamFeedState>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertState(state: StreamFeedState)

    @Query("DELETE FROM stream_feed_states WHERE feedKey = :feedKey")
    fun deleteState(feedKey: String)
}
