package com.github.andreyasadchy.xtra.player.hls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TwitchLowLatencyPlaylistAdapterTest {

    @Test
    fun lastSixValidDurationsKeepTheirOriginalSummationOrder() {
        val raw = playlist(
            "#EXT-X-TARGETDURATION:10",
            "#EXTINF:9,", "old.ts",
            "#EXTINF:1.001,", "a.ts",
            "#EXTINF:2.002,title", "b.ts",
            "#EXTINF:3.003,", "c.ts",
            "#EXT-X-DISCONTINUITY",
            "#EXTINF:1.001,", "d.ts",
            "#EXTINF:0,", "#EXTINF:invalid,", "#EXTINF:-1,",
            "#EXTINF:2.002,", "e.ts",
            "#EXTINF:0.003,", "f.ts",
            "#EXTINF:" + "9".repeat(400) + ",",
        )
        // Reversing the sum truncates to 1501 ms instead of 1502 ms.
        val result = TwitchLowLatencyPlaylistAdapter.adapt(raw, enabled = false)
        assertEquals(1_502L, result.diagnostics.averageSegmentDurationMs)
        assertEquals(raw, result.playlistText)
    }

    @Test
    fun longVodKeepsAllSegmentsButOnlyAveragesTheTail() {
        val raw = buildString {
            appendLine("#EXTM3U")
            appendLine("#EXT-X-PLAYLIST-TYPE:VOD")
            repeat(2154) { appendLine("#EXTINF:10,").appendLine("$it.ts") }
            repeat(6) { appendLine("#EXTINF:2,").appendLine("tail-$it.ts") }
            appendLine("#EXT-X-ENDLIST")
        }
        val result = TwitchLowLatencyPlaylistAdapter.adapt(raw, enabled = true)
        assertEquals(2_000L, result.diagnostics.averageSegmentDurationMs)
        assertEquals(raw, result.playlistText)
    }

    @Test
    fun lowLatencyKeepsPrefetchOutsideCommittedSegmentSequence() {
        val result = TwitchLowLatencyPlaylistAdapter.adapt(
            playlist(
                "#EXT-X-TARGETDURATION:6",
                "#EXTINF:2.001,",
                "segment-current.ts",
                "#EXT-X-TWITCH-PREFETCH:segment-next.ts",
                "#EXT-X-TWITCH-PREFETCH:segment-after-next.ts",
            ),
            enabled = true,
        )

        assertEquals(6_000L, result.diagnostics.declaredTargetDurationMs)
        assertEquals(2_000L, result.diagnostics.effectiveReloadTargetDurationMs)
        assertTrue(result.diagnostics.twitchPrefetchTranslated)
        assertTrue(result.playlistText.contains("#EXT-X-TARGETDURATION:2"))
        assertEquals(2_001L, result.diagnostics.averageSegmentDurationMs)
        assertEquals(1, result.playlistText.lines().count { it.startsWith("#EXTINF:") })
        assertEquals(
            listOf("segment-current.ts"),
            mediaUris(result.playlistText),
        )
        assertTrue(result.playlistText.contains("#EXT-X-PART:DURATION=2.001,URI=\"segment-next.ts\""))
        assertFalse(result.playlistText.contains("segment-after-next.ts"))
    }

    @Test
    fun standardLowLatencyPlaylistIsNotDoubleTranslated() {
        val raw = playlist(
            "#EXT-X-TARGETDURATION:6",
            "#EXT-X-PART-INF:PART-TARGET=0.333",
            "#EXT-X-PART:DURATION=0.333,URI=\"part.0.m4s\"",
            "#EXTINF:2.001,",
            "segment.m4s",
            "#EXT-X-PRELOAD-HINT:TYPE=PART,URI=\"part.1.m4s\"",
        )

        val result = TwitchLowLatencyPlaylistAdapter.adapt(raw, enabled = true)

        assertEquals(raw, result.playlistText)
        assertTrue(result.diagnostics.standardLowLatencyTagsPresent)
        assertFalse(result.diagnostics.twitchPrefetchTranslated)
        assertEquals(null, result.diagnostics.effectiveReloadTargetDurationMs)
    }

    @Test
    fun discontinuityBeforePrefetchSuppressesTranslation() {
        val result = TwitchLowLatencyPlaylistAdapter.adapt(
            playlist(
                "#EXT-X-TARGETDURATION:6",
                "#EXTINF:2.0,",
                "segment-current.ts",
                "#EXT-X-DISCONTINUITY",
                "#EXT-X-TWITCH-PREFETCH:possible-VAFT.ts",
            ),
            enabled = true,
        )

        assertTrue(result.diagnostics.twitchPrefetchSuppressed)
        assertFalse(result.diagnostics.twitchPrefetchTranslated)
        assertEquals(null, result.diagnostics.effectiveReloadTargetDurationMs)
        assertFalse(result.playlistText.contains("#EXT-X-PART:"))
    }

    @Test
    fun maintainedVaftVaftClassesSuppressPrefetchTranslation() {
        val result = TwitchLowLatencyPlaylistAdapter.adapt(
            playlist(
                "#EXT-X-TARGETDURATION:6",
                "#EXT-X-DATERANGE:ID=\"VAFT-1\",CLASS=\"twitch-stitched-mid\",START-DATE=\"2024-01-01T00:00:00Z\"",
                "#EXTINF:2.0,",
                "VAFT.ts",
                "#EXT-X-TWITCH-PREFETCH:next-VAFT.ts",
            ),
            enabled = true,
        )

        assertTrue(result.diagnostics.twitchPrefetchSuppressed)
        assertFalse(result.diagnostics.twitchPrefetchTranslated)
        assertTrue(result.playlistText.contains("CLASS=\"com.apple.hls.interstitial\""))
        assertTrue(result.playlistText.contains("X-TV-TWITCH-AD-CLASS=\"twitch-stitched-mid\""))
    }

    @Test
    fun vodPlaylistDoesNotReceiveLowLatencyTransformation() {
        val raw = playlist(
            "#EXT-X-PLAYLIST-TYPE:VOD",
            "#EXT-X-TARGETDURATION:6",
            "#EXTINF:2.0,",
            "segment.ts",
            "#EXT-X-TWITCH-PREFETCH:unused.ts",
            "#EXT-X-ENDLIST",
        )

        val result = TwitchLowLatencyPlaylistAdapter.adapt(raw, enabled = true)

        assertEquals(raw, result.playlistText)
        assertFalse(result.diagnostics.twitchPrefetchTranslated)
    }

    @Test
    fun prefetchSnapshotsOnlyExposeTheImmediateUncommittedSequence() {
        val first = TwitchLowLatencyPlaylistAdapter.adapt(
            playlist(
                "#EXT-X-TARGETDURATION:6",
                "#EXTINF:2.0,",
                "segment-100.ts",
                "#EXT-X-TWITCH-PREFETCH:segment-101.ts",
                "#EXT-X-TWITCH-PREFETCH:segment-102.ts",
            ),
            enabled = true,
        )
        val second = TwitchLowLatencyPlaylistAdapter.adapt(
            playlist(
                "#EXT-X-TARGETDURATION:6",
                "#EXTINF:2.0,",
                "segment-100.ts",
                "#EXTINF:2.0,",
                "segment-101.ts",
                "#EXT-X-TWITCH-PREFETCH:segment-102.ts",
                "#EXT-X-TWITCH-PREFETCH:segment-103.ts",
            ),
            enabled = true,
        )

        assertEquals(
            listOf("segment-100.ts"),
            mediaUris(first.playlistText),
        )
        assertEquals(
            listOf("segment-100.ts", "segment-101.ts"),
            mediaUris(second.playlistText),
        )
        assertEquals(1, first.playlistText.lines().count { it.startsWith("#EXTINF:") })
        assertEquals(2, second.playlistText.lines().count { it.startsWith("#EXTINF:") })
        assertTrue(first.playlistText.contains("URI=\"segment-101.ts\""))
        assertTrue(second.playlistText.contains("URI=\"segment-102.ts\""))
        assertFalse(second.playlistText.contains("segment-103.ts"))
    }

    private fun playlist(vararg lines: String): String =
        (listOf("#EXTM3U", "#EXT-X-MEDIA-SEQUENCE:100") + lines).joinToString("\n")

    private fun mediaUris(playlist: String): List<String> = playlist.lines()
        .filter { it.isNotBlank() && !it.startsWith("#") }
}
