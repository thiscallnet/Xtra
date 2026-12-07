package com.github.andreyasadchy.xtra.ui.player

import android.content.SharedPreferences
import androidx.core.content.edit
import com.github.andreyasadchy.xtra.util.C

internal object ChatVisibilityPreferences {
    fun keyFor(isPortrait: Boolean): String =
        if (isPortrait) C.KEY_CHAT_OPENED_PORTRAIT else C.KEY_CHAT_OPENED_LANDSCAPE

    fun isOpen(preferences: SharedPreferences, isPortrait: Boolean): Boolean {
        val legacyLandscapeDefault = preferences.getBoolean(C.KEY_CHAT_OPENED, true)
        val defaultValue = if (isPortrait) true else legacyLandscapeDefault
        return preferences.getBoolean(keyFor(isPortrait), defaultValue)
    }

    fun setOpen(preferences: SharedPreferences, isPortrait: Boolean, isOpen: Boolean) {
        preferences.edit { putBoolean(keyFor(isPortrait), isOpen) }
    }
}
