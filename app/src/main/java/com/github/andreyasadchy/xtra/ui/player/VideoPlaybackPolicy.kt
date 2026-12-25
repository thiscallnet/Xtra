package com.github.andreyasadchy.xtra.ui.player

import androidx.media3.common.Player

internal enum class PipChat {
    UNAVAILABLE, HIDDEN, VISIBLE;

    fun toggled(): PipChat = when (this) {
        UNAVAILABLE -> UNAVAILABLE
        HIDDEN -> VISIBLE
        VISIBLE -> HIDDEN
    }
}

internal fun initialPipChat(
    videoType: String?,
    isPortrait: Boolean,
    isMaximized: Boolean,
    isChatOpen: Boolean,
    chatEnabled: Boolean,
): PipChat = when {
    videoType != PlaybackContract.STREAM && videoType != PlaybackContract.VIDEO -> PipChat.UNAVAILABLE
    !isPortrait || !isMaximized || !chatEnabled -> PipChat.UNAVAILABLE
    isChatOpen -> PipChat.VISIBLE
    else -> PipChat.HIDDEN
}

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
