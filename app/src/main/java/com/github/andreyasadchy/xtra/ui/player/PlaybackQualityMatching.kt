package com.github.andreyasadchy.xtra.ui.player

import androidx.annotation.OptIn
import androidx.media3.common.C as Media3C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.github.andreyasadchy.xtra.model.VideoQuality

internal fun sameLogicalVideoQuality(left: VideoQuality, right: VideoQuality): Boolean {
    if (!left.name.equals(right.name, ignoreCase = true)) return false
    if (left.bitrate != null && right.bitrate != null && left.bitrate != right.bitrate) return false
    val leftCodecs = left.codecs?.takeIf(String::isNotBlank) ?: return true
    val rightCodecs = right.codecs?.takeIf(String::isNotBlank) ?: return true
    return leftCodecs.split(',').map(String::trim).any { wanted ->
        rightCodecs.split(',').map(String::trim).any { it.equals(wanted, ignoreCase = true) }
    }
}

@OptIn(UnstableApi::class)
internal fun hasUnambiguousSelectedMasterQuality(
    requested: VideoQuality,
    currentPlayer: Player,
    qualities: List<VideoQuality>?,
): Boolean {
    val requestedName = requested.name?.takeIf(String::isNotBlank) ?: return false
    val qualityCatalog = qualities?.filter { !it.url.isNullOrBlank() } ?: return false
    val matchingCatalogEntries = qualityCatalog.filter { candidate ->
        candidate.name.equals(requestedName, ignoreCase = true) &&
            videoCodecFamiliesCompatible(requested.codecs, candidate.codecs) &&
            frameRatesAgree(requested.frameRate, candidate.frameRate)
    }
    val selectedFormats = currentPlayer.currentTracks.groups.asSequence()
        .filter { it.type == Media3C.TRACK_TYPE_VIDEO }
        .flatMap { group ->
            (0 until group.length).asSequence()
                .filter(group::isTrackSelected)
                .map { index -> group.getTrackFormat(index) }
        }
        .toList()
    if (selectedFormats.size != 1) return false

    val selectedFormat = selectedFormats.single()
    val expectedHeight = requestedName.substringBefore('p', "").toIntOrNull()
    val selectedFrameRate = selectedFormat.frameRate.takeIf { it > 0f }
    val requestedBitrate = requested.bitrate?.takeIf { it > 0 }
    val selectedBitrate = selectedFormat.bitrate.takeIf { it > 0 }
    val selectedBitrateExceedsRequest = requestedBitrate != null && selectedBitrate != null &&
        selectedBitrate > requestedBitrate
    if (!selectedFormat.label.equals(requestedName, ignoreCase = true) ||
        (expectedHeight != null && selectedFormat.height != expectedHeight) ||
        !videoCodecFamiliesCompatible(requested.codecs, selectedFormat.codecs) ||
        !frameRatesAgree(requested.frameRate, selectedFrameRate) ||
        selectedBitrateExceedsRequest
    ) return false

    val identifiedCatalogEntry = when (matchingCatalogEntries.size) {
        1 -> matchingCatalogEntries.single()
        else -> matchingCatalogEntries.filter { candidate ->
            candidate.bitrate != null && selectedFormat.bitrate > 0 &&
                candidate.bitrate == selectedFormat.bitrate
        }.singleOrNull()
    } ?: return false
    return identifiedCatalogEntry.url == requested.url
}

private fun frameRatesAgree(first: Float?, second: Float?): Boolean =
    first == null || second == null || kotlin.math.abs(first - second) < 1f

private fun videoCodecFamiliesCompatible(first: String?, second: String?): Boolean {
    if (first.isNullOrBlank() || second.isNullOrBlank()) return true
    fun families(codecs: String): Set<String> = codecs.split(',')
        .map(String::trim)
        .mapNotNull { codec ->
            when {
                codec.startsWith("avc1", ignoreCase = true) || codec.startsWith("avc3", ignoreCase = true) ->
                    codec.take(4).lowercase()
                codec.startsWith("hvc1", ignoreCase = true) || codec.startsWith("hev1", ignoreCase = true) ->
                    codec.take(4).lowercase()
                codec.startsWith("av01", ignoreCase = true) -> codec.take(4).lowercase()
                codec.startsWith("vp08", ignoreCase = true) || codec.startsWith("vp09", ignoreCase = true) ->
                    codec.take(4).lowercase()
                else -> null
            }
        }
        .toSet()
    val firstFamilies = families(first)
    val secondFamilies = families(second)
    return firstFamilies.isEmpty() || secondFamilies.isEmpty() || firstFamilies.any(secondFamilies::contains)
}
