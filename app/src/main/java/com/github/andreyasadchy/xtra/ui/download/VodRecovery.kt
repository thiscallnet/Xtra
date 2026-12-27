package com.github.andreyasadchy.xtra.ui.download

import com.github.andreyasadchy.xtra.model.ui.DownloadProgress
import com.github.andreyasadchy.xtra.model.ui.OfflineVideo
import com.github.andreyasadchy.xtra.util.VodAvailability
import com.github.andreyasadchy.xtra.util.vodAvailability
import com.github.andreyasadchy.xtra.util.m3u8.MediaPlaylist
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.security.MessageDigest

internal class VodSourceFailure(val reason: VodAvailability) : IOException("VOD source: $reason")

internal fun checkVodResponse(status: Int) {
    if (status == 200) return
    vodAvailability(status)?.let { throw VodSourceFailure(it) }
    throw IOException("VOD request failed with HTTP $status")
}

// Only accept a URI advertised by Usher for this VOD. CDN and signature can
// rotate, but a different path may represent a different encode or timeline.
internal fun refreshedRendition(original: String, master: String): String? {
    val path = original.toHttpUrlOrNull()?.encodedPath ?: return null
    return advertisedVodUrls(master).firstOrNull { it.toHttpUrlOrNull()?.encodedPath == path }
}

internal fun advertisedVodUrls(master: String): Sequence<String> = sequence {
    if (master.lineSequence().firstOrNull()?.trim() != "#EXTM3U") return@sequence
    var variant = false
    for (raw in master.lineSequence()) {
        val line = raw.trim()
        when {
            line.startsWith("#EXT-X-STREAM-INF:") -> variant = true
            line.isBlank() || line.startsWith('#') -> continue
            variant -> {
                variant = false
                val url = line.toHttpUrlOrNull() ?: continue
                if (url.isHttps && url.encodedPath.endsWith(".m3u8")) yield(line)
            }
        }
    }
}

internal suspend fun downloadWithVodRefresh(
    original: String,
    videoId: String?,
    loadMaster: suspend (String) -> String,
    download: suspend (String) -> Unit,
) {
    try {
        download(original)
    } catch (failure: VodSourceFailure) {
        if (videoId.isNullOrBlank()) throw failure
        val master = loadMaster(videoId)
        if (!master.trimStart().startsWith("#EXTM3U")) throw IOException("Invalid VOD master playlist")
        val fresh = refreshedRendition(original, master) ?: throw failure
        download(fresh)
    }
}

internal fun validateVodRange(video: OfflineVideo, count: Int, start: Long, duration: Long) {
    if (count == 0 || duration <= 0L || video.progress !in 0..count ||
        (video.duration != null && (video.duration != duration || video.maxProgress != count || video.sourceStartPosition != start))
    ) throw IOException("Empty or changed VOD range")
}

// Bind a checkpoint to the ordered range before opening any output. An old
// partial without a fingerprint cannot safely establish its original init or prefix.
internal fun verifyVodManifest(video: OfflineVideo, selected: MediaPlaylist, start: Long, duration: Long): Boolean {
    validateVodRange(video, selected.segments.size, start, duration)
    val digest = MessageDigest.getInstance("SHA-256")
    fun field(value: String) {
        val bytes = value.encodeToByteArray()
        digest.update("${bytes.size}:".encodeToByteArray())
        digest.update(bytes)
    }
    field(selected.initSegmentUri.orEmpty())
    for (segment in selected.segments) {
        field(segment.uri)
        field(segment.duration.toBits().toString())
        field(segment.programDateTime.orEmpty())
    }
    val hash = digest.digest().toHexString()
    if (video.vodManifestHash != null) {
        if (video.vodManifestHash != hash) throw IOException("VOD manifest changed")
        return false
    }
    if (!video.url.isNullOrBlank() || video.progress != 0 || video.bytes != 0L) {
        throw IOException("Cannot verify legacy VOD checkpoint")
    }
    video.vodManifestHash = hash
    video.duration = duration
    video.sourceStartPosition = start
    video.maxProgress = selected.segments.size
    return true
}

internal suspend fun prepareVodCheckpoint(
    video: OfflineVideo,
    progress: DownloadProgress,
    selected: MediaPlaylist,
    start: Long,
    duration: Long,
    persist: suspend (OfflineVideo) -> Unit,
) {
    val changed = synchronized(progress) {
        verifyVodManifest(video, selected, start, duration).also {
            progress.maxProgress = video.maxProgress
        }
    }
    if (changed) persist(video)
}

internal fun pausedDownload(video: OfflineVideo, current: DownloadProgress): OfflineVideo =
    snapshotDownload(video, current).apply { status = OfflineVideo.STATUS_PENDING }

internal fun snapshotDownload(video: OfflineVideo, current: DownloadProgress): OfflineVideo = synchronized(current) {
    video.apply {
        progress = current.progress
        maxProgress = current.maxProgress
        bytes = current.bytes
        chatProgress = current.chatProgress
        maxChatProgress = current.maxChatProgress
        chatBytes = current.chatBytes
        chatOffsetSeconds = current.chatOffsetSeconds
    }
}

internal fun DownloadProgress.commitSegment(written: Long) = synchronized(this) {
    bytes += written
    progress += 1
}
