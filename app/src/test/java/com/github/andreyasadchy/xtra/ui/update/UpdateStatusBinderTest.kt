package com.github.andreyasadchy.xtra.ui.update

import android.app.DownloadManager
import com.github.andreyasadchy.xtra.ui.update.UpdateStatusBinder.RateLine
import com.github.andreyasadchy.xtra.util.updater.DownloadProgress
import org.junit.Assert.assertEquals
import org.junit.Test

class UpdateStatusBinderTest {
    @Test fun speedAppearsOnlyDuringAMeasuredTransfer() {
        val start = DownloadProgress(0, 100)
        val running = DownloadManager.STATUS_RUNNING
        assertEquals(RateLine.HIDDEN, UpdateStatusBinder.rateLineFor(start, running))
        assertEquals(RateLine.HIDDEN, UpdateStatusBinder.rateLineFor(start.copy(stalled = true, bytesPerSecond = 10), running))
        assertEquals(RateLine.SPEED, UpdateStatusBinder.rateLineFor(start.copy(bytesPerSecond = 10), running))
    }
}
