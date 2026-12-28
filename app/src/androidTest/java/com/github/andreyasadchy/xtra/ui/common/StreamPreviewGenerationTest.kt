package com.github.andreyasadchy.xtra.ui.common

import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.XtraApp
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@UnstableApi
@RunWith(AndroidJUnit4::class)
class StreamPreviewGenerationTest {
    @Test
    fun invalidationReplacesOnlyTheCachedPlayerEvenWithUnchangedPreferences() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val app = instrumentation.targetContext.applicationContext as XtraApp
            val runtime = app.xtraModule.streamMedia3Runtime
            val previews = app.xtraModule.streamPreviewCoordinator
            val independent = runtime.buildPreviewPlayer(app, TrackSelectionParameters.Builder(app).build())
            try {
                val original = previews.ensureSharedPreviewPlayer()
                assertSame(original, previews.ensureSharedPreviewPlayer())
                assertTrue(runtime.isCurrentPreviewPlayer(independent))

                runtime.invalidateConfiguration()
                assertFalse(runtime.isCurrentPreviewPlayer(original))
                val replacement = previews.ensureSharedPreviewPlayer()
                assertNotSame(original, replacement)
                assertSame(replacement, previews.ensureSharedPreviewPlayer())
                assertTrue(runtime.isCurrentPreviewPlayer(replacement))
                assertFalse(runtime.isCurrentPreviewPlayer(independent))
                assertFalse(replacement.isReleased)
                assertTrue(original.isReleased)
                assertFalse(independent.isReleased)
            } finally {
                independent.release()
                previews.onAppBackground()
                runtime.invalidateConfiguration()
            }
        }
    }
}
