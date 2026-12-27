package com.github.andreyasadchy.xtra.player.hls

import android.net.Uri
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import com.github.andreyasadchy.xtra.ui.player.PlaybackVideoDiagnosticsStore
import com.github.andreyasadchy.xtra.util.m3u8.TwitchVaftDetector
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TwitchHlsPlaylistParserFactoryTest {

    @Test
    fun normalHlsKeepsTheServerTargetDurationAndDoesNotCreateParts() {
        val parser = TwitchHlsPlaylistParserFactory(lowLatencyEnabled = false)
            .createPlaylistParser()
        val playlist = parser.parse(
            Uri.parse("https://video.example.test/live/stream.m3u8"),
            ByteArrayInputStream(
                """
                #EXTM3U
                #EXT-X-TARGETDURATION:6
                #EXT-X-MEDIA-SEQUENCE:100
                #EXTINF:2.0,
                segment-100.ts
                #EXT-X-TWITCH-PREFETCH:segment-101.ts
                """.trimIndent().toByteArray(StandardCharsets.UTF_8),
            ),
        ) as HlsMediaPlaylist

        assertEquals(6_000_000L, playlist.targetDurationUs)
        assertTrue(playlist.segments.any { it.url == "segment-100.ts" })
        assertTrue(playlist.trailingParts.isEmpty())
    }

    @Test
    fun translatedFmp4PrefetchSegmentsAreParsedWithTheActiveMap() {
        var diagnostics: TwitchHlsPlaylistDiagnostics? = null
        val parser = TwitchHlsPlaylistParserFactory(
            lowLatencyEnabled = true,
            diagnostics = TwitchHlsDiagnosticsSink { parsedDiagnostics, _ ->
                diagnostics = parsedDiagnostics
            },
        )
            .createPlaylistParser()
        val playlist = parser.parse(
            Uri.parse("https://video.example.test/live/stream.m3u8"),
            ByteArrayInputStream(
                """
                #EXTM3U
                #EXT-X-VERSION:7
                #EXT-X-TARGETDURATION:6
                #EXT-X-MEDIA-SEQUENCE:100
                #EXT-X-MAP:URI="init.mp4"
                #EXTINF:2.0,
                segment-100.m4s
                #EXT-X-TWITCH-PREFETCH:segment-101.m4s
                #EXT-X-TWITCH-PREFETCH:segment-102.m4s
                """.trimIndent().toByteArray(StandardCharsets.UTF_8),
            ),
        ) as HlsMediaPlaylist

        assertEquals(2_000_000L, playlist.targetDurationUs)
        assertEquals(6_000L, diagnostics?.declaredTargetDurationMs)
        assertEquals(2_000L, diagnostics?.effectiveReloadTargetDurationMs)
        assertEquals(listOf("segment-100.m4s"), playlist.segments.map { it.url })
        val next = playlist.trailingParts.single()
        assertEquals("segment-101.m4s", next.url)
        assertEquals(2_000_000L, next.durationUs)
        assertEquals("init.mp4", next.initializationSegment?.url)
        assertTrue(playlist.segments.all { it.initializationSegment?.url == "init.mp4" })
    }

    @Test
    fun rollingPlaylistKeepsOnlyMatchingWholeSegmentParts() {
        fun refresh(url: String, extra: String = ""): HlsMediaPlaylist {
            val parser = TwitchHlsPlaylistParserFactory(lowLatencyEnabled = true).createPlaylistParser()
            fun parse(sequence: Int, segment: String, next: String, tags: String) = parser.parse(
                Uri.parse("https://video.example.test/live/stream.m3u8"),
                playlistBytes(
                    """
                    #EXTM3U
                    #EXT-X-TARGETDURATION:6
                    #EXT-X-MEDIA-SEQUENCE:$sequence
                    #EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:0${(sequence - 100) * 2}Z
                    $tags
                    #EXTINF:2.0,
                    $segment
                    #EXT-X-TWITCH-PREFETCH:$next
                    """,
                ),
            ) as HlsMediaPlaylist
            parse(100, "100.ts", "101.ts", "")
            return parse(101, url, "102.ts", extra)
        }

        val committed = refresh("101.ts")
        assertEquals("101.ts", committed.segments.single().parts.single().url)
        assertEquals("102.ts", committed.trailingParts.single().url)
        assertEquals(4_000_000L, committed.durationUs)
        assertTrue(refresh("replacement.ts").segments.single().parts.isEmpty())
        assertTrue(refresh("101.ts", "#EXT-X-DISCONTINUITY").segments.single().parts.isEmpty())
        assertTrue(refresh("101.ts", "#EXT-X-BYTERANGE:188@0").segments.single().parts.isEmpty())
        assertTrue(refresh("101.ts", "#EXT-X-GAP").segments.single().parts.isEmpty())
    }

    @Test
    fun replacementFeedPartIsNotPromotedEvenWhenItsUrlIsCommitted() {
        val alternate = TwitchHlsPlaylistParserFactory(lowLatencyEnabled = true).createPlaylistParser().parse(
            streamUri,
            playlistBytes(
                """
                #EXTM3U
                #EXT-X-TARGETDURATION:2
                #EXT-X-MEDIA-SEQUENCE:100
                #EXT-X-PART-INF:PART-TARGET=1.0
                #EXTINF:2.0,
                100.ts
                #EXT-X-PART:DURATION=1.0,URI="alternate.ts",INDEPENDENT=YES
                """,
            ),
        ) as HlsMediaPlaylist
        val factory = TwitchHlsPlaylistParserFactory(
            lowLatencyEnabled = true,
            transform = { _, playlist ->
                if (playlist is HlsMediaPlaylist && playlist.trailingParts.isNotEmpty()) {
                    assertEquals("101.ts", playlist.trailingParts.single().url)
                    alternate
                } else playlist
            },
        )
        val published = factory.refreshSegment("100.ts", hint = "101.ts")
        assertEquals("alternate.ts", published.trailingParts.single().url)
        val committed = factory.refreshSegment("alternate.ts", previous = published)
        assertTrue(committed.segments.single().parts.isEmpty())
    }

    @Test
    fun renewedSignatureDoesNotPromoteTheOldPrefetch() {
        val factory = TwitchHlsPlaylistParserFactory(lowLatencyEnabled = true)
        val published = factory.refreshSegment("100.ts", hint = "101.ts?sig=old")
        assertEquals("101.ts?sig=old", published.trailingParts.single().url)
        val committed = factory.refreshSegment("101.ts?sig=new", previous = published)
        assertEquals("101.ts?sig=new", committed.segments.single().url)
        assertTrue(committed.segments.single().parts.isEmpty())
    }

    private val streamUri = Uri.parse("https://video.example.test/live/stream.m3u8")

    private fun TwitchHlsPlaylistParserFactory.refreshSegment(
        segment: String,
        hint: String? = null,
        previous: HlsMediaPlaylist? = null,
    ): HlsMediaPlaylist {
        val master = HlsMultivariantPlaylist.createSingleVariantMultivariantPlaylist(streamUri.toString())
        return createPlaylistParser(master, previous).parse(
            streamUri,
            playlistBytes(buildString {
                appendLine("#EXTM3U")
                appendLine("#EXT-X-TARGETDURATION:2")
                appendLine("#EXT-X-MEDIA-SEQUENCE:${if (previous == null) 100 else 101}")
                appendLine("#EXTINF:2.0,")
                appendLine(segment)
                if (hint != null) appendLine("#EXT-X-TWITCH-PREFETCH:$hint")
            }),
        ) as HlsMediaPlaylist
    }

    @Test
    fun slowPrefetchSurvivesSlidingRefreshesAndMissingHints() {
        val parser = TwitchHlsPlaylistParserFactory(lowLatencyEnabled = true).createPlaylistParser()
        fun snapshot(first: Int, last: Int, hint: String = "#EXT-X-TWITCH-PREFETCH:${last + 1}.ts") =
            parser.parse(
                Uri.parse("https://video.example.test/live/stream.m3u8"),
                playlistBytes(buildString {
                    appendLine("#EXTM3U")
                    appendLine("#EXT-X-TARGETDURATION:2")
                    appendLine("#EXT-X-MEDIA-SEQUENCE:$first")
                    appendLine("#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:0${(first - 100) * 2}Z")
                    for (n in first..last) appendLine("#EXTINF:2.0,\n$n.ts")
                    appendLine(hint)
                }),
            ) as HlsMediaPlaylist

        assertEquals("101.ts", snapshot(100, 100).trailingParts.single().url)
        assertEquals("101.ts", snapshot(100, 101).segments.last().parts.single().url)
        val slid = snapshot(101, 102)
        assertEquals(listOf("101.ts", "102.ts"), slid.segments.map { it.parts.single().url })
        assertEquals(0L, slid.segments.first().parts.single().relativeStartTimeUs)
        val paused = snapshot(101, 103, "")
        assertEquals(listOf("101.ts", "102.ts", "103.ts"), paused.segments.map { it.parts.single().url })
        assertTrue(paused.trailingParts.isEmpty())
        val resumed = snapshot(102, 104)
        assertEquals(listOf("102.ts", "103.ts", null), resumed.segments.map { it.parts.singleOrNull()?.url })

        val standard = snapshot(102, 105, "#EXT-X-PART-INF:PART-TARGET=1.0\n#EXT-X-PART:DURATION=1.0,URI=\"106.ts\",INDEPENDENT=YES")
        assertTrue(standard.segments.all { it.parts.isEmpty() })
        assertTrue(snapshot(103, 106).segments.all { it.parts.isEmpty() })
    }

    @Test
    fun prefetchSnapshotsRemainDistinctMediaSequences() {
        val parser = TwitchHlsPlaylistParserFactory(lowLatencyEnabled = true)
            .createPlaylistParser()
        val first = parser.parse(
            Uri.parse("https://video.example.test/live/stream.m3u8"),
            playlistBytes(
                """
                #EXTM3U
                #EXT-X-TARGETDURATION:6
                #EXT-X-MEDIA-SEQUENCE:100
                #EXTINF:2.0,
                segment-100.ts
                #EXT-X-TWITCH-PREFETCH:segment-101.ts
                #EXT-X-TWITCH-PREFETCH:segment-102.ts
                """,
            ),
        ) as HlsMediaPlaylist
        val second = parser.parse(
            Uri.parse("https://video.example.test/live/stream.m3u8"),
            playlistBytes(
                """
                #EXTM3U
                #EXT-X-TARGETDURATION:6
                #EXT-X-MEDIA-SEQUENCE:100
                #EXTINF:2.0,
                segment-100.ts
                #EXTINF:2.0,
                segment-101.ts
                #EXT-X-TWITCH-PREFETCH:segment-102.ts
                #EXT-X-TWITCH-PREFETCH:segment-103.ts
                """,
            ),
        ) as HlsMediaPlaylist

        assertEquals(listOf("segment-100.ts"), first.segments.map { it.url })
        assertEquals("segment-101.ts", first.trailingParts.single().url)
        assertEquals(listOf("segment-100.ts", "segment-101.ts"), second.segments.map { it.url })
        assertEquals("segment-102.ts", second.trailingParts.single().url)
        assertEquals(101L, first.mediaSequence + first.segments.size)
        assertEquals(102L, second.mediaSequence + second.segments.size)
    }

    @Test
    fun lowLatencyWithoutPrefetchKeepsServerTargetDuration() {
        val parser = TwitchHlsPlaylistParserFactory(lowLatencyEnabled = true)
            .createPlaylistParser()
        val playlist = parser.parse(
            Uri.parse("https://video.example.test/live/stream.m3u8"),
            playlistBytes(
                """
                #EXTM3U
                #EXT-X-TARGETDURATION:6
                #EXT-X-MEDIA-SEQUENCE:100
                #EXTINF:2.0,
                segment-100.ts
                """,
            ),
        ) as HlsMediaPlaylist

        assertEquals(6_000_000L, playlist.targetDurationUs)
    }

    @Test
    fun standardLowLatencyPlaylistKeepsItsServerTargetDuration() {
        val parser = TwitchHlsPlaylistParserFactory(lowLatencyEnabled = true)
            .createPlaylistParser()
        val playlist = parser.parse(
            Uri.parse("https://video.example.test/live/stream.m3u8"),
            playlistBytes(
                """
                #EXTM3U
                #EXT-X-VERSION:9
                #EXT-X-TARGETDURATION:6
                #EXT-X-PART-INF:PART-TARGET=0.333
                #EXTINF:2.0,
                segment-100.m4s
                #EXT-X-PART:DURATION=0.333,URI="part-0.m4s"
                #EXT-X-PRELOAD-HINT:TYPE=PART,URI="part-1.m4s"
                """,
            ),
        ) as HlsMediaPlaylist

        assertEquals(6_000_000L, playlist.targetDurationUs)
    }

    @Test
    fun stitchedVaftDaterangeWithoutAssetUriRemainsDetectable() {
        val parser = TwitchHlsPlaylistParserFactory(lowLatencyEnabled = true)
            .createPlaylistParser()
        val playlist = parser.parse(
            Uri.parse("https://video.example.test/live/stream.m3u8"),
            playlistBytes(
                """
                #EXTM3U
                #EXT-X-TARGETDURATION:6
                #EXT-X-MEDIA-SEQUENCE:100
                #EXT-X-PROGRAM-DATE-TIME:2024-01-01T00:00:00Z
                #EXT-X-DATERANGE:ID="stitched-ad-1",CLASS="twitch-stitched-ad",START-DATE="2024-01-01T00:00:00Z",DURATION=30
                #EXTINF:2.0,ad
                ad-100.ts
                #EXT-X-TWITCH-PREFETCH:ad-101.ts
                """,
            ),
        ) as HlsMediaPlaylist

        assertTrue(playlist.interstitials.isNotEmpty())
        assertTrue(TwitchVaftDetector.requiresVaft(playlist))
    }

    @Test
    fun titleOnlyVaftSuppressesPrefetchTranslationAndRemainsDetectable() {
        val parser = TwitchHlsPlaylistParserFactory(lowLatencyEnabled = true)
            .createPlaylistParser()
        val playlist = parser.parse(
            Uri.parse("https://video.example.test/live/stream.m3u8"),
            playlistBytes(
                """
                #EXTM3U
                #EXT-X-TARGETDURATION:6
                #EXT-X-MEDIA-SEQUENCE:100
                #EXTINF:2.0,Amazon
                VAFT-100.ts
                #EXT-X-TWITCH-PREFETCH:VAFT-101.ts
                #EXT-X-TWITCH-PREFETCH:VAFT-102.ts
                """,
            ),
        ) as HlsMediaPlaylist

        assertEquals(6_000_000L, playlist.targetDurationUs)
        assertEquals(listOf("VAFT-100.ts"), playlist.segments.map { it.url })
        assertTrue(TwitchVaftDetector.requiresVaft(playlist))
    }

    @Test
    fun suppressedPrefetchKeepsServerTargetDuration() {
        val parser = TwitchHlsPlaylistParserFactory(lowLatencyEnabled = true)
            .createPlaylistParser()
        val playlist = parser.parse(
            Uri.parse("https://video.example.test/live/stream.m3u8"),
            playlistBytes(
                """
                #EXTM3U
                #EXT-X-TARGETDURATION:6
                #EXT-X-MEDIA-SEQUENCE:100
                #EXTINF:2.0,
                segment-100.ts
                #EXT-X-DISCONTINUITY
                #EXT-X-TWITCH-PREFETCH:possible-VAFT.ts
                """,
            ),
        ) as HlsMediaPlaylist

        assertEquals(6_000_000L, playlist.targetDurationUs)
    }

    @Test
    fun unavailableQualitiesAreAddedOnceAlongsideRealVariants() {
        val parser = TwitchHlsPlaylistParserFactory(lowLatencyEnabled = false)
            .createPlaylistParser()
        val playlist = parser.parse(
            Uri.parse("https://video.example.test/live/master.m3u8"),
            playlistBytes(
                """
                #EXTM3U
                #EXT-X-SESSION-DATA:DATA-ID="com.amazon.ivs.unavailable-media",VALUE="W3siSVZTX05BTUUiOiI3MjBwNjAiLCJCQU5EV0lEVEgiOjMwMDAwMDAsIkNPREVDUyI6ImF2YzEuNjQwMDJBIiwiUkVTT0xVVElPTiI6IjEyODB4NzIwIiwiRlJBTUUtUkFURSI6NjAsIlNUQUJMRS1WQVJJQU5ULUlEIjoiNzIwcDYwIn0seyJJVlNfTkFNRSI6IjQ4MHAzMCIsIkJBTkRXSURUSCI6MTUwMDAwMCwiQ09ERUNTIjoiYXZjMS40RDQwMUYiLCJSRVNPTFVUSU9OIjoiODU0eDQ4MCIsIkZSQU1FLVJBVEUiOjMwLCJTVEFCTEUtVkFSSUFOVC1JRCI6IjQ4MHAzMCJ9XQ=="
                #EXT-X-STREAM-INF:BANDWIDTH=8000000,RESOLUTION=1920x1080,CODECS="avc1.64002A",IVS-NAME="1080p60",STABLE-VARIANT-ID="1080p60"
                1080p60/index-dvr.m3u8
                #EXT-X-STREAM-INF:BANDWIDTH=4000000,RESOLUTION=1280x720,CODECS="avc1.4D401F",IVS-NAME="720p30",STABLE-VARIANT-ID="720p30"
                720p30/index-dvr.m3u8
                """,
            ),
        ) as androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist

        assertEquals(4, playlist.variants.size)
        assertEquals(4, playlist.variants.map { it.url }.toSet().size)
        assertEquals(4, playlist.variants.mapNotNull { it.stableVariantId }.toSet().size)
        assertTrue(playlist.variants.any { it.format.label == "720p60" })
        assertTrue(playlist.variants.any { it.format.label == "480p30" })
    }

    @Test
    fun masterPlaylistRetainsCea608CompatibilityTrack() {
        val parser = TwitchHlsPlaylistParserFactory(lowLatencyEnabled = false)
            .createPlaylistParser()
        val playlist = parser.parse(
            Uri.parse("https://video.example.test/live/master.m3u8"),
            playlistBytes(
                """
                #EXTM3U
                #EXT-X-STREAM-INF:BANDWIDTH=8000000,RESOLUTION=1920x1080,CODECS="avc1.64002A"
                video/index.m3u8
                """,
            ),
        ) as androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist

        assertTrue(
            playlist.muxedCaptionFormats.orEmpty().any {
                it.sampleMimeType == MimeTypes.APPLICATION_CEA608
            },
        )
    }

    @Test
    fun genericTrailingPartsDoNotReportTwitchPrefetchAsActive() {
        val parser = TwitchHlsPlaylistParserFactory(lowLatencyEnabled = true)
            .createPlaylistParser()
        val playlist = parser.parse(
            Uri.parse("https://video.example.test/live/stream.m3u8"),
            playlistBytes(
                """
                #EXTM3U
                #EXT-X-VERSION:9
                #EXT-X-TARGETDURATION:6
                #EXT-X-PART-INF:PART-TARGET=0.333
                #EXTINF:2.0,
                segment-100.m4s
                #EXT-X-PART:DURATION=0.333,URI="part-0.m4s"
                #EXT-X-PRELOAD-HINT:TYPE=PART,URI="part-1.m4s"
                """,
            ),
        ) as HlsMediaPlaylist

        assertTrue(playlist.trailingParts.any { !it.isPreload })
        val store = PlaybackVideoDiagnosticsStore()
        store.recordTwitchHlsPlaylist(
            TwitchHlsPlaylistDiagnostics(twitchPrefetchActive = false),
            playlist,
        )

        assertFalse(store.snapshot().twitchPrefetchActive == true)
        assertEquals(333L, store.snapshot().partTargetDurationMs)
    }

    private fun playlistBytes(value: String): ByteArrayInputStream =
        ByteArrayInputStream(value.trimIndent().toByteArray(StandardCharsets.UTF_8))
}
