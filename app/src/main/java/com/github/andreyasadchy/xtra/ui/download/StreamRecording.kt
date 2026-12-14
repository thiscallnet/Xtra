package com.github.andreyasadchy.xtra.ui.download

import com.github.andreyasadchy.xtra.model.ui.DownloadProgress
import com.github.andreyasadchy.xtra.model.ui.OfflineVideo
import com.github.andreyasadchy.xtra.util.m3u8.Segment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

internal class PlaylistDiscontinuity : java.io.IOException("No common segment with the recorded playlist")

internal enum class RecordingOutcome { FINALIZED, TIMED_OUT, INTERRUPTED, STORAGE_FAILURE }

/** Each broadcast has its own files, append offsets and chat JSON state. */
internal class StreamRecording(initial: OfflineVideo) {
    var video = initial
        private set
    var progress = initial.recordingProgress()
        private set

    // A channel lookup may already describe the next broadcast. Only the
    // playlist itself can establish continuity with bytes we have written.
    fun segmentsToAppend(segments: List<Segment>): List<Segment> {
        val last = progress.lastSegmentUrl
        if (last.isNullOrBlank()) {
            if (progress.bytes > 0 || progress.chatBytes > 0) throw PlaylistDiscontinuity()
            return segments
        }
        val index = segments.indexOfLast { it.uri == last }
        if (index < 0) throw PlaylistDiscontinuity()
        return segments.subList(index + 1, segments.size)
    }

    val hasSavedChat: Boolean
        get() = !video.chatUrl.isNullOrBlank() && progress.chatBytes > 0

    // A resumed chat already has its header, even when no new segment is available yet.
    fun shouldStartChat(streamStartTime: String?) =
        video.downloadChat && (hasSavedChat || !streamStartTime.isNullOrBlank())

    fun finish(outcome: RecordingOutcome, waitForWifi: Boolean = false): OfflineVideo {
        // A failure creating the next row must not reopen an already finalized broadcast.
        if (video.status == OfflineVideo.STATUS_DOWNLOADED) return video
        video.status = when (outcome) {
            RecordingOutcome.FINALIZED -> OfflineVideo.STATUS_DOWNLOADED
            RecordingOutcome.TIMED_OUT -> OfflineVideo.STATUS_PENDING
            RecordingOutcome.STORAGE_FAILURE -> OfflineVideo.STATUS_FAILED
            RecordingOutcome.INTERRUPTED -> if (waitForWifi) OfflineVideo.STATUS_WAITING_FOR_WIFI else OfflineVideo.STATUS_PENDING
        }
        video.bytes = progress.bytes
        video.chatBytes = progress.chatBytes
        video.lastSegmentUrl = progress.lastSegmentUrl
        video.liveCommentsArrayStarted = progress.liveCommentsArrayStarted
        return video
    }

    fun advance(next: OfflineVideo) {
        video = next
        progress = next.recordingProgress()
    }

    private fun OfflineVideo.recordingProgress() = DownloadProgress(
        id = id,
        bytes = bytes,
        chatBytes = chatBytes,
        lastSegmentUrl = lastSegmentUrl,
        liveCommentsArrayStarted = liveCommentsArrayStarted,
    )
}

// A live socket can outlast the playlist. Stop it before the scope waits for
// children so the caller can finalize the file after the last writer exits.
internal suspend fun withRecordingChat(
    record: suspend CoroutineScope.(startChat: (suspend () -> Unit) -> Unit) -> Unit,
) = coroutineScope {
    var chat: Job? = null
    try {
        record { read ->
            check(chat == null)
            chat = launch { read() }
        }
    } finally {
        chat?.cancel()
    }
}
