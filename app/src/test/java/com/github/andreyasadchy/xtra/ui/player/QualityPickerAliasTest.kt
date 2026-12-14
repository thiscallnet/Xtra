package com.github.andreyasadchy.xtra.ui.player

import com.github.andreyasadchy.xtra.model.VideoQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QualityPickerAliasTest {
    private fun rows(vararg names: String) = names.map { it to VideoQuality(name = it, codecs = "avc1.42") }

    @Test fun restoredResolutionCanSelectItsOnlyCompatibleFrameRate() {
        val selected = VideoQuality(name = "160p", codecs = "avc1.64", frameRate = 29.97f)
        assertEquals(2, uniqueFrameRateRow(selected, rows("Auto", "360p30", "160p30"))?.index)
        assertNull(uniqueFrameRateRow(selected, rows("160p60")))
        assertNull(uniqueFrameRateRow(VideoQuality("160p", "av01"), rows("160p30")))
    }

    @Test fun ambiguousAndSpecialChoicesAreNeverGuessed() {
        val selected = VideoQuality("160p")
        assertNull(uniqueFrameRateRow(selected, rows("160p30", "160p60")))
        assertNull(uniqueFrameRateRow(selected, rows("160p30", "160p30")))
        assertNull(uniqueFrameRateRow(selected, rows("160p", "160p30")))
        assertNull(uniqueFrameRateRow(VideoQuality("Auto"), rows("160p30")))
        assertNull(uniqueFrameRateRow(VideoQuality("160p60"), rows("160p30")))
    }
}
