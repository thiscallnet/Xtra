package com.github.andreyasadchy.xtra.ui.player

import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.core.view.isVisible
import androidx.media3.common.PlaybackException
import com.github.andreyasadchy.xtra.databinding.PlaybackTroubleshooterSheetBinding
import com.github.andreyasadchy.xtra.util.C

internal sealed class PlaybackTroubleshooterTrigger(val error: PlaybackException? = null) {
    class Buffering(val recentCount: Int, val sustainedMs: Long? = null) : PlaybackTroubleshooterTrigger()
    class RepeatedErrors(val count: Int, error: PlaybackException) : PlaybackTroubleshooterTrigger(error)
    class Recovering(val durationMs: Long, error: PlaybackException) : PlaybackTroubleshooterTrigger(error)

    fun isEnabled(preferences: SharedPreferences): Boolean =
        this !is Buffering || preferences.getBoolean(C.PLAYER_BUFFERING_POPUP, true)
}

internal fun PlaybackTroubleshooterSheetBinding.bindBufferingOptOut(
    trigger: PlaybackTroubleshooterTrigger,
    preferences: SharedPreferences,
    dismiss: () -> Unit,
) {
    val canOptOut = trigger is PlaybackTroubleshooterTrigger.Buffering
    dontShowAgain.isVisible = canOptOut
    if (!canOptOut) return
    dontShowAgain.setOnClickListener {
        preferences.edit { putBoolean(C.PLAYER_BUFFERING_POPUP, false) }
        dismiss()
    }
}
