package com.github.andreyasadchy.xtra.player.hls

import androidx.media3.common.ParserException
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsField
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsFieldKey as Key
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsSanitizer
import com.github.andreyasadchy.xtra.util.m3u8.TwitchVaftDetector
import com.github.andreyasadchy.xtra.util.m3u8.VaftBoundaryObservation
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

internal fun VaftBoundaryObservation.overlapsSegment(startUs: Long, durationUs: Long): Boolean =
    epochStartTimeUs != null && startUs + durationUs > epochStartTimeUs &&
        (epochEndTimeUs == null || startUs < epochEndTimeUs)

internal fun primaryPlaylistState(blocked: List<Boolean>, parts: Int): String = when {
    blocked.isEmpty() -> if (parts > 0) "parts_only" else "empty"
    blocked.all { it } -> "all_blocked"
    blocked.last() -> "blocked_tail"
    blocked.any { it } -> "blocked_before_tail"
    else -> "unmarked"
}

@androidx.media3.common.util.UnstableApi
internal fun primaryPlaylistFields(
    playlist: HlsMediaPlaylist,
    blocked: List<Boolean>,
    ranges: List<VaftBoundaryObservation>,
): List<DiagnosticsField> = buildList {
    val blockedCount = blocked.count { it }
    add(DiagnosticsField(Key.SEGMENT_COUNT, playlist.segments.size.toString()))
    add(DiagnosticsField(Key.TRAILING_PART_COUNT, playlist.trailingParts.size.toString()))
    add(DiagnosticsField(Key.MEDIA_SEQUENCE, playlist.mediaSequence.toString()))
    add(DiagnosticsField(Key.BLOCKED_SEGMENT_COUNT, blockedCount.toString()))
    add(DiagnosticsField(Key.CLEAN_SEGMENT_COUNT, (blocked.size - blockedCount).toString()))
    add(DiagnosticsField(Key.TAIL_BLOCKED, (blocked.lastOrNull() == true).toString()))
    add(DiagnosticsField(Key.PRIMARY_PLAYLIST, primaryPlaylistState(blocked, playlist.trailingParts.size)))
    add(DiagnosticsField(Key.HAS_PROGRAM_DATE_TIME, playlist.hasProgramDateTime.toString()))
    add(DiagnosticsField(Key.HAS_END_TAG, playlist.hasEndTag.toString()))
    add(DiagnosticsField(Key.PLAYLIST_DURATION_MS, (playlist.durationUs / 1000).toString()))
    val tail = playlist.segments.lastOrNull() ?: return@buildList
    add(DiagnosticsField(Key.TAIL_TITLE, TwitchVaftDetector.titleEvidence(tail.title)))
    add(DiagnosticsField(Key.TAIL_GAP, tail.hasGapTag.toString()))
    add(DiagnosticsField(Key.TAIL_BLOCKED_RUN, (blocked.size - 1 - blocked.indexOfLast { !it }).toString()))
    val start = playlist.startTimeUs + tail.relativeStartTimeUs
    val matches = ranges.filter { playlist.hasProgramDateTime && it.overlapsSegment(start, tail.durationUs) }
    val signals = matches.flatMap { it.matchSignals.orEmpty().split('+') }.distinct().sorted()
    val range = when {
        ranges.isEmpty() -> "none"
        !playlist.hasProgramDateTime -> "no_program_time"
        matches.isEmpty() -> "outside_tail"
        else -> signals.joinToString("_")
    }
    add(DiagnosticsField(Key.TAIL_RANGE, range))
    if (matches.isNotEmpty()) {
        // -1 means the range has no known end. Relative time only.
        val remaining = if (matches.any { it.epochEndTimeUs == null }) -1L
            else (matches.maxOf { it.epochEndTimeUs!! } - start) / 1000
        add(DiagnosticsField(Key.TAIL_RANGE_REMAINING_MS, remaining.toString()))
    }
}

@androidx.media3.common.util.UnstableApi
internal fun probeFailure(error: Exception): String {
    for (cause in generateSequence<Throwable>(error) { it.cause }.take(8)) {
        when (cause) {
            is HttpDataSource.InvalidResponseCodeException -> return "http_${cause.responseCode}"
            is ParserException -> return "parse"
            is UnknownHostException -> return "dns"
            is SocketTimeoutException -> return "timeout"
            is ConnectException -> return "connect"
            is SSLException -> return "tls"
        }
    }
    return if (error is IOException) "io" else "other"
}

/** One bounded summary per search, even when many parallel variants fail. */
internal class ProbeCounts {
    private val counts = mutableMapOf<String, Int>()

    @Synchronized
    fun count(label: String) {
        counts[label] = (counts[label] ?: 0) + 1
    }

    @Synchronized
    fun field(key: Key): DiagnosticsField? {
        if (counts.isEmpty()) return null
        val summary = counts.entries.sortedByDescending { it.value }.joinToString(",") { "${it.key}:${it.value}" }
        val limit = DiagnosticsSanitizer.MAX_FIELD_LENGTH
        return DiagnosticsField(key, if (summary.length <= limit) summary else summary.take(limit).substringBeforeLast(','))
    }
}
