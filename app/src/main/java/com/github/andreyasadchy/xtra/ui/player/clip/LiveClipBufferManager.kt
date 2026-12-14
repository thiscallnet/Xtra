package com.github.andreyasadchy.xtra.ui.player.clip

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import com.github.andreyasadchy.xtra.ui.player.clip.HlsClipSnapshotMapper.toClipSegmentRef

/**
 * Keeps a small rolling journal of complete HLS segment metadata.
 *
 * The manager never opens a URL and never writes a file. A generation is advanced whenever the
 * service starts a new live media source, which prevents concatenating stream replacements or VAFT
 * avoidance sources with the old timeline.
 */
@OptIn(UnstableApi::class)
class LiveClipBufferManager(
    retentionUs: Long = DEFAULT_RETENTION_US,
) {
    private val lock = Any()
    private val history = mutableListOf<ClipSegmentRef>()
    private val retainedSequences = hashSetOf<Long>()
    private var retainedDurationUs = 0L
    private var retentionUs = retentionUs.coerceAtLeast(MIN_CLIP_BUFFER_US)
    private var generation = 0L
    private var renditionId: String? = null

    /** Changes how far back the rolling segment journal keeps data. */
    fun setRetentionUs(value: Long) = synchronized(lock) {
        retentionUs = value.coerceAtLeast(MIN_CLIP_BUFFER_US)
        trimHistory()
    }

    fun startNewGeneration(): Long = synchronized(lock) {
        generation += 1L
        clearHistory()
        renditionId = null
        generation
    }

    fun reset() = synchronized(lock) {
        generation += 1L
        clearHistory()
        renditionId = null
    }

    fun currentGeneration(): Long = synchronized(lock) { generation }

    /** Captures all complete segments present in the latest parsed Media3 manifest. */
    fun capture(playlist: HlsMediaPlaylist, expectedGeneration: Long = currentGeneration()): Boolean {
        // The signed query string can change while the underlying rendition stays the same.
        // Treat only the playlist path as rendition identity; source changes still advance the
        // generation in PlaybackService.
        val currentRenditionId = playlist.baseUri
            .substringBefore('#')
            .substringBefore('?')
        synchronized(lock) {
            if (expectedGeneration != generation || playlist.segments.isEmpty()) {
                return false
            }
            if (renditionId != currentRenditionId) {
                clearHistory()
                renditionId = currentRenditionId
            }

            // Walk the older prefix backwards. Once a segment cannot fit alongside
            // the retained suffix, trimHistory would discard it and everything before it.
            var start = history.firstOrNull()?.let {
                (it.mediaSequence - playlist.mediaSequence).coerceIn(0L, playlist.segments.size.toLong()).toInt()
            } ?: 0
            var remainingUs = retentionUs - retainedDurationUs
            while (start > 0) {
                val durationUs = playlist.segments[start - 1].durationUs.coerceAtLeast(0L)
                if (durationUs > remainingUs) break
                remainingUs -= durationUs
                start--
            }
            var needsSort = false
            for (index in start until playlist.segments.size) {
                val segment = playlist.segments[index]
                val mediaSequence = playlist.mediaSequence + index
                if (mediaSequence in retainedSequences || segment.durationUs <= 0L) continue
                if (history.lastOrNull()?.mediaSequence?.let { it > mediaSequence } == true) {
                    needsSort = true
                }
                history.add(segment.toClipSegmentRef(playlist, generation, currentRenditionId, mediaSequence))
                retainedSequences.add(mediaSequence)
                retainedDurationUs += segment.durationUs
            }
            if (needsSort) history.sortBy { it.mediaSequence }
            trimHistory()
            return true
        }
    }

    /**
     * Freezes the newest contiguous run, walking backwards from the latest non-gap segment.
     * The returned range may be shorter than the requested window when the stream just started
     * or a source/rendition/discontinuity boundary was recently crossed.
     */
    fun snapshot(maxDurationUs: Long = DEFAULT_CLIP_DURATION_US): ClipSnapshot? = synchronized(lock) {
        val currentRenditionId = renditionId ?: return@synchronized null
        // A rendition or generation change clears history. Only snapshots escape the lock.
        val selected = selectContiguousLatest(history, maxDurationUs) ?: return@synchronized null
        ClipSnapshot(generation, currentRenditionId, selected.toList())
    }

    fun status(maxDurationUs: Long = DEFAULT_CLIP_DURATION_US): Status = synchronized(lock) {
        val readySegments = selectContiguousLatest(history, maxDurationUs).orEmpty()
        val readyDurationUs = readySegments.sumOf { it.durationUs }
        val drm = readySegments.any { it.drmInitDataPresent }
        Status(
            durationUs = readyDurationUs,
            segmentCount = readySegments.size,
            drmProtected = drm,
            available = readyDurationUs >= MIN_CLIP_BUFFER_US && !drm,
        )
    }

    data class Status(
        val durationUs: Long,
        val segmentCount: Int,
        val drmProtected: Boolean,
        val available: Boolean,
    )

    companion object {
        const val MIN_CLIP_DURATION_SECONDS = 10
        const val DEFAULT_CLIP_DURATION_SECONDS = 30
        const val MAX_CLIP_DURATION_SECONDS = 120
        const val MIN_CLIP_BUFFER_US = MIN_CLIP_DURATION_SECONDS * 1_000_000L
        const val DEFAULT_CLIP_DURATION_US = DEFAULT_CLIP_DURATION_SECONDS * 1_000_000L
        const val RETENTION_MARGIN_US = 15_000_000L
        const val DEFAULT_RETENTION_US = MAX_CLIP_DURATION_SECONDS * 1_000_000L + RETENTION_MARGIN_US

        /** Returns a view of the latest contiguous run. Copy before releasing the journal lock. */
        internal fun selectContiguousLatest(
            candidates: List<ClipSegmentRef>,
            maxDurationUs: Long,
        ): List<ClipSegmentRef>? {
            val latestIndex = candidates.indexOfLast { !it.hasGap }
            if (latestIndex < 0) return null
            val latest = candidates[latestIndex]
            var firstIndex = latestIndex
            var durationUs = latest.durationUs
            while (firstIndex > 0 && durationUs < maxDurationUs) {
                val segment = candidates[firstIndex - 1]
                if (segment.hasGap ||
                    segment.discontinuitySequence != latest.discontinuitySequence ||
                    segment.mediaSequence != candidates[firstIndex].mediaSequence - 1 ||
                    durationUs + segment.durationUs > maxDurationUs
                ) break
                firstIndex--
                durationUs += segment.durationUs
            }
            return candidates.subList(firstIndex, latestIndex + 1)
        }
    }

    private fun trimHistory() {
        var removedCount = 0
        while (retainedDurationUs > retentionUs && history.size - removedCount > 1) {
            val removed = history[removedCount++]
            retainedDurationUs -= removed.durationUs
            retainedSequences.remove(removed.mediaSequence)
        }
        if (removedCount > 0) history.subList(0, removedCount).clear()
    }

    private fun clearHistory() {
        history.clear()
        retainedSequences.clear()
        retainedDurationUs = 0L
    }
}
