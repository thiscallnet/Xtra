package com.github.andreyasadchy.xtra.ui.player

import com.github.andreyasadchy.xtra.model.VideoQuality
import com.github.andreyasadchy.xtra.util.m3u8.PlaylistUtils
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VodArchiveWindowTest {
    private val preview = "https://example.org/video/storyboards/preview.webm"
    private val video = VideoQuality("1080p60", url = "moving")

    @Test fun recoversOnlyWhenTheWindowIsMuchShorterThanTheRecording() {
        assertTrue(isShortArchiveWindow(30_000, 29_589, "ARCHIVE", emptyList()))
        assertFalse(isShortArchiveWindow(0, 29_589, "archive", null))
        assertFalse(isShortArchiveWindow(30_000, 0, "archive", null))
        assertFalse(isShortArchiveWindow(30_000, 45, "archive", null))
        assertFalse(isShortArchiveWindow(9_000_000, 29_589, "archive", null))
        assertFalse(isShortArchiveWindow(30_000, 29_589, "highlight", null))
        assertFalse(isShortArchiveWindow(30_000, 29_589, "archive", listOf("chunked")))
    }

    @Test fun retainsOfferedQualitiesAndResolvesTheSelectedRendition() {
        val lower = VideoQuality("480p", url = "lower", frameRate = 29.97f)
        val audio = VideoQuality("audio_only", url = "audio")
        val archive = archiveRenditions(preview, listOf(lower, audio, video, VideoQuality("auto")))
        assertEquals(listOf("1080p60", "480p", "audio_only"), archive.map { it.name })
        assertEquals("https://example.org/video/chunked/index-dvr.m3u8", archive.first().url)
        assertEquals("https://example.org/video/480p30/index-dvr.m3u8", resolvePlaybackQuality(archive, lower)?.url)
        assertEquals("https://example.org/video/audio_only/index-dvr.m3u8", archive.last().url)
    }

    @Test fun requiresBothAStoryboardAndAVideoRendition() {
        assertTrue(archiveRenditions(null, listOf(video)).isEmpty())
        assertTrue(archiveRenditions("https://example.org/thumbnail.jpg", listOf(video)).isEmpty())
        assertTrue(archiveRenditions(preview, listOf(VideoQuality("audio_only", url = "audio"))).isEmpty())
    }

    @Test fun sameVideoUsesArchiveClockOnlyForRecovery() {
        assertEquals(10_282_000L, vodStartPosition(10_282_000, 8_000, sameItem = true, recoveringArchive = true))
        assertEquals(8_000L, vodStartPosition(10_282_000, 8_000, sameItem = true, recoveringArchive = false))
        assertEquals(0L, vodStartPosition(0, 8_000, sameItem = false, recoveringArchive = false))
    }

    @Test fun failedRenditionTriesSourceAndNeverCommitsAnUnverifiedReplacement() = runBlocking {
        val lower = VideoQuality("720p60", url = "missing")
        val candidates = ArchiveCandidates(listOf(video, lower))
        val probes = mutableListOf<String>()
        val selected = candidates.verify(lower) {
            probes.add(it)
            it == video.url
        }
        assertEquals(listOf("missing", "moving"), probes)
        assertEquals(video, selected)
        assertEquals(listOf(video.url, null), candidates.available().map { it.url })
        assertEquals(lower, candidates.verify(lower) { true })
        assertEquals(listOf(video.url, lower.url, null), candidates.available().map { it.url })
        assertEquals(null, candidates.verify(lower) { false })
    }

    @Test fun replacementMustExtendTheWindowAndContainTheRequestedPosition() {
        fun playlist(count: Int): Long {
            val body = "#EXTM3U\n#EXT-X-TARGETDURATION:10\n" +
                (1..count).joinToString("") { "#EXTINF:10.0,\n$it.ts\n" }
            return PlaylistUtils.parseMediaPlaylist(body.byteInputStream()).archiveDurationMs()
        }
        assertFalse(coversArchivePosition(playlist(3), 30_000, 0))
        assertFalse(coversArchivePosition(playlist(6), 30_000, 10_282_000))
        assertFalse(coversArchivePosition(playlist(6), 30_000, 60_000))
        assertTrue(coversArchivePosition(playlist(6), 30_000, 55_000))
        assertTrue(coversArchivePosition(29_589_100, 30_000, 10_282_000))
    }

    @Test fun durationAloneCannotEstablishArchiveOrigin() {
        val body = "#EXTM3U\n#EXT-X-TARGETDURATION:10\n" +
            (1..4).joinToString("") { "#EXTINF:10.0,\n$it.ts\n" }
        assertTrue(coversArchivePosition(40_000, 30_000, 20_000))
        assertFalse(retainsArchiveOrigin(body + "#EXT-X-IVS-CONTENT-OFFSET:120.0\n"))
        assertFalse(retainsArchiveOrigin(body + "#EXT-X-MEDIA-SEQUENCE:12\n"))
        assertFalse(retainsArchiveOrigin(body + "#EXT-X-SKIP:SKIPPED-SEGMENTS=3\n"))
        assertTrue(retainsArchiveOrigin(body + "#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-IVS-CONTENT-OFFSET:0.0\n"))
        assertTrue(retainsArchiveOrigin(body))
    }

    @Test fun unverifiedAlternatesAreHiddenUntilTheyPass() = runBlocking {
        val lower = VideoQuality("480p", url = "missing")
        val middle = VideoQuality("720p60", url = "alternate")
        val audio = VideoQuality("audio_only", url = "audio")
        val candidates = ArchiveCandidates(listOf(video, middle, lower, audio))
        assertEquals(video, candidates.verify(lower) { it == video.url })
        assertEquals(listOf(video.url, null), candidates.available().map { it.url })
        val published = mutableListOf<List<VideoQuality>>()
        candidates.verifyRemaining({ it == audio.url }) { published.add(it) }
        assertEquals(listOf(listOf(video, audio)), published)
        assertEquals(listOf(video, audio), candidates.available())
    }

    @Test fun audioOnlyActionWorksDuringValidationAndAfterAudioFailure() = runBlocking {
        val audio = VideoQuality("audio_only", url = "missing")
        val candidates = ArchiveCandidates(listOf(video, audio))
        assertEquals(video, candidates.verify(audio) { it == video.url })
        fun audioAction() = candidates.available().single { it.name == "audio_only" }
        assertNull(audioAction().url)
        candidates.verifyRemaining({ false }) { error("Failed audio should not be published") }
        assertNull(audioAction().url)
        assertNull(ArchiveCandidates(listOf(video)).available().single { it.name == "audio_only" }.url)
    }

    @Test fun lowerVideoCanRecoverWhenPreferredAndSourceFail() = runBlocking {
        val middle = VideoQuality("720p60", url = "working")
        val lower = VideoQuality("480p", url = "missing")
        val candidates = ArchiveCandidates(listOf(video, middle, lower))
        val probes = mutableListOf<String>()
        val selected = candidates.verify(lower) {
            probes.add(it)
            it == middle.url
        }
        assertEquals(listOf(lower.url, video.url, middle.url), probes)
        assertEquals(middle, selected)
        assertEquals(listOf(middle.url, null), candidates.available().map { it.url })
        assertEquals(middle, candidates.verify(video) { it == middle.url })
    }

    @Test fun remoteAudioRescuesOnlyAnExplicitAudioRequestAndVideoCanRecoverLater() = runBlocking {
        val audio = VideoQuality("audio_only", url = "audio")
        val lower = VideoQuality("720p60", url = "lower")
        val candidates = ArchiveCandidates(listOf(video, lower, audio))
        val probes = mutableListOf<String>()
        assertNull(candidates.verify(video) {
            probes.add(it)
            it == audio.url
        })
        assertEquals(listOf(video.url, lower.url), probes)
        assertEquals(audio, candidates.verify(VideoQuality("audio_only")) { it == audio.url })
        assertEquals(listOf(audio), candidates.available())
        assertNull(resolveAudioModeRestoreQuality(null, candidates.available()))
        assertNull(candidates.verify(null) { false })
        assertEquals(listOf(audio), candidates.available())
        assertEquals(lower, candidates.verify(null) { it == lower.url })
        assertEquals(lower, resolveAudioModeRestoreQuality(null, candidates.available()))
    }
}
