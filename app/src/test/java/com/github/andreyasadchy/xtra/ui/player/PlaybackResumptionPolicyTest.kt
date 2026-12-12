package com.github.andreyasadchy.xtra.ui.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackResumptionPolicyTest {

    @Test
    fun `metadata query does not restore service state`() {
        assertFalse(shouldRestoreServiceState(isForPlay = false, mediaItemAvailable = true))
        assertFalse(shouldRestoreServiceState(isForPlay = false, mediaItemAvailable = false))
    }

    @Test
    fun `real play restores only when media item was created`() {
        assertTrue(shouldRestoreServiceState(isForPlay = true, mediaItemAvailable = true))
        assertFalse(shouldRestoreServiceState(isForPlay = true, mediaItemAvailable = false))
    }
}
