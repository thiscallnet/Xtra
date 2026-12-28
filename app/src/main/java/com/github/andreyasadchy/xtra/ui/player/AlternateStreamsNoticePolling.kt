package com.github.andreyasadchy.xtra.ui.player

import android.content.SharedPreferences
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.isVaftEnabled
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged

/** Re-evaluate on in-player settings changes, including undo, without an idle timer. */
internal suspend fun pollAlternateStreamsNotice(preferences: SharedPreferences, check: suspend () -> Unit) {
    callbackFlow<Boolean> {
        fun refresh() {
            trySend(!preferences.isVaftEnabled() && !preferences.getBoolean(C.PLAYER_VAFT_AD_NOTICE_SEEN, false))
        }
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == C.PLAYER_VAFT_ENABLED || key == C.PLAYER_VAFT_AD_NOTICE_SEEN) refresh()
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        refresh()
        awaitClose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }.buffer(Channel.CONFLATED).distinctUntilChanged().collectLatest { eligible ->
        while (eligible) {
            check()
            delay(1_000L)
        }
    }
}
