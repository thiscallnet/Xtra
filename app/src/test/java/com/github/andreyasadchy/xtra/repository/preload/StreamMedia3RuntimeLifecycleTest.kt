package com.github.andreyasadchy.xtra.repository.preload

import androidx.media3.common.MediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamMedia3RuntimeLifecycleTest {
    @Test
    fun backgroundCleanupPreservesManagerOwnedByPrimaryPlayback() {
        assertFalse(shouldResetPreloadManager(hasPrimaryPlaybackPlayer = true))
    }

    @Test
    fun protectedReplacementWaitsUntilTheOldPrimarySourceIsReleased() {
        val ownership = StreamMedia3PlaybackOwnership()
        val oldSource = MediaItem.Builder().setMediaId("old").build()
        val replacement = MediaItem.Builder().setMediaId("replacement").build()
        val entries = StreamMedia3PreloadEntries<MediaItem>().apply {
            this["channel"] = oldSource
        }
        val plan = StreamMediaPreloadPlan.reconcile(
            existing = listOf(MediaPreloadPlanEntry("channel", "old-url", rank = 0)),
            candidates = listOf(MediaPreloadPlanEntry("channel", "new-url", rank = 1)),
        )

        assertEquals(listOf("old-url"), plan.removed.map { it.url })
        assertEquals(listOf("new-url"), plan.added.map { it.url })

        ownership.setPrimaryMediaItem(oldSource)

        assertFalse(
            entries.replaceUnlessProtected("channel", replacement) {
                shouldDeferProtectedPreloadReplacement(it, ownership)
            }
        )
        assertTrue(entries["channel"] === oldSource)

        ownership.setPrimaryMediaItem(null)

        assertTrue(
            entries.replaceUnlessProtected("channel", replacement) {
                shouldDeferProtectedPreloadReplacement(it, ownership)
            }
        )
        assertTrue(entries["channel"] === replacement)
    }
}
