package com.github.andreyasadchy.xtra.ui.player

import androidx.media3.common.Player
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Test

class VideoPlaybackPolicyTest {

    @Test
    fun liveAndReplayStartWithNormalChatVisibilityAndCanToggleBothWays() {
        for (type in listOf(PlaybackContract.VIDEO, PlaybackContract.STREAM)) {
            val open = initialPipChat(type, isPortrait = true, isMaximized = true, isChatOpen = true, chatEnabled = true)
            val closed = initialPipChat(type, isPortrait = true, isMaximized = true, isChatOpen = false, chatEnabled = true)
            assertEquals(PipChat.VISIBLE, open)
            assertEquals(PipChat.HIDDEN, closed)
            assertEquals(closed, open.toggled())
            assertEquals(open, closed.toggled())
        }
    }

    @Test
    fun unsupportedContextsHaveNoToggle() {
        for (type in listOf(PlaybackContract.CLIP, PlaybackContract.OFFLINE_VIDEO, null)) {
            assertEquals(PipChat.UNAVAILABLE, initialPipChat(type, true, true, true, true))
        }
        for (type in listOf(PlaybackContract.VIDEO, PlaybackContract.STREAM)) {
            assertEquals(PipChat.UNAVAILABLE, initialPipChat(type, false, true, true, true))
            assertEquals(PipChat.UNAVAILABLE, initialPipChat(type, true, false, true, true))
            assertEquals(PipChat.UNAVAILABLE, initialPipChat(type, true, true, true, false))
        }
        assertEquals(PipChat.UNAVAILABLE, PipChat.UNAVAILABLE.toggled())
    }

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
