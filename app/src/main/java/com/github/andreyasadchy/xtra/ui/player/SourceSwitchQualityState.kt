package com.github.andreyasadchy.xtra.ui.player

import com.github.andreyasadchy.xtra.model.VideoQuality
import java.util.Locale

private val videoCodecPrefixes = listOf(
    "avc1.", "hvc1.", "hev1.", "av01.", "vp09.", "vp08.", "dvh1.", "dvhe.",
)

private fun codecTokens(codecs: String): List<String> = codecs.split(',')
    .map { it.trim().lowercase(Locale.ROOT) }
    .filter(String::isNotEmpty)

private fun videoCodecTokens(codecs: String): List<String> = codecTokens(codecs)
    .filter { token -> videoCodecPrefixes.any(token::startsWith) }
    .map { token ->
        when (val family = token.substringBefore('.')) {
            "hvc1", "hev1" -> "hevc"
            else -> family
        }
    }

private fun codecIdentityMatches(identityCodecs: String?, candidateCodecs: String?): Boolean {
    if (identityCodecs.isNullOrBlank() || candidateCodecs.isNullOrBlank()) return true

    val identityTokens = codecTokens(identityCodecs)
    val candidateTokens = codecTokens(candidateCodecs)
    val identityVideo = videoCodecTokens(identityCodecs)
    val candidateVideo = videoCodecTokens(candidateCodecs)

    return when {
        identityVideo.isNotEmpty() && candidateVideo.isNotEmpty() -> identityVideo.any(candidateVideo::contains)
        identityVideo.isNotEmpty() || candidateVideo.isNotEmpty() -> false
        else -> identityTokens.any(candidateTokens::contains)
    }
}

internal data class SourceSwitchQualityIdentity(
    val name: String,
    val codecs: String?,
    val bitrate: Int?,
    val frameRate: Float? = null,
) {
    // Rendition URLs and bitrates can change when the stream is fetched again.
    fun toQuality(): VideoQuality = VideoQuality(name, codecs, bitrate, frameRate = frameRate)

    fun resolve(
        qualities: List<VideoQuality>?,
        fallback: (String) -> VideoQuality?,
    ): VideoQuality? = qualities?.firstOrNull { quality ->
        quality.name.equals(name, ignoreCase = true) &&
            (name.equals("Source", ignoreCase = true) ||
                (codecIdentityMatches(codecs, quality.codecs) &&
                    (bitrate == null || quality.bitrate == bitrate)))
    } ?: fallback(name)

    /** Automatic recovery must not replace a missing manual rendition with another quality. */
    fun resolveExact(qualities: List<VideoQuality>?): VideoQuality? = qualities
        ?.filter(::matchesExact)
        ?.maxWithOrNull(compareBy<VideoQuality> { it.codecs.equals(codecs, ignoreCase = true) }
            .thenBy { it.bitrate == bitrate })

    fun matchesExact(quality: VideoQuality): Boolean =
        quality.name.equals(name, ignoreCase = true) &&
            codecIdentityMatches(codecs, quality.codecs)
}

/**
 * Keeps a quality selection while a player source is being replaced.
 *
 * A reverse transition can begin after the first transition has already
 * cleared the live quality object. In that case a null capture must not erase
 * the selection that the reverse transition needs to restore.
 */
internal class SourceSwitchQualityState {
    private var pendingQuality: SourceSwitchQualityIdentity? = null

    fun peek(): SourceSwitchQualityIdentity? = pendingQuality

    fun capture(quality: VideoQuality?) {
        quality?.name?.let { name ->
            pendingQuality = SourceSwitchQualityIdentity(name, quality.codecs, quality.bitrate, quality.frameRate)
        }
    }

    fun consume(): SourceSwitchQualityIdentity? = pendingQuality.also { pendingQuality = null }

    fun clear() {
        pendingQuality = null
    }
}

/** Keeps the user's pre-VAFT quality intent while an alternate stream is active. */
internal class VaftQualityState {
    private var active = false
    private var preferredQuality: SourceSwitchQualityIdentity? = null
    private var expectedPrimaryReturnUri: String? = null

    val isActive: Boolean
        get() = active

    val isAwaitingPrimaryReturn: Boolean
        get() = active && expectedPrimaryReturnUri != null

    val identityForPrimaryReturn: SourceSwitchQualityIdentity?
        get() = preferredQuality

    fun begin(primaryQuality: VideoQuality?) {
        if (active) return
        active = true
        preferredQuality = primaryQuality?.toIdentity()
    }

    /** The quality dialog can explicitly select the already-active alternate rung. */
    fun rememberExplicitSelection(quality: VideoQuality?) {
        if (!active) return
        quality?.let { preferredQuality = it.toIdentity() }
    }

    fun expectPrimaryReturn(uri: String) {
        if (active) expectedPrimaryReturnUri = uri
    }

    // Only called after the service response matches the requested and current item + URI.
    // A refreshed primary can have a different signed URL from the handoff notification.
    fun matchesPrimaryReturn(uri: String?, confirmedPrimary: Boolean = false): Boolean =
        isAwaitingPrimaryReturn && uri != null && (expectedPrimaryReturnUri == uri || confirmedPrimary)

    fun clear() {
        active = false
        preferredQuality = null
        expectedPrimaryReturnUri = null
    }

    private fun VideoQuality.toIdentity(): SourceSwitchQualityIdentity? =
        name?.let { SourceSwitchQualityIdentity(it, codecs, bitrate, frameRate) }
}
