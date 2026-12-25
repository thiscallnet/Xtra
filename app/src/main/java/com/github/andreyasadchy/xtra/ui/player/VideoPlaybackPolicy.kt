package com.github.andreyasadchy.xtra.ui.player

import androidx.media3.common.Player

/** Only carry chat into PiP when it was open under the full-size player. */
internal fun shouldIncludePipChat(
    videoType: String?,
    isPortrait: Boolean,
    isMaximized: Boolean,
    isChatOpen: Boolean,
): Boolean = (videoType == PlaybackContract.STREAM || videoType == PlaybackContract.VIDEO) &&
    isPortrait && isMaximized && isChatOpen

internal fun shouldApplyBackgroundPlaybackTransition(
    isInPictureInPicture: Boolean,
): Boolean = !isInPictureInPicture

internal fun shouldDisableVideoForBackground(
    backgroundPlaybackEnabled: Boolean,
    isInPictureInPicture: Boolean,
    playWhenReady: Boolean,
    playbackState: Int,
    hasMediaItem: Boolean,
    audioOnly: Boolean,
    chatOnly: Boolean,
    videoAlreadySuppressed: Boolean,
): Boolean {
    return backgroundPlaybackEnabled &&
        !isInPictureInPicture &&
        playWhenReady &&
        playbackState != Player.STATE_IDLE &&
        playbackState != Player.STATE_ENDED &&
        hasMediaItem &&
        !audioOnly &&
        !chatOnly &&
        !videoAlreadySuppressed
}
