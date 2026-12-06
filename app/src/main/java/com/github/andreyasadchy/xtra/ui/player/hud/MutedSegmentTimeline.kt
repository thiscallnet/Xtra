package com.github.andreyasadchy.xtra.ui.player.hud

import com.github.andreyasadchy.xtra.model.video.MutedSegment

internal data class MutedSegmentRange(
    val startMs: Long,
    val endMs: Long,
    private val timelineDurationMs: Long,
) {
    val centerFraction: Float
        get() = ((startMs + (endMs - startMs) / 2f) / timelineDurationMs)
            .takeIf(Float::isFinite)
            ?.coerceIn(0f, 1f)
            ?: 0f

    fun contains(positionMs: Long): Boolean = positionMs >= startMs && positionMs < endMs
}

internal fun normalizeMutedSegmentRanges(
    segments: List<MutedSegment>,
    timelineDurationMs: Long,
): List<MutedSegmentRange> {
    if (timelineDurationMs <= 0L) return emptyList()

    val sorted = segments.mapNotNull { segment ->
        if (segment.duration <= 0) return@mapNotNull null

        val rawStartMs = segment.offset.toLong() * 1_000L
        val rawEndMs = (segment.offset.toLong() + segment.duration.toLong()) * 1_000L
        val startMs = rawStartMs.coerceAtLeast(0L)
        val endMs = rawEndMs.coerceAtMost(timelineDurationMs)
        if (endMs <= startMs || startMs >= timelineDurationMs) {
            null
        } else {
            MutedSegmentRange(startMs, endMs, timelineDurationMs)
        }
    }.sortedBy(MutedSegmentRange::startMs)

    if (sorted.size < 2) return sorted

    val merged = ArrayList<MutedSegmentRange>(sorted.size)
    sorted.forEach { next ->
        val previous = merged.lastOrNull()
        if (previous != null && next.startMs <= previous.endMs) {
            merged[merged.lastIndex] = MutedSegmentRange(
                previous.startMs,
                maxOf(previous.endMs, next.endMs),
                timelineDurationMs,
            )
        } else {
            merged += next
        }
    }
    return merged
}

internal fun activeMutedSegmentRange(
    ranges: List<MutedSegmentRange>,
    positionMs: Long,
): MutedSegmentRange? = ranges.firstOrNull { it.contains(positionMs) }
