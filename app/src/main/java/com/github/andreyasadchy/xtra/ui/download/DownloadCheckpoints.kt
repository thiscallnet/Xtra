package com.github.andreyasadchy.xtra.ui.download

import com.github.andreyasadchy.xtra.model.ui.DownloadProgress
import com.github.andreyasadchy.xtra.model.ui.OfflineVideo
import com.github.andreyasadchy.xtra.repository.OfflineVideosRepository
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// Media and chat share one mutable Room entity. Keep the mutex until Room has
// bound it, but never hold the live progress monitor across a suspension.
internal class DownloadCheckpoints {
    private val mutex = Mutex()

    suspend fun publishClip(
        repository: OfflineVideosRepository,
        video: OfflineVideo,
        current: DownloadProgress,
        url: String,
        bytes: Long,
    ) = repository.deletionMutex.withLock {
        mutex.withLock {
            currentCoroutineContext().ensureActive()
            // Once Room commits, cancellation must not remove the file it now references.
            withContext(NonCancellable) {
                repository.publishClip(video, url, bytes)
                synchronized(current) {
                    video.url = url
                    current.bytes = bytes
                    current.progress = current.maxProgress
                }
            }
        }
    }

    suspend fun initializeChat(
        video: OfflineVideo,
        current: DownloadProgress,
        url: String,
        duration: Int,
        start: Int,
        persist: suspend (OfflineVideo) -> Unit,
    ) = mutex.withLock {
        synchronized(current) {
            current.maxChatProgress = duration
            current.chatOffsetSeconds = start
            video.chatUrl = url
        }
        persist(snapshotDownload(video, current))
    }

    suspend fun save(
        video: OfflineVideo,
        current: DownloadProgress,
        persist: suspend (OfflineVideo) -> Unit,
        force: Boolean = false,
    ) {
        synchronized(current) {
            val now = System.currentTimeMillis()
            if (!force && now - current.lastSaved < 5000L) return
            current.lastSaved = now
        }
        mutex.withLock { persist(snapshotDownload(video, current)) }
    }
}

internal fun DownloadProgress.commitChat(completed: Int, written: Long, offset: Int?) = synchronized(this) {
    chatProgress = completed
    chatBytes = written
    if (offset != null) chatOffsetSeconds = offset
}
