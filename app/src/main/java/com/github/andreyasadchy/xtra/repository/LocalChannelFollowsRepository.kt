package com.github.andreyasadchy.xtra.repository

import com.github.andreyasadchy.xtra.db.BookmarksDao
import com.github.andreyasadchy.xtra.db.LocalChannelFollowsDao
import com.github.andreyasadchy.xtra.db.OfflineVideosDao
import com.github.andreyasadchy.xtra.model.ui.LocalChannelFollow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class LocalChannelFollowsRepository(
    private val localChannelFollowsDao: LocalChannelFollowsDao,
    private val offlineVideosDao: OfflineVideosDao,
    private val bookmarksDao: BookmarksDao,
    private val onChanged: () -> Unit = {},
) {

    suspend fun getAll() = withContext(Dispatchers.IO) {
        localChannelFollowsDao.getAll()
    }

    suspend fun getById(id: String) = withContext(Dispatchers.IO) {
        localChannelFollowsDao.getById(id)
    }

    suspend fun save(item: LocalChannelFollow) = withContext(Dispatchers.IO) {
        localChannelFollowsDao.insert(item)
        onChanged()
    }

    suspend fun delete(item: LocalChannelFollow) = withContext(Dispatchers.IO) {
        localChannelFollowsDao.delete(item)
        onChanged()
    }

    suspend fun updateChannelIdentity(id: String, login: String, name: String) = withContext(Dispatchers.IO) {
        if (localChannelFollowsDao.updateChannelIdentity(id, login, name) > 0) onChanged()
    }

    suspend fun update(item: LocalChannelFollow) = withContext(Dispatchers.IO) {
        localChannelFollowsDao.update(item)
        onChanged()
    }

    suspend fun deleteOldImages() = withContext(Dispatchers.IO) {
        localChannelFollowsDao.getAll().forEach { item ->
            item.channelLogo?.let {
                val userId = item.userId
                if (it.isNotBlank()
                    && !userId.isNullOrBlank()
                    && bookmarksDao.getByUserId(userId).isEmpty()
                    && offlineVideosDao.getByUserId(userId).isEmpty()
                ) {
                    File(it).delete()
                }
            }
        }
    }
}
