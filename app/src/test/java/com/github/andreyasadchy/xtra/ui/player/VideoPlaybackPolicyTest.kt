package com.github.andreyasadchy.xtra.ui.player

import androidx.media3.common.Player
import org.junit.Assert.assertFalse
import org.junit.Test

class VideoPlaybackPolicyTest {

    @Test
    fun pipKeepsVideoEnabled() {
        assertFalse(policy(isInPictureInPicture = true))
    }

    @Test
    fun pausedEndedOrIdlePlaybackDoesNotDisableVideo() {
        assertFalse(policy(playWhenReady = false))
        assertFalse(policy(playbackState = Player.STATE_ENDED))
        assertFalse(policy(playbackState = Player.STATE_IDLE))
        assertFalse(policy(hasMediaItem = false))
    }

    private fun policy(
        backgroundPlaybackEnabled: Boolean = true,
        isInPictureInPicture: Boolean = false,
        playWhenReady: Boolean = true,
        playbackState: Int = Player.STATE_READY,
        hasMediaItem: Boolean = true,
        audioOnly: Boolean = false,
        chatOnly: Boolean = false,
        videoAlreadySuppressed: Boolean = false,
    ) = shouldDisableVideoForBackground(
        backgroundPlaybackEnabled = backgroundPlaybackEnabled,
        isInPictureInPicture = isInPictureInPicture,
        playWhenReady = playWhenReady,
        playbackState = playbackState,
        hasMediaItem = hasMediaItem,
        audioOnly = audioOnly,
        chatOnly = chatOnly,
        videoAlreadySuppressed = videoAlreadySuppressed,
    )
}
