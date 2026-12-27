package com.github.andreyasadchy.xtra.ui.player

import androidx.media3.common.C

/** Playback-thread counters. Read-ahead measures samples read, not decoded frames or network buffer. */
internal class VideoPacing(private val publish: (Window) -> Unit) {
    data class Window(
        val lastCallUs: Long,
        val calls: Int,
        val maxGapUs: Long,
        val maxRenderUs: Long,
        val leadSamples: Int,
        val minReadAheadUs: Long?,
        val behindCalls: Int,
    )

    private var startUs = 0L
    private var previousUs = -1L
    private var calls = 0
    private var maxGapUs = 0L
    private var maxRenderUs = 0L
    private var leadSamples = 0
    private var minReadAheadUs = Long.MAX_VALUE
    private var behindCalls = 0

    fun record(beginUs: Long, endUs: Long, positionUs: Long, readingPositionUs: Long) {
        if (calls == 0) startUs = beginUs
        if (previousUs >= 0L) maxGapUs = maxOf(maxGapUs, beginUs - previousUs)
        previousUs = beginUs
        calls++
        maxRenderUs = maxOf(maxRenderUs, endUs - beginUs)
        if (readingPositionUs != C.TIME_END_OF_SOURCE) {
            val aheadUs = readingPositionUs - positionUs
            leadSamples++
            minReadAheadUs = minOf(minReadAheadUs, aheadUs)
            if (aheadUs < 0L) behindCalls++
        }
        if (endUs - startUs >= 2_000_000L) flush()
    }

    fun finish() {
        if (calls > 0) flush()
        previousUs = -1L
    }

    private fun flush() {
        publish(
            Window(
                previousUs, calls, maxGapUs, maxRenderUs, leadSamples,
                minReadAheadUs.takeIf { leadSamples > 0 }, behindCalls,
            ),
        )
        calls = 0
        maxGapUs = 0
        maxRenderUs = 0
        leadSamples = 0
        minReadAheadUs = Long.MAX_VALUE
        behindCalls = 0
    }
}
