package com.github.andreyasadchy.xtra.repository

import android.net.Uri
import com.github.andreyasadchy.xtra.db.BookmarksDao
import com.github.andreyasadchy.xtra.db.OfflineVideosDao
import com.github.andreyasadchy.xtra.model.ui.OfflineVideo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

class OfflineVideosRepository(
    private val offlineVideosDao: OfflineVideosDao,
    private val bookmarksDao: BookmarksDao,
    private val filesDir: File,
) {

    // Deletes and conversions must inspect shared playlists in sequence, even across Saved hosts.
    val deletionMutex = Mutex()
    internal val videosInUse = ConcurrentHashMap.newKeySet<Int>()

    fun getAll() = offlineVideosDao.getAll()

    suspend fun getById(id: Int) = withContext(Dispatchers.IO) {
        offlineVideosDao.getById(id)
    }

    suspend fun hasUrl(url: String) = withContext(Dispatchers.IO) {
        offlineVideosDao.hasUrl(url)
    }

    suspend fun getActiveDownloads() = withContext(Dispatchers.IO) {
        offlineVideosDao.getActiveDownloads()
    }

    suspend fun getWaitingDownloads() = withContext(Dispatchers.IO) {
        offlineVideosDao.getWaitingDownloads()
    }

    suspend fun getByUserId(id: String) = withContext(Dispatchers.IO) {
        offlineVideosDao.getByUserId(id)
    }

    suspend fun getPlaylists() = withContext(Dispatchers.IO) {
        offlineVideosDao.getPlaylists()
    }

    suspend fun save(video: OfflineVideo) = withContext(Dispatchers.IO) {
        offlineVideosDao.insert(video)
    }

    // Bookmark artwork can be replaced or retired independently of a queued download.
    // Finish copying it before the row (and the service start event) becomes visible.
    internal suspend fun saveVideoDownload(localThumbnail: String?, video: OfflineVideo) = withContext(Dispatchers.IO) {
        if (localThumbnail == null) return@withContext offlineVideosDao.insert(video)
        val copy = copyThumbnail(localThumbnail, video.videoId)
        video.thumbnail = copy?.path
        try {
            offlineVideosDao.insert(video)
        } catch (error: Throwable) {
            copy?.delete()
            throw error
        }
    }

    private fun copyThumbnail(path: String, videoId: String?): File? {
        if (videoId.isNullOrBlank()) return null
        val cache = File(filesDir, "thumbnails")
        var copy: File? = null
        return try {
            // Refresh may have finished while the download dialog was open.
            val source = File(path).takeIf { it.isFile }
                ?: bookmarksDao.getByVideoId(videoId)?.thumbnail?.let(::File)
                ?: return null
            if (source.parentFile != cache || source.canonicalFile != File(cache.canonicalFile, source.name)) return null
            val directory = File(filesDir, "download-thumbnails").apply { mkdirs() }
            val target = File.createTempFile("video-", ".img", directory)
            copy = target
            source.inputStream().use { input ->
                target.outputStream().use { output ->
                    if (input.copyTo(output) == 0L) throw IOException("Empty thumbnail")
                }
            }
            target
        } catch (_: IOException) {
            copy?.delete()
            null
        }
    }

    suspend fun delete(video: OfflineVideo) = withContext(Dispatchers.IO) {
        video.videoId?.let { id ->
            val thumbnail = video.thumbnail?.let(::File)
            if (thumbnail?.parentFile == File(filesDir, "download-thumbnails") &&
                thumbnail.name.startsWith("video-") && thumbnail.extension == "img"
            ) {
                if (offlineVideosDao.getByVideoId(id).none { it.id != video.id && it.thumbnail == thumbnail.path } &&
                    !bookmarksDao.usesThumbnail(thumbnail.path)
                ) {
                    deleteCachedImage(thumbnail.path, "download-thumbnails", thumbnail.name)
                }
            } else if (id.isNotBlank() && offlineVideosDao.getByVideoId(id).none { it.id != video.id } && bookmarksDao.getByVideoId(id) == null) {
                deleteCachedImage(video.thumbnail, "thumbnails", id)
            }
        }
        video.channelId?.let { id ->
            if (id.isNotBlank() && getByUserId(id).none { it.id != video.id } && bookmarksDao.getByUserId(id).isEmpty()) {
                deleteCachedImage(video.channelLogo, "profile_pics", id)
            }
        }
        offlineVideosDao.delete(video)
    }

    /** A thumbnail may be the video itself or a playlist segment, rather than a cached image. */
    private fun deleteCachedImage(path: String?, directory: String, id: String) {
        if (path.isNullOrBlank()) return
        val image = File(path)
        val cache = File(filesDir, directory)
        // Old rows may contain remote thumbnails, document URIs or inaccessible media paths.
        // Only resolve our own cache entries. A cache miss must not block removal from Saved.
        if (image.parentFile != cache || image.name != id) return
        val canonical = try {
            image.canonicalFile.also { if (it != File(cache.canonicalFile, id)) return }
        } catch (_: IOException) {
            return
        }
        // Imported records can reference an existing cache file as media. Keep those bytes too.
        val referencePaths = setOf(path, image.path, canonical.path)
        if (referencePaths.any { candidate ->
                offlineVideosDao.getMediaReferenceIds(candidate).isNotEmpty() ||
                    offlineVideosDao.getMediaReferenceIds(Uri.fromFile(File(candidate)).toString()).isNotEmpty()
            }
        ) return
        image.delete()
    }

    suspend fun update(video: OfflineVideo) = withContext(Dispatchers.IO) {
        offlineVideosDao.update(video)
    }

    suspend fun getMediaPaths(excluding: Int? = null) = withContext(Dispatchers.IO) {
        offlineVideosDao.getMediaPaths(excluding)
    }

    suspend fun publishClip(video: OfflineVideo, target: String, bytes: Long) = withContext(Dispatchers.IO) {
        check(offlineVideosDao.publishClip(video.id, video.url, target, bytes, OfflineVideo.STATUS_DOWNLOADING) == 1) {
            "The clip changed during download"
        }
    }

    suspend fun updateConversionProgress(id: Int, source: String, expectedStatus: Int, progress: Int, maximum: Int, status: Int) =
        withContext(Dispatchers.IO) {
            check(offlineVideosDao.updateConversionProgress(id, source, expectedStatus, progress, maximum, status) == 1) {
                "The playlist changed during conversion"
            }
        }

    suspend fun completeConversion(id: Int, source: String, target: String, thumbnail: String, count: Int) = withContext(Dispatchers.IO) {
        check(offlineVideosDao.completeConversion(id, source, target, thumbnail, count) == 1) {
            "The original playlist is no longer available"
        }
    }

    suspend fun updateMove(source: String, video: OfflineVideo) = withContext(Dispatchers.IO) {
        val updated = offlineVideosDao.updateMove(
            video.id, source, video.progress, video.maxProgress, video.url, video.chatUrl, video.thumbnail,
        )
        check(updated == 1) { "The download changed during the move" }
    }

    suspend fun attachChat(video: OfflineVideo) = withContext(Dispatchers.IO) {
        offlineVideosDao.attachChat(
            video.id, requireNotNull(video.chatUrl), video.name, video.channelId, video.channelLogin,
            video.channelName, video.gameId, video.gameSlug, video.gameName, video.uploadDate, video.videoId,
        )
    }

    suspend fun completeMove(id: Int, status: Int) = withContext(Dispatchers.IO) {
        offlineVideosDao.completeMove(id, status)
    }

    suspend fun updatePosition(id: Int, position: Long) = withContext(Dispatchers.IO) {
        offlineVideosDao.updatePosition(id, position)
    }

    suspend fun deletePositions() = withContext(Dispatchers.IO) {
        offlineVideosDao.deletePositions()
    }
}
