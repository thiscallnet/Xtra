package com.github.andreyasadchy.xtra.ui.player

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Test

class VideoPacingTest {
    private val windows = mutableListOf<VideoPacing.Window>()
    private val pacing = VideoPacing { windows.add(it) }

    @Test fun slowRenderAndLateReadAreSeparateAndEndOfStreamIsExcluded() {
        pacing.record(100, 140, 400, 490)
        pacing.record(180, 185, 480, 470)
        pacing.record(200, 202, 500, C.TIME_END_OF_SOURCE)
        pacing.finish()
        assertEquals(VideoPacing.Window(200, 3, 80, 40, 2, -10L, 1), windows.single())
    }

    @Test fun gapsCrossWindowsButExcludeTimeStopped() {
        pacing.record(0, 10, 0, 30)
        pacing.record(2_000_000, 2_000_002, 40, 40)
        pacing.record(2_001_000, 2_001_001, 50, 80)
        pacing.finish()
        pacing.finish()
        pacing.record(9_000_000, 9_000_002, 60, C.TIME_END_OF_SOURCE)
        pacing.finish()
        assertEquals(3, windows.size)
        assertEquals(VideoPacing.Window(2_001_000, 1, 1000, 1, 1, 30L, 0), windows[1])
        assertEquals(VideoPacing.Window(9_000_000, 1, 0, 2, 0, null, 0), windows[2])
    }
}
