package com.github.andreyasadchy.xtra.repository

import android.graphics.BitmapFactory
import android.net.Uri
import com.github.andreyasadchy.xtra.db.BookmarkIgnoredUsersDao
import com.github.andreyasadchy.xtra.db.BookmarkMetadata
import com.github.andreyasadchy.xtra.db.BookmarksDao
import com.github.andreyasadchy.xtra.db.OfflineVideosDao
import com.github.andreyasadchy.xtra.model.ui.Bookmark
import com.github.andreyasadchy.xtra.model.ui.BookmarkIgnoredUser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream

class BookmarksRepository(
    private val bookmarksDao: BookmarksDao,
    private val bookmarkIgnoredUsersDao: BookmarkIgnoredUsersDao,
    private val offlineVideosDao: OfflineVideosDao,
    filesDir: File,
) {

    fun videoIds() = bookmarksDao.videoIds()
        .map { rows -> rows.mapTo(HashSet(rows.size)) { it.videoId } }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)

    fun getAllFlow() = bookmarksDao.getAllFlow()

    suspend fun getAll() = withContext(Dispatchers.IO) {
        bookmarksDao.getAll()
    }

    suspend fun getByVideoId(id: String) = withContext(Dispatchers.IO) {
        bookmarksDao.getByVideoId(id)
    }

    suspend fun save(item: Bookmark) = withContext(Dispatchers.IO) {
        bookmarksDao.insert(item)
    }

    private val thumbnails = File(filesDir, "thumbnails")

    suspend fun delete(item: Bookmark) = withContext(Dispatchers.IO) {
        val current = bookmarksDao.getById(item.id) ?: return@withContext
        bookmarksDao.delete(current)
        retireThumbnail(current.id, current.videoId, current.thumbnail)
        val userId = current.userId
        if (!userId.isNullOrBlank() && bookmarksDao.getByUserId(userId).isEmpty() && offlineVideosDao.getByUserId(userId).isEmpty()) {
            current.userLogo?.takeIf { it.isNotBlank() }?.let { File(it).delete() }
        }
        Unit
    }

    private fun retireThumbnail(id: Int, videoId: String?, path: String?) {
        if (path.isNullOrBlank()) return
        val file = File(path)
        if (file.parentFile != thumbnails || (file.name != videoId && !file.name.startsWith("bookmark-$id-"))) return
        if (bookmarksDao.usesThumbnail(path) || offlineVideosDao.getMediaReferenceIds(path).isNotEmpty()) return
        if (offlineVideosDao.getMediaReferenceIds(Uri.fromFile(file).toString()).isNotEmpty()) return
        if (videoId != null && offlineVideosDao.getByVideoId(videoId).any { it.thumbnail == path }) return
        file.delete()
    }

    suspend fun updateRoles(item: Bookmark) = withContext(Dispatchers.IO) {
        bookmarksDao.updateRoles(item.id, requireNotNull(item.userId), item.userType, item.userBroadcasterType)
    }

    suspend fun updateChannel(id: String, login: String?, name: String?, logo: String?) = withContext(Dispatchers.IO) {
        bookmarksDao.updateChannel(id, login, name, logo)
    }

    internal suspend fun refresh(
        expected: BookmarkMetadata,
        next: BookmarkMetadata,
        manual: Boolean,
        fetchThumbnail: (suspend (OutputStream) -> Unit)?,
    ) = withContext(Dispatchers.IO) {
        val changed = next != expected
        if (!manual && !changed && expected.thumbnail?.let { File(it).length() > 0 } == true) return@withContext false

        // Use a new path so a failed refresh cannot truncate shared artwork, and Coil sees a new key.
        var staged: File? = null
        var committed = false
        try {
            val artwork = try {
                fetchThumbnail?.let { fetch ->
                    thumbnails.mkdirs()
                    val file = File.createTempFile("bookmark-${expected.id}-", ".img", thumbnails)
                    staged = file
                    file.outputStream().use { fetch(it) }
                    val options = BitmapFactory.Options().apply { inSampleSize = 4 }
                    val decoded = BitmapFactory.decodeFile(file.path, options) ?: return@let null
                    decoded.recycle()
                    file.path
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                null
            }
            if (!changed && artwork == null) return@withContext false
            currentCoroutineContext().ensureActive()
            val update = if (artwork == null) next else next.copy(thumbnail = artwork)
            if (!bookmarksDao.refresh(expected, update)) return@withContext false
            if (artwork != null) {
                committed = true
                retireThumbnail(expected.id, expected.videoId, expected.thumbnail)
            }
            true
        } finally {
            if (!committed) staged?.delete()
        }
    }

    fun getIgnoredUsersFlow() = bookmarkIgnoredUsersDao.getAllFlow()

    suspend fun getIgnoredUsers() = withContext(Dispatchers.IO) {
        bookmarkIgnoredUsersDao.getAll()
    }

    suspend fun getIgnoredUser(id: String) = withContext(Dispatchers.IO) {
        bookmarkIgnoredUsersDao.getById(id)
    }

    suspend fun saveIgnoredUser(item: BookmarkIgnoredUser) = withContext(Dispatchers.IO) {
        bookmarkIgnoredUsersDao.insert(item)
    }

    suspend fun deleteIgnoredUser(item: BookmarkIgnoredUser) = withContext(Dispatchers.IO) {
        bookmarkIgnoredUsersDao.delete(item)
    }
}
