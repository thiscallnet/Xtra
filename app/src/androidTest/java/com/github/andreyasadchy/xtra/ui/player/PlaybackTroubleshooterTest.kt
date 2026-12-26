package com.github.andreyasadchy.xtra.ui.player

import android.annotation.SuppressLint
import android.content.Context
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import androidx.media3.common.PlaybackException
import androidx.preference.PreferenceManager
import androidx.preference.SwitchPreferenceCompat
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.PlaybackTroubleshooterSheetBinding
import com.github.andreyasadchy.xtra.util.C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackTroubleshooterTest {
    @SuppressLint("RestrictedApi")
    @Test
    fun optOutAndPlaybackSwitchShareOnlyTheBufferingPreference() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = ContextThemeWrapper(instrumentation.targetContext, R.style.DarkTheme)
        val name = "buffering-popup-${System.nanoTime()}"
        val preferences = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        try {
            instrumentation.runOnMainSync {
                fun playbackSwitch(): SwitchPreferenceCompat {
                    val manager = PreferenceManager(context).apply { sharedPreferencesName = name }
                    return requireNotNull(manager.inflateFromResource(context, R.xml.playback_preferences, null)
                        .findPreference<SwitchPreferenceCompat>(C.PLAYER_BUFFERING_POPUP))
                }

                val repeated = PlaybackTroubleshooterTrigger.Buffering(3)
                val prolonged = PlaybackTroubleshooterTrigger.Buffering(0, 15_000L)
                assertTrue(repeated.isEnabled(preferences))
                assertTrue(prolonged.isEnabled(preferences))
                assertTrue(playbackSwitch().isChecked)

                val inflater = LayoutInflater.from(context)
                for (trigger in listOf(repeated, prolonged)) {
                    val sheet = PlaybackTroubleshooterSheetBinding.inflate(inflater)
                    var dismissed = false
                    sheet.bindBufferingOptOut(trigger, preferences) { dismissed = true }
                    assertEquals(View.VISIBLE, sheet.dontShowAgain.visibility)
                    assertTrue(sheet.dontShowAgain.performClick())
                    assertTrue(dismissed)
                    assertFalse(repeated.isEnabled(preferences))
                    assertFalse(prolonged.isEnabled(preferences))

                    val error = PlaybackException("test", null, PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
                    for (failure in listOf(
                        PlaybackTroubleshooterTrigger.RepeatedErrors(3, error),
                        PlaybackTroubleshooterTrigger.Recovering(15_000L, error),
                    )) {
                        assertTrue(failure.isEnabled(preferences))
                        val errorSheet = PlaybackTroubleshooterSheetBinding.inflate(inflater)
                        errorSheet.bindBufferingOptOut(failure, preferences) { error("Unexpected dismissal") }
                        assertEquals(View.GONE, errorSheet.dontShowAgain.visibility)
                    }

                    val setting = playbackSwitch()
                    assertFalse(setting.isChecked)
                    setting.isChecked = true
                    assertTrue(repeated.isEnabled(preferences))
                    assertTrue(prolonged.isEnabled(preferences))
                }
            }
        } finally {
            context.deleteSharedPreferences(name)
        }
    }
}
