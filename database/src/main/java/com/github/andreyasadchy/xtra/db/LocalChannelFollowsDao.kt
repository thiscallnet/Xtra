package com.github.andreyasadchy.xtra.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.github.andreyasadchy.xtra.model.ui.LocalChannelFollow
import kotlinx.coroutines.flow.Flow

@Dao
interface LocalChannelFollowsDao {

    @Query("SELECT EXISTS(SELECT 1 FROM local_follows)")
    fun observeHasFollows(): Flow<Boolean>

    @Query("SELECT * FROM local_follows")
    fun getAll(): List<LocalChannelFollow>

    @Query("SELECT * FROM local_follows WHERE userId = :id")
    fun getById(id: String): LocalChannelFollow?

    @Insert
    fun insert(item: LocalChannelFollow)

    @Delete
    fun delete(item: LocalChannelFollow)

    @Query("UPDATE local_follows SET userLogin = :login, userName = :name WHERE id = (SELECT id FROM local_follows WHERE userId = :id LIMIT 1)")
    fun updateChannelIdentity(id: String, login: String, name: String): Int

    @Update
    fun update(item: LocalChannelFollow)
}
