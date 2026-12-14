package com.github.andreyasadchy.xtra.ui.download

import com.github.andreyasadchy.xtra.model.ui.OfflineVideo
import com.github.andreyasadchy.xtra.util.m3u8.Segment
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class StreamRecordingTest {
    private fun playlist(vararg urls: String) = urls.map { Segment(it, 2f, null, null) }

    @Test fun retryAppendsOnlySegmentsAfterTheLastWrittenOne() {
        val recording = StreamRecording(OfflineVideo(bytes = 900, chatBytes = 70, lastSegmentUrl = "a2"))
        assertEquals(playlist("a3"), recording.segmentsToAppend(playlist("a1", "a2", "a3")))
        assertTrue(recording.segmentsToAppend(playlist("a1", "a2")).isEmpty())
        assertEquals(900L, recording.progress.bytes)
        assertEquals(70L, recording.progress.chatBytes)
    }

    @Test fun retryAtLiveEdgeResumesOnlyAnExistingChatWithoutANewTimestamp() {
        val video = OfflineVideo(downloadChat = true, chatUrl = "chat.json", chatBytes = 70, lastSegmentUrl = "a2")
        val recording = StreamRecording(video)
        val pending = recording.segmentsToAppend(playlist("a1", "a2"))
        assertTrue(recording.shouldStartChat(pending.firstOrNull()?.programDateTime))
        recording.progress.chatBytes = 0
        assertFalse(recording.shouldStartChat(null))
        assertTrue(recording.shouldStartChat("2026-12-14T12:00:00Z"))
        assertFalse(StreamRecording(OfflineVideo()).shouldStartChat("2026-12-14T12:00:00Z"))
    }

    @Test fun playlistAWithChannelMetadataBDoesNotAuthorizeAppendingPlaylistB() {
        val first = OfflineVideo()
        val recording = StreamRecording(first)
        val fetched = playlist("a1", "a2")
        first.uploadDate = 2000L // Channel lookup has already switched to broadcast B.
        val accepted = recording.segmentsToAppend(fetched)
        recording.progress.lastSegmentUrl = accepted.last().uri
        recording.progress.bytes = 900
        recording.progress.chatBytes = 70
        recording.finish(RecordingOutcome.INTERRUPTED)

        val restarted = StreamRecording(first)
        val next = playlist("b1", "b2")
        assertThrows(PlaylistDiscontinuity::class.java) { restarted.segmentsToAppend(next) }
        assertEquals(900L, first.bytes)
        assertEquals(70L, first.chatBytes)
        assertEquals("a2", first.lastSegmentUrl)
        restarted.advance(OfflineVideo(uploadDate = 2000L))
        assertEquals(next, restarted.segmentsToAppend(next))
        assertEquals(0L, restarted.progress.bytes)
    }

    @Test fun partialFilesWithoutASegmentCheckpointCannotBeAppended() {
        for (row in listOf(OfflineVideo(bytes = 12), OfflineVideo(chatBytes = 20))) {
            assertThrows(PlaylistDiscontinuity::class.java) {
                StreamRecording(row).segmentsToAppend(playlist("b1"))
            }
        }
    }

    @Test fun rolloverUsesTheNewFilesProgressAndLeavesTheOldOneAlone() {
        val first = OfflineVideo(bytes = 900, chatBytes = 70, lastSegmentUrl = "old", liveCommentsArrayStarted = true)
            .apply { id = 15 }
        val recording = StreamRecording(first)
        val old = recording.progress
        val next = OfflineVideo().apply { id = 16 }
        recording.advance(next)
        assertSame(next, recording.video)
        assertEquals(16, recording.progress.id)
        assertEquals(0L, recording.progress.bytes)
        assertEquals(0L, recording.progress.chatBytes)
        assertNull(recording.progress.lastSegmentUrl)
        assertFalse(recording.progress.liveCommentsArrayStarted)
        assertEquals(900L, old.bytes)
        assertEquals(70L, old.chatBytes)
        assertEquals("old", old.lastSegmentUrl)
        assertTrue(old.liveCommentsArrayStarted)
    }

    @Test fun timeoutAfterRolloverLeavesOnlyTheFirstBroadcastCompleted() {
        val first = OfflineVideo(bytes = 900, status = OfflineVideo.STATUS_DOWNLOADING)
        val recording = StreamRecording(first)
        recording.finish(RecordingOutcome.FINALIZED)
        val waiting = OfflineVideo(status = OfflineVideo.STATUS_WAITING_FOR_STREAM)
        recording.advance(waiting)
        assertSame(waiting, recording.finish(RecordingOutcome.TIMED_OUT))
        assertEquals(OfflineVideo.STATUS_PENDING, waiting.status)
        assertEquals(0L, waiting.bytes)
        assertEquals(OfflineVideo.STATUS_DOWNLOADED, first.status)
        assertEquals(900L, first.bytes)
    }

    @Test fun timeoutAfterPlaylistFailureKeepsThePartialFileResumable() {
        val recording = StreamRecording(OfflineVideo(status = OfflineVideo.STATUS_WAITING_FOR_STREAM))
        recording.progress.apply {
            bytes = 1234
            chatBytes = 56
            lastSegmentUrl = "last"
            liveCommentsArrayStarted = true
        }
        val partial = recording.finish(RecordingOutcome.TIMED_OUT)
        assertEquals(OfflineVideo.STATUS_PENDING, partial.status)
        assertEquals(1234L, partial.bytes)
        assertEquals(56L, partial.chatBytes)
        assertEquals("last", partial.lastSegmentUrl)
        assertTrue(partial.liveCommentsArrayStarted)
    }

    @Test fun openChatStopsBeforeFinalizingOnEndAndFailure() = runTest {
        for (fail in listOf(false, true)) {
            val connected = CompletableDeferred<Unit>()
            var closed = false
            val failure = IllegalStateException("playlist failed")
            val result = runCatching {
                withTimeout(1_000) {
                    withRecordingChat { startChat ->
                        startChat {
                            try {
                                connected.complete(Unit)
                                awaitCancellation()
                            } finally {
                                closed = true
                            }
                        }
                        connected.await()
                        if (fail) throw failure
                    }
                }
            }
            if (fail) {
                val error = result.exceptionOrNull()
                assertTrue(error is IllegalStateException)
                assertEquals(failure.message, error?.message)
            } else {
                result.getOrThrow()
            }
            assertTrue(closed)
        }
    }
}
