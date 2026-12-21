package com.github.andreyasadchy.xtra.ui.discover

import com.github.andreyasadchy.xtra.ui.common.SectionStatus
import org.junit.Assert.*
import org.junit.Test

class DiscoverSectionTest {
    private val loading = DiscoverSectionState(emptyList<String>(), refreshing = true)

    @Test fun firstLoadHasNoRetryOrStaleStatus() {
        assertTrue(loading.isLoading())
        assertNull(loading.status())
        assertNull(loading.copy(error = Exception()).status())
    }

    @Test fun refreshKeepsVisibleResultsInPlaceEvenAfterAnError() {
        val section = loading.copy(data = listOf("channel"), hasLoadedOnce = true, error = Exception())
        assertFalse(section.isLoading())
        assertNull(section.status())
        assertEquals(SectionStatus(false, true), section.copy(refreshing = false).status())
    }

    @Test fun refreshingAnEmptySuccessShowsProgressUntilItSettles() {
        val section = loading.copy(hasLoadedOnce = true)
        assertFalse(section.isLoading())
        assertEquals(SectionStatus(true), section.status())
        assertNull(section.copy(refreshing = false).status())
        assertNull(section.copy(data = listOf("channel")).status())
    }

    @Test fun retryWithNoResultsStillShowsProgress() {
        val retry = loading.copy(hasLoadedOnce = true, error = Exception())
        assertFalse(retry.isLoading())
        assertEquals(SectionStatus(true), retry.status())
        assertEquals(SectionStatus(false), retry.copy(refreshing = false).status())
    }
}
