package com.github.andreyasadchy.xtra.ui.player.clip

import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.file.Files

class LocalHlsPlaylistWriterTest {
    @Test
    fun discontinuityChangesRemainExplicit() {
        val directory = Files.createTempDirectory("local-hls-discontinuity").toFile()
        try {
            val playlist = LocalHlsPlaylistWriter.write(
                directory,
                listOf(
                    segment(10L, 2_000_000L, discontinuitySequence = 0),
                    segment(11L, 2_000_000L, discontinuitySequence = 1),
                ),
            )

            assertEquals(1, playlist.readLines().count { it == "#EXT-X-DISCONTINUITY" })
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun segment(
        mediaSequence: Long,
        durationUs: Long,
        discontinuitySequence: Int = 0,
    ) = PreparedClipSegment(
        mediaSequence = mediaSequence,
        durationUs = durationUs,
        discontinuitySequence = discontinuitySequence,
        segmentFile = "segment_$mediaSequence.ts",
        initFile = null,
        keyFile = null,
        encryptionIv = null,
    )
}
