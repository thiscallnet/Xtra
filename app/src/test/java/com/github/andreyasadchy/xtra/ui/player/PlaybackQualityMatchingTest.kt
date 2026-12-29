package com.github.andreyasadchy.xtra.ui.player

import com.github.andreyasadchy.xtra.model.VideoQuality
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackQualityMatchingTest {
    private val selected = VideoQuality(
        name = "720p60",
        bitrate = 3000000,
        codecs = "avc1.640020, mp4a.40.2",
        url = "previous",
    )

    @Test
    fun acceptsRefreshedUrlWithDifferentCaseAndAnOverlappingCodec() {
        val refreshed = VideoQuality("720P60", "vp09, AVC1.640020", 3000000, "fresh")
        assertTrue(sameLogicalVideoQuality(selected, refreshed))
    }

    @Test
    fun missingMetadataIsAllowedButConflictingValuesAreNot() {
        assertTrue(sameLogicalVideoQuality(selected, VideoQuality("720p60")))
        assertFalse(sameLogicalVideoQuality(selected, VideoQuality("720p")))
        assertFalse(sameLogicalVideoQuality(selected, VideoQuality("720p60", bitrate = 4000000)))
        assertFalse(sameLogicalVideoQuality(selected, VideoQuality("720p60", codecs = "avc1.640021")))
    }
}
