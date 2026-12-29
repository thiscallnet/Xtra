package com.github.andreyasadchy.xtra.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.github.andreyasadchy.xtra.model.ui.Bookmark
import kotlinx.coroutines.flow.Flow

data class BookmarkVideoId(val videoId: String?)

// Only fields owned by video refresh. Roles, artwork for the channel and game data
// can change independently while a network request is outstanding.
data class BookmarkMetadata(
    val id: Int,
    val videoId: String?,
    val userId: String?,
    val userLogin: String?,
    val userName: String?,
    val title: String?,
    val createdAt: String?,
    val thumbnail: String?,
    val type: String?,
    val duration: String?,
    val animatedPreviewURL: String?,
)

fun Bookmark.metadata() = BookmarkMetadata(
    id, videoId, userId, userLogin, userName, title, createdAt, thumbnail, type, duration, animatedPreviewURL,
)

@Dao
interface BookmarksDao {

    @Query("SELECT videoId FROM bookmarks")
    fun videoIds(): Flow<List<BookmarkVideoId>>

    @Query("SELECT * FROM bookmarks")
    fun getAllFlow(): Flow<List<Bookmark>>

    @Query("SELECT * FROM bookmarks")
    fun getAll(): List<Bookmark>

    @Query("SELECT * FROM bookmarks WHERE videoId = :id")
    fun getByVideoId(id: String): Bookmark?

    @Query("SELECT * FROM bookmarks WHERE userId = :id")
    fun getByUserId(id: String): List<Bookmark>

    @Insert
    fun insert(item: Bookmark)

    @Delete
    fun delete(item: Bookmark)

    @Query("UPDATE bookmarks SET userLogin = :login, userName = :name WHERE userId = :id")
    fun updateChannelIdentity(id: String, login: String, name: String): Int

    @Query("UPDATE bookmarks SET userType = :type, userBroadcasterType = :broadcaster WHERE id = :id AND userId = :userId")
    fun updateRoles(id: Int, userId: String, type: String?, broadcaster: String?)

    @Query("UPDATE bookmarks SET userLogin = :login, userName = :name, userLogo = :logo WHERE userId = :id")
    fun updateChannel(id: String, login: String?, name: String?, logo: String?)

    @Query("SELECT * FROM bookmarks WHERE id = :id")
    fun getById(id: Int): Bookmark?

    // Continue Watching can hold the local image passed to the player from a bookmark.
    @Query("""
        SELECT EXISTS(SELECT 1 FROM bookmarks WHERE thumbnail = :path)
            OR EXISTS(SELECT 1 FROM video_history WHERE thumbnailURL = :path)
    """)
    fun usesThumbnail(path: String): Boolean

    @Update(entity = Bookmark::class)
    fun updateMetadata(item: BookmarkMetadata): Int

    @Transaction
    fun refresh(expected: BookmarkMetadata, next: BookmarkMetadata): Boolean {
        if (getById(expected.id)?.metadata() != expected) return false
        return updateMetadata(next) == 1
    }
}
