package com.github.andreyasadchy.xtra.ui.player

import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource

@OptIn(UnstableApi::class)
internal fun isFailedLiveRewindPrimaryManifest(
    error: PlaybackException,
    primaryUrl: String,
    player: Player?,
): Boolean {
    if (
        player?.currentMediaItem?.localConfiguration?.uri?.toString() == primaryUrl &&
        (
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ||
                error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED
            )
    ) return true

    val expected = primaryUrl.toUri()
    return generateSequence(error as Throwable?) { it.cause }
        .take(12)
        .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
        .any { cause ->
            (cause.responseCode == 403 || cause.responseCode == 404 || cause.responseCode == 410) &&
                cause.dataSpec.uri.host.equals(expected.host, ignoreCase = true) &&
                cause.dataSpec.uri.path == expected.path
        }
}
