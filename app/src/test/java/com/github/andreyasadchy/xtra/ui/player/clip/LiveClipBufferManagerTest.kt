package com.github.andreyasadchy.xtra.ui.player.clip

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveClipBufferManagerTest {
    @Test
    fun resetAdvancesGenerationSoOldSnapshotsCannotBeReused() {
        val manager = LiveClipBufferManager()
        val firstGeneration = manager.startNewGeneration()

        manager.reset()

        assertEquals(firstGeneration + 1L, manager.currentGeneration())
        assertNull(manager.snapshot())
    }

    @Test
    fun snapshotStopsAtAGapSegmentAndDiscontinuity() {
        val gapSelected = LiveClipBufferManager.selectContiguousLatest(
            candidates = listOf(segment(100), segment(101, hasGap = true), segment(102)),
            maxDurationUs = 30_000_000L,
        )
        val discontinuitySelected = LiveClipBufferManager.selectContiguousLatest(
            candidates = listOf(segment(100), segment(101, discontinuitySequence = 1)),
            maxDurationUs = 30_000_000L,
        )

        assertEquals(listOf(102L), gapSelected?.map { it.mediaSequence })
        assertEquals(listOf(101L), discontinuitySelected?.map { it.mediaSequence })
        val trailingGap = listOf(segment(96), segment(98), segment(99), segment(100, hasGap = true))
        assertEquals(
            listOf(98L, 99L),
            LiveClipBufferManager.selectContiguousLatest(trailingGap, 30_000_000L)?.map { it.mediaSequence },
        )
        assertEquals(
            listOf(99L),
            LiveClipBufferManager.selectContiguousLatest(trailingGap, 3_000_000L)?.map { it.mediaSequence },
        )
        assertNull(LiveClipBufferManager.selectContiguousLatest(emptyList(), 30_000_000L))
    }

    private fun segment(
        mediaSequence: Long,
        discontinuitySequence: Int = 0,
        hasGap: Boolean = false,
        drmInitDataPresent: Boolean = false,
    ) = ClipSegmentRef(
        generation = 1L,
        renditionId = "fixture",
        mediaSequence = mediaSequence,
        absoluteUri = "https://example.invalid/$mediaSequence.ts",
        durationUs = 2_000_000L,
        absoluteStartUs = mediaSequence * 2_000_000L,
        relativeStartUs = mediaSequence * 2_000_000L,
        discontinuitySequence = discontinuitySequence,
        byteRangeOffset = 0L,
        byteRangeLength = -1L,
        initSegment = null,
        encryptionKeyUri = null,
        encryptionIv = null,
        drmInitDataPresent = drmInitDataPresent,
        hasGap = hasGap,
    )
}
