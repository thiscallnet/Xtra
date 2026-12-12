package com.github.andreyasadchy.xtra.ui.player

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveRewindTest {

    @Test
    fun rejectsPreviousStreamEvenWhenItsDurationLooksPlausible() {
        val start = 1_000_000L
        assertNull(
            selectCurrentRecordingVod(
                candidates = listOf(candidate("previous", start - 10 * 60 * 1000L, 900_000L)),
                streamStartMs = start,
                nowWallClockMs = start + 900_000L,
            ),
        )
    }

    @Test
    fun staleDiscoveryGenerationIsRejected() {
        assertTrue(isLiveRewindGenerationCurrent(4L, 4L))
        assertTrue(!isLiveRewindGenerationCurrent(3L, 4L))
    }

    @Test
    fun failedLiveTransitionRetainsTheOldVodState() {
        val vod = vod("old")
        val state = LiveRewindSourceState(
            mode = LivePlaybackMode.Rewound(vod.id),
            vod = vod,
            frozenEdgeMs = 42_000L,
        ).requestLive().liveTransitionFailed()

        assertEquals(LivePlaybackMode.Rewound(vod.id), state.mode)
        assertEquals(vod, state.vod)
        assertEquals(42_000L, state.frozenEdgeMs)
        assertEquals(LiveRewindSourceTransition.NONE, state.transition)
        assertTrue(state.canGoLive())
    }

    @Test
    fun failedSessionTransitionThenRetryCommitsThePendingSession() {
        val vod = vod("stream-a-vod")
        val sessionA = LiveRewindSession("stream-a", "created-a")
        val sessionB = LiveRewindSession("stream-b", "created-b")
        val rewoundA = LiveRewindSourceState(
            mode = LivePlaybackMode.Rewound(vod.id),
            vod = vod,
            committedSession = sessionA,
        )

        val pendingB = rewoundA.observeSession(sessionB)
        assertEquals(sessionA, pendingB.committedSession)
        assertEquals(sessionB, pendingB.pendingSession)
        assertEquals(vod, pendingB.vod)
        assertEquals(LivePlaybackMode.Rewound(vod.id), pendingB.mode)

        val failed = pendingB.requestLive().liveTransitionFailed()
        assertEquals(sessionA, failed.committedSession)
        assertEquals(sessionB, failed.pendingSession)
        assertEquals(vod, failed.vod)
        assertEquals(LivePlaybackMode.Rewound(vod.id), failed.mode)

        val succeeded = failed.completeLiveTransition()
        assertEquals(sessionB, succeeded.state.committedSession)
        assertNull(succeeded.state.pendingSession)
        assertNull(succeeded.state.vod)
        assertEquals(LivePlaybackMode.Live, succeeded.state.mode)
        assertTrue(succeeded.shouldDiscoverRecordingVod)

        val directRestart = rewoundA
            .observeNewSessionWhileRewound(sessionB, frozenEdgeMs = 123_000L)
            .requestLive()
            .liveTransitionFailed()
        assertEquals(sessionA, directRestart.committedSession)
        assertEquals(sessionB, directRestart.pendingSession)
        assertEquals(vod, directRestart.vod)
        assertEquals(LivePlaybackMode.Rewound(vod.id), directRestart.mode)
        assertEquals(123_000L, directRestart.frozenEdgeMs)
        assertEquals(123_000L, directRestart.streamEnded(180_000L).frozenEdgeMs)
    }

    @Test
    fun successfulLiveTransitionInvalidatesTheOldVodState() {
        val vod = vod("old")
        val state = LiveRewindSourceState(
            mode = LivePlaybackMode.Rewound(vod.id),
            vod = vod,
            frozenEdgeMs = 42_000L,
        ).requestLive().completeLive()

        assertEquals(LivePlaybackMode.Live, state.mode)
        assertNull(state.vod)
        assertNull(state.frozenEdgeMs)
    }

    @Test
    fun lateManifestFromThePreviousSourceCannotEnterTheNewLiveGeneration() {
        assertFalse(isCurrentLiveClipSource("live-clip-2", "vod-1"))
        assertTrue(isCurrentLiveClipSource("live-clip-2", "live-clip-2"))
        assertFalse(isCurrentLiveClipSource(null, "live-clip-2"))
    }

    @Test
    fun failedSourceRestoreStopsTheTransitionSafely() {
        var stopped = false

        val restored = restorePreviousLiveRewindSource(
            previousSource = "live-playlist",
            restore = { false },
            onRestoreFailure = { stopped = true },
        )

        assertFalse(restored)
        assertTrue(stopped)
    }

    @Test
    fun pausedLivePositionIsCapturedOnceAndClearedWhenPlaybackIsRequested() {
        assertEquals(
            600_000L,
            liveRewindPausedPositionMs(
                mode = LivePlaybackMode.Live,
                edgeMs = 600_000L,
                playbackRequested = false,
                existingPositionMs = null,
            ),
        )
        assertEquals(
            600_000L,
            liveRewindPausedPositionMs(
                mode = LivePlaybackMode.Live,
                edgeMs = 610_000L,
                playbackRequested = false,
                existingPositionMs = 600_000L,
            ),
        )
        assertNull(
            liveRewindPausedPositionMs(
                mode = LivePlaybackMode.Live,
                edgeMs = 610_000L,
                playbackRequested = true,
                existingPositionMs = 600_000L,
            ),
        )
        assertNull(
            liveRewindPausedPositionMs(
                mode = LivePlaybackMode.Rewound("vod"),
                edgeMs = 610_000L,
                playbackRequested = false,
                existingPositionMs = 600_000L,
            ),
        )
    }

    @Test
    fun resumingPausedLiveRequiresAOneShotLiveEdgeSeek() {
        assertTrue(
            shouldSeekToLiveAfterPausedLive(
                mode = LivePlaybackMode.Live,
                playbackRequested = true,
                pausedLivePositionMs = 600_000L,
            ),
        )
        assertFalse(
            shouldSeekToLiveAfterPausedLive(
                mode = LivePlaybackMode.Live,
                playbackRequested = false,
                pausedLivePositionMs = 600_000L,
            ),
        )
        assertFalse(
            shouldSeekToLiveAfterPausedLive(
                mode = LivePlaybackMode.Live,
                playbackRequested = true,
                pausedLivePositionMs = null,
            ),
        )
        assertFalse(
            shouldSeekToLiveAfterPausedLive(
                mode = LivePlaybackMode.Rewound("vod"),
                playbackRequested = true,
                pausedLivePositionMs = 600_000L,
            ),
        )
    }

    @Test
    fun onlyMediaNotificationControllerGetsSeekCommandConnectionAllowance() {
        assertEquals(
            setOf(Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_NEXT),
            mediaNotificationControllerSeekCommandAdditions(isMediaNotificationController = true),
        )
        assertTrue(mediaNotificationControllerSeekCommandAdditions(isMediaNotificationController = false).isEmpty())
    }

    @Test
    fun liveTapSeekClampsAtBothEndsAndCanChangeDirection() {
        val accumulator = LiveTapSeekAccumulator()

        assertEquals(LiveTapSeekTarget(0L, false, -5_000L), accumulator.addTap(5_000L, 20_000L, LiveTapSeekDirection.BACKWARD))
        assertEquals(LiveTapSeekTarget(10_000L, false, 5_000L), accumulator.addTap(5_000L, 20_000L, LiveTapSeekDirection.FORWARD))
        assertEquals(LiveTapSeekTarget(20_000L, true, 15_000L), accumulator.addTap(15_000L, 20_000L, LiveTapSeekDirection.FORWARD))
        assertEquals(LiveTapSeekTarget(20_000L, true, 15_000L), accumulator.takePendingTarget())
    }

    @Test
    fun changedStreamIdOrCreatedAtStartsANewSession() {
        assertTrue(hasLiveStreamSessionChanged("old", "created", "new", "created"))
        assertTrue(hasLiveStreamSessionChanged("same", "old", "same", "new"))
        assertFalse(hasLiveStreamSessionChanged("same", "created", "same", "created"))
    }

    private fun candidate(id: String, createdAtMs: Long, durationMs: Long) =
        LiveRewindVodCandidate(id, createdAtMs, durationMs, createdAtMs.toString(), null)

    private fun vod(id: String) = LiveRewindVod(
        id = id,
        reportedDurationMs = 60_000L,
        sampledAtElapsedRealtimeMs = 1_000L,
        createdAt = "created",
        animatedPreviewUrl = null,
    )
}
