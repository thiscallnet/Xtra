package com.github.andreyasadchy.xtra.ui.download

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class DownloadActionTest {
    @Test fun actionsAreUniquePerRecordingAndStableAcrossProgressUpdates() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val video = VideoDownloadService::class.java
        val live = StreamDownloadService::class.java
        val stop = VideoDownloadService.INTENT_STOP
        val first = context.downloadAction(video, -101, stop)
        val second = context.downloadAction(video, -102, stop)
        val stream = context.downloadAction(live, -101, stop)
        val other = context.downloadAction(video, -101, "test.pause")
        try {
            assertNotEquals(first, second)
            assertNotEquals(first, stream)
            assertNotEquals(first, other)
            assertEquals(first, context.downloadAction(video, -101, stop))
        } finally {
            listOf(first, second, stream, other).forEach { it.cancel() }
        }
    }
}
