package com.github.andreyasadchy.xtra.ui.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import com.github.andreyasadchy.xtra.model.VideoQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SmoothHlsQualitySelectionTest {

    @Test
    fun missingLabelsUsePlayableDimensions() {
        assertEquals("1080p60", videoRenditionName(1080, 59.94f))
        assertEquals("720p", videoRenditionName(720, 29.97f))
        assertEquals("360p", videoRenditionName(360, Format.NO_VALUE.toFloat()))
        assertEquals(null, videoRenditionName(Format.NO_VALUE, 60f))
    }

    @Test
    fun trackFallbackOnlyOffersDistinctSupportedVideoAndSelectsTheRightBitrate() {
        fun video(rate: Int) = Format.Builder().setSampleMimeType("video/avc")
            .setHeight(720).setWidth(1280).setFrameRate(59.94f).setAverageBitrate(rate).build()
        val group = Tracks.Group(
            TrackGroup(video(1000000), video(1000000), video(2000000), video(3000000)),
            true,
            intArrayOf(C.FORMAT_HANDLED, C.FORMAT_HANDLED, C.FORMAT_HANDLED, C.FORMAT_UNSUPPORTED_TYPE),
            booleanArrayOf(true, false, false, false),
        )
        val tracks = Tracks(listOf(group))
        val rows = liveTrackQualities(tracks)
        assertEquals(listOf(1000000, 2000000), rows.map { it.bitrate })
        assertEquals(listOf("720p60", "720p60"), rows.map { it.name })
        assertEquals(listOf(null, null), rows.map { it.url })
        assertEquals(listOf(2), videoQualityTrackOverride(tracks, rows.last())?.trackIndices)
        assertEquals(emptyList<VideoQuality>(), liveTrackQualities(Tracks.EMPTY))
    }

    @Test
    fun unknownBitrateIsNotAWildcardAndTrackChangesIgnoreSelection() {
        fun tracks(rate: Int, firstSelected: Boolean): Tracks {
            fun video(bitrate: Int) = Format.Builder().setSampleMimeType("video/avc")
                .setHeight(720).setFrameRate(60f).setAverageBitrate(bitrate).build()
            return Tracks(listOf(Tracks.Group(
                TrackGroup(video(Format.NO_VALUE), video(rate)), true,
                intArrayOf(C.FORMAT_HANDLED, C.FORMAT_HANDLED),
                booleanArrayOf(firstSelected, !firstSelected),
            )))
        }
        val original = tracks(2_000_000, false)
        val rows = liveTrackQualities(original)
        assertEquals(2, rows.size)
        assertEquals(listOf(0), videoQualityTrackOverride(original, rows.first())?.trackIndices)
        assertEquals(listOf(1), videoQualityTrackOverride(original, rows.last())?.trackIndices)
        assertEquals(rows.trackRows(), liveTrackQualities(tracks(2_000_000, true)).trackRows())
        assertFalse(rows.trackRows() == liveTrackQualities(tracks(3_000_000, false)).trackRows())
    }

    @Test
    fun sameSourceDropsVideoChoicesOnlyWhenAudioAloneIsConfirmed() {
        fun selected(format: Format) = Tracks.Group(
            TrackGroup(format), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(true),
        )
        val audio = selected(Format.Builder().setSampleMimeType("audio/mp4a-latm").build())
        val video = selected(format("avc1.4D401F").buildUpon().setSampleMimeType("video/avc").build())
        val both = Tracks(listOf(video, audio))
        val prior = liveTrackQualities(both).trackRows()
        assertEquals(1, prior.size)
        val unknownSize = selected(Format.Builder().setSampleMimeType("video/avc").build())
        assertEquals(null, changedLiveTrackQualities(Tracks(listOf(unknownSize, audio)), prior, true, false))
        val audioOnly = Tracks(listOf(audio))
        assertEquals(null, changedLiveTrackQualities(Tracks.EMPTY, prior, true, false))
        assertEquals(null, changedLiveTrackQualities(audioOnly, prior, false, false))
        assertEquals(null, changedLiveTrackQualities(audioOnly, prior, true, true))
        val removed = requireNotNull(changedLiveTrackQualities(audioOnly, prior, true, false))
        assertEquals(emptyList<VideoQuality>(), removed)
        assertEquals(prior, changedLiveTrackQualities(both, removed.trackRows(), true, false)?.trackRows())
    }

    @Test
    fun codecProfilesRemainDistinct() {
        assertFalse(
            desired(codecs = "avc1.4D401F,mp4a.40.2")
                .matches(format(codecs = "avc1.640020")),
        )
    }

    @Test
    fun resumptionRestoresManualQualityMetadata() {
        listOf(
            VideoQuality("720p60", "avc1.4D401F,mp4a.40.2", 3_400_000),
            VideoQuality("source", "avc1.4D401F,mp4a.40.2", 9_000_000),
        ).forEach { quality ->
            assertEquals(
                DesiredHlsQuality(quality.name!!, quality.bitrate, quality.codecs),
                resumptionHlsQuality(quality),
            )
        }
    }

    private fun desired(
        codecs: String,
        bitrate: Int = 500_000,
    ) = DesiredHlsQuality("160p", bitrate, codecs)

    private fun format(
        codecs: String?,
        bitrate: Int = 230_000,
    ) = Format.Builder()
        .setLabel("160p")
        .setWidth(284)
        .setHeight(160)
        .setFrameRate(30f)
        .setAverageBitrate(bitrate)
        .setCodecs(codecs)
        .build()
}
