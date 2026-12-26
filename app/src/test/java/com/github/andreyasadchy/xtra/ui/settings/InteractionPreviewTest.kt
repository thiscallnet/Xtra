package com.github.andreyasadchy.xtra.ui.settings

import com.github.andreyasadchy.xtra.ui.download.estimatedVideoBytes
import com.github.andreyasadchy.xtra.ui.player.SwipeControlAction
import com.github.andreyasadchy.xtra.ui.player.SwipeControlOrientation
import com.github.andreyasadchy.xtra.ui.player.SwipeControlsSettings
import com.github.andreyasadchy.xtra.ui.saved.filters.filterValues
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InteractionPreviewTest {
    @Test
    fun skipPreviewClampsToTimelineAndUsesEachDirection() {
        assertEquals(0, previewSeek(5, -10))
        assertEquals(790, previewSeek(760, 30))
        assertEquals(1500, previewSeek(1490, 60))
    }

    @Test
    fun unsuccessfulTransfersPreserveInstalledModelsAndIndependentRequests() {
        val pending = LanguageState(setOf("sk", "cs"), pending = setOf("sk", "fr", "it"))
        val result = pending.completed("sk", remove = true, success = false)
            .completed("fr", remove = false, success = true)
            .completed("it", remove = false, success = false)
        assertEquals(setOf("sk", "cs", "fr"), result.installed)
        assertEquals(setOf("sk", "it"), result.failed)
        assertEquals(emptySet<String>(), result.pending)
        val retried = result.completed("sk", remove = true, success = true)
        assertEquals(setOf("cs", "fr"), retried.installed)
        assertEquals(setOf("it"), retried.failed)
    }

    @Test
    fun removedFiltersOverrideRememberedDefaultsWithAnEmptyArray() {
        assertEquals(emptyList<String>(), null.filterValues().toList())
        assertEquals(listOf("en", "sk"), "en,sk".filterValues().toList())
    }

    @Test
    fun sizeUsesOnlyKnownPositiveBitratesAndSelectedMilliseconds() {
        assertNull(estimatedVideoBytes(1000, null))
        assertNull(estimatedVideoBytes(1000, -1))
        assertNull(estimatedVideoBytes(0, 100000))
        assertEquals(12_000_000L, estimatedVideoBytes(600_000, 160_000))
        assertEquals(750_000L, estimatedVideoBytes(1500, 4_000_000))
    }

    private val controls = SwipeControlsSettings(
        true, SwipeControlOrientation.BOTH, SwipeControlAction.BRIGHTNESS,
        SwipeControlAction.VOLUME, SwipeControlAction.SPEED, 37, 30, 50, 50, 50, 0.1f, true,
    )

    @Test
    fun previewRespectsPriorityAndNativeCenter() {
        assertEquals(SwipeControlAction.SPEED, controls.actionAt(2f, 29f, 100, 100))
        assertEquals(SwipeControlAction.BRIGHTNESS, controls.actionAt(37f, 30f, 100, 100))
        assertEquals(SwipeControlAction.OFF, controls.actionAt(40f, 40f, 100, 100))
        assertEquals(SwipeControlAction.VOLUME, controls.actionAt(63f, 40f, 100, 100))
    }

    @Test
    fun previewMatchesSensitivityClampingAndStepDirection() {
        val settings = controls.copy(brightnessSensitivity = 100, volumeSensitivity = 100)
        assertEquals(0.6f, settings.valueAt(SwipeControlAction.BRIGHTNESS, 0.5f, 20f, 100), 0.001f)
        assertEquals(0.9f, settings.valueAt(SwipeControlAction.VOLUME, 0.5f, 20f, 100), 0.001f)
        assertEquals(0f, settings.valueAt(SwipeControlAction.VOLUME, 0.5f, -100f, 100), 0f)
        assertEquals(0.8f, settings.valueAt(SwipeControlAction.SPEED, 1f, -12f, 100), 0.001f)
        assertEquals(8f, settings.valueAt(SwipeControlAction.SPEED, 8f, 100f, 100), 0f)
    }
}
