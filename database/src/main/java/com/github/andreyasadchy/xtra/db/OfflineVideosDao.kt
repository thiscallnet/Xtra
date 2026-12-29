package com.github.andreyasadchy.xtra.db

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.github.andreyasadchy.xtra.model.ui.OfflineVideo

@Dao
interface OfflineVideosDao {

    @Query("SELECT * FROM videos ORDER BY id DESC")
    fun getAll(): PagingSource<Int, OfflineVideo>

    @Query("SELECT * FROM videos WHERE id = :id")
    fun getById(id: Int): OfflineVideo?

    @Query("SELECT EXISTS(SELECT 1 FROM videos WHERE url = :url)")
    fun hasUrl(url: String): Boolean

    @Query("SELECT * FROM videos WHERE status = ${OfflineVideo.STATUS_DOWNLOADING} OR status = ${OfflineVideo.STATUS_WAITING_FOR_STREAM}")
    fun getActiveDownloads(): List<OfflineVideo>

    @Query("SELECT * FROM videos WHERE status = ${OfflineVideo.STATUS_WAITING_FOR_WIFI}")
    fun getWaitingDownloads(): List<OfflineVideo>

    @Query("SELECT * FROM videos WHERE videoId = :id")
    fun getByVideoId(id: String): List<OfflineVideo>

    @Query("SELECT * FROM videos WHERE channel_id = :id")
    fun getByUserId(id: String): List<OfflineVideo>

    @Query("SELECT id FROM videos WHERE url = :uri OR chatUrl = :uri")
    fun getMediaReferenceIds(uri: String): List<Int>

    @Query("SELECT * FROM videos WHERE lower(url) LIKE '%.m3u8'")
    fun getPlaylists(): List<OfflineVideo>

    @Insert
    fun insert(video: OfflineVideo): Long

    @Delete
    fun delete(video: OfflineVideo)

    @Query("UPDATE videos SET channel_login = :login, channel_name = :name WHERE channel_id = :id")
    fun updateChannelIdentity(id: String, login: String, name: String): Int

    @Update
    fun update(video: OfflineVideo)

    @Query("""
        SELECT url FROM videos WHERE url IS NOT NULL AND (:excluding IS NULL OR id != :excluding)
        UNION SELECT chatUrl FROM videos WHERE chatUrl IS NOT NULL AND (:excluding IS NULL OR id != :excluding)
    """)
    fun getMediaPaths(excluding: Int?): List<String>

    @Query("""
        UPDATE videos SET url = :target, progress = max_progress, bytes = :bytes
        WHERE id = :id AND url IS :previous AND status = :downloading
    """)
    fun publishClip(id: Int, previous: String?, target: String, bytes: Long, downloading: Int): Int

    @Query("""
        UPDATE videos SET progress = :progress, max_progress = :maximum, status = :status
        WHERE id = :id AND url = :source AND status = :expectedStatus
    """)
    fun updateConversionProgress(id: Int, source: String, expectedStatus: Int, progress: Int, maximum: Int, status: Int): Int

    @Query("""
        UPDATE videos SET url = :target, thumbnail = :thumbnail, progress = :count, max_progress = :count,
            status = ${OfflineVideo.STATUS_DOWNLOADED}
        WHERE id = :id AND url = :source AND status = ${OfflineVideo.STATUS_CONVERTING}
    """)
    fun completeConversion(id: Int, source: String, target: String, thumbnail: String, count: Int): Int

    @Query("""
        UPDATE videos SET status = ${OfflineVideo.STATUS_MOVING}, progress = :progress, max_progress = :maximum,
            url = :url, chatUrl = :chatUrl, thumbnail = :thumbnail
        WHERE id = :id AND url = :source
    """)
    fun updateMove(id: Int, source: String, progress: Int, maximum: Int, url: String?, chatUrl: String?, thumbnail: String?): Int

    @Query("""
        UPDATE videos SET chatUrl = :chatUrl, name = :name, channel_id = :channelId, channel_login = :channelLogin,
            channel_name = :channelName, gameId = :gameId, gameSlug = :gameSlug, gameName = :gameName,
            upload_date = :uploadDate, videoId = :videoId
        WHERE id = :id
    """)
    fun attachChat(
        id: Int, chatUrl: String, name: String?, channelId: String?, channelLogin: String?, channelName: String?,
        gameId: String?, gameSlug: String?, gameName: String?, uploadDate: Long?, videoId: String?,
    )

    @Query("UPDATE videos SET status = :status WHERE id = :id AND status = ${OfflineVideo.STATUS_MOVING}")
    fun completeMove(id: Int, status: Int)

    @Query("UPDATE videos SET last_watch_position = :position WHERE id = :id")
    fun updatePosition(id: Int, position: Long)

    @Query("UPDATE videos SET last_watch_position = null")
    fun deletePositions()
}
