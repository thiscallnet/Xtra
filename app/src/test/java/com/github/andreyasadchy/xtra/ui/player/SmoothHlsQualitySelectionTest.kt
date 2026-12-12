package com.github.andreyasadchy.xtra.ui.player

import androidx.media3.common.Format
import com.github.andreyasadchy.xtra.model.VideoQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SmoothHlsQualitySelectionTest {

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
