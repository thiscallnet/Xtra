package com.github.andreyasadchy.xtra.ui.download

import com.github.andreyasadchy.xtra.model.ui.OfflineVideo
import com.github.andreyasadchy.xtra.util.VodAvailability
import com.github.andreyasadchy.xtra.util.vodAvailability
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException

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
