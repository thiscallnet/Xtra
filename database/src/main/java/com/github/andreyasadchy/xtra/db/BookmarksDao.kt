package com.github.andreyasadchy.xtra.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.github.andreyasadchy.xtra.model.ui.Bookmark
import kotlinx.coroutines.flow.Flow

data class BookmarkVideoId(val videoId: String?)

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

    @Update
    fun update(item: Bookmark)
}
