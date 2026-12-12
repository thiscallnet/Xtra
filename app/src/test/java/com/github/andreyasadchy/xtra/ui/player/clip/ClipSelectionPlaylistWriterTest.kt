package com.github.andreyasadchy.xtra.ui.player.clip

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ClipSelectionPlaylistWriterTest {
    @Test
    fun keepsDiscontinuitiesAcrossLongSelections() {
        val directory = Files.createTempDirectory("vod-selection-discontinuity").toFile()
        try {
            val prepared = ClipPreparationRepository.PreparedLiveClip(
                directory = directory,
                playlist = File(directory, "clip.m3u8"),
                segments = (0L until 180L).map { segment(it, (it / 60).toInt()) },
            )
            val playlist = ClipSelectionPlaylistWriter.write(prepared, File(directory, "selected.m3u8"), 0, 180)

            assertEquals(2, playlist.readLines().count { it == "#EXT-X-DISCONTINUITY" })
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun segment(sequence: Long, discontinuitySequence: Int = 0) = PreparedClipSegment(
        mediaSequence = sequence,
        durationUs = 2_000_000L,
        discontinuitySequence = discontinuitySequence,
        segmentFile = "segment_$sequence.ts",
        initFile = null,
        keyFile = null,
        encryptionIv = null,
    )
}
