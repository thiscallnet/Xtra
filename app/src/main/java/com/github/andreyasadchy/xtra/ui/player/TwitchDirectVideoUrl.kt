package com.github.andreyasadchy.xtra.ui.player

import com.github.andreyasadchy.xtra.model.VideoQuality
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.m3u8.MediaPlaylist
import kotlin.math.roundToLong

internal data class TwitchDirectVideoUrl(
    val template: String,
    val rendition: String,
    val querySuffix: String,
) {
    val canonicalContentUrl: String
        get() = "$template/chunked/index-dvr.m3u8$querySuffix"

    val qualityName: String
        get() = when (rendition) {
            "chunked" -> PlaybackContract.SOURCE_QUALITY
            "audio_only" -> PlaybackContract.AUDIO_ONLY_QUALITY
            else -> rendition
        }
}

private val plainResolutionQualityName = Regex("^(\\d+)p$", RegexOption.IGNORE_CASE)

internal fun resolveTwitchDirectRendition(name: String?, frameRate: Float? = null): String? {
    val qualityName = name?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    when {
        qualityName.equals(PlaybackContract.AUTO_QUALITY, ignoreCase = true) ||
            qualityName.equals(PlaybackContract.SOURCE_QUALITY, ignoreCase = true) -> return "chunked"
        qualityName.equals(PlaybackContract.AUDIO_ONLY_QUALITY, ignoreCase = true) -> return "audio_only"
    }
    TwitchApiHelper.defaultQualityList.firstOrNull { it.equals(qualityName, ignoreCase = true) }
        ?.let { return it }

    val resolution = plainResolutionQualityName.matchEntire(qualityName)?.groupValues?.getOrNull(1) ?: return null
    val frameRateSuffix = when {
        frameRate != null && frameRate in 29f..31f -> "30"
        frameRate != null && frameRate in 59f..61f -> "60"
        else -> return null
    }
    return "${resolution}p$frameRateSuffix"
        .takeIf { it in TwitchApiHelper.defaultQualityList }
}

internal fun parseTwitchDirectVideoUrl(url: String): TwitchDirectVideoUrl? {
    val suffix = "/index-dvr.m3u8"
    val queryStart = listOf(url.indexOf('?'), url.indexOf('#'))
        .filter { it >= 0 }
        .minOrNull() ?: url.length
    val manifestStart = url.lastIndexOf(suffix, queryStart - 1)
    if (manifestStart < 0) return null

    val renditionStart = url.lastIndexOf('/', manifestStart - 1)
    if (renditionStart < 0) return null
    val rendition = url.substring(renditionStart + 1, manifestStart)
    if (rendition !in TwitchApiHelper.defaultQualityList) return null

    return TwitchDirectVideoUrl(
        template = url.substring(0, renditionStart),
        rendition = rendition,
        querySuffix = url.substring(queryStart),
    )
}

internal fun canonicalizeTwitchDirectVideoUrl(url: String): String =
    parseTwitchDirectVideoUrl(url)?.canonicalContentUrl ?: url

// Some archive requests return a moving IVS window of three ten-second segments.
// A growing recording with its full history is still a usable VOD.
internal fun isShortArchiveWindow(
    windowMs: Long,
    durationSeconds: Int,
    videoType: String?,
    restrictedBitrates: List<String>?,
): Boolean =
    (videoType == null || videoType.equals("archive", ignoreCase = true)) &&
    restrictedBitrates.isNullOrEmpty() &&
    windowMs in 1L..60_000L && durationSeconds * 1000L > windowMs * 2

internal fun archiveRenditions(preview: String?, catalog: List<VideoQuality>): List<VideoQuality> {
    if (preview == null || !preview.contains("/storyboards/")) return emptyList()
    val options = playerQualityOptions(catalog).filter { !it.url.isNullOrBlank() }
    val source = options.firstOrNull { it.name != PlaybackContract.AUDIO_ONLY_QUALITY } ?: return emptyList()
    val urls = TwitchApiHelper.getVideoUrlsFromPreview(preview, "archive", TwitchApiHelper.defaultQualityList)
    return options.mapNotNull { quality ->
        val rendition = if (quality === source) "source" else resolveTwitchDirectRendition(quality.name, quality.frameRate)
        val url = urls[rendition] ?: return@mapNotNull null
        VideoQuality(quality.name, quality.codecs, quality.bitrate, url, quality.frameRate)
    }.distinctBy { it.url }
}

// A sliding playlist and the full recording share an ID but have different timelines.
internal fun vodStartPosition(requestedMs: Long, currentMs: Long, sameItem: Boolean, recoveringArchive: Boolean): Long =
    if (sameItem && !recoveringArchive) currentMs else requestedMs

// The player seeks relative to the first segment. A moving slice cannot use
// recording timestamps directly, even when its local duration is long enough.
// Check the original tags before PlaylistUtils discards the timeline metadata.
internal fun retainsArchiveOrigin(text: String): Boolean = text.lineSequence().all { raw ->
    val line = raw.trim()
    when (line.substringBefore(':')) {
        "#EXT-X-MEDIA-SEQUENCE" -> line.substringAfter(':').trim().toLongOrNull() == 0L
        "#EXT-X-IVS-CONTENT-OFFSET" -> line.substringAfter(':').trim().toDoubleOrNull() == 0.0
        "#EXT-X-SKIP" -> false
        else -> true
    }
}

internal fun MediaPlaylist.archiveDurationMs(): Long =
    (segments.sumOf { it.duration.toDouble() } * 1000).roundToLong()

// Growing archives can have useful history without an end tag.
internal fun coversArchivePosition(durationMs: Long, windowMs: Long, positionMs: Long): Boolean =
    durationMs > windowMs && durationMs > positionMs.coerceAtLeast(0)

// Only used when audio recovered but every attempted video failed. Do not
// expose these URLs to the picker until a fresh video probe succeeds.
internal data class AudioArchiveRecovery(
    val audioUrl: String?,
    val archive: List<VideoQuality>,
    val windowMs: Long,
)

// The inferred ladder is not a playable catalog. Only publish checked URLs.
internal class ArchiveCandidates(private val archive: List<VideoQuality>) {
    private val results = mutableMapOf<String, Boolean>()

    fun available(): List<VideoQuality> = buildList {
        addAll(archive.filter { results[it.url] == true })
        // A URL-less action disables video on the current source, even while
        // the optional remote audio rendition is still being checked.
        if (none { it.name == PlaybackContract.AUDIO_ONLY_QUALITY }) {
            add(VideoQuality(PlaybackContract.AUDIO_ONLY_QUALITY))
        }
    }

    private suspend fun check(quality: VideoQuality, playable: suspend (String) -> Boolean): Boolean {
        val url = quality.url ?: return false
        return playable(url).also { results[url] = it }
    }

    suspend fun verify(preferred: VideoQuality?, playable: suspend (String) -> Boolean): VideoQuality? {
        // A verified video also supports local audio-only mode and gives
        // returning listeners a working video source. Never fall back to audio
        // for a viewer who requested video.
        val videos = archive.filterNot { it.name == PlaybackContract.AUDIO_ONLY_QUALITY }
        val preferredVideo = resolvePlaybackQuality(videos, preferred)
        val ordered = (listOfNotNull(preferredVideo) + videos).distinctBy { it.url }
        ordered.take(4).firstOrNull { check(it, playable) }?.let { return it }
        if (preferred?.name != PlaybackContract.AUDIO_ONLY_QUALITY) return null
        val audio = archive.firstOrNull { it.name == PlaybackContract.AUDIO_ONLY_QUALITY } ?: return null
        return audio.takeIf { check(it, playable) }
    }

    suspend fun verifyRemaining(playable: suspend (String) -> Boolean, publish: (List<VideoQuality>) -> Unit) {
        for (quality in archive) {
            if (quality.url !in results && check(quality, playable)) publish(available())
        }
    }
}
