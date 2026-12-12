package com.github.andreyasadchy.xtra.util.coil

import coil3.Extras
import kotlinx.coroutines.delay

internal enum class EmoteTraffic {
    CHAT, PICKER, PICKER_ANIMATION, PREVIEW;

    // Only on a network miss. A recycled cell cancels this delay before opening a connection.
    suspend fun awaitVisibleCell() {
        if (this == PICKER_ANIMATION) delay(90)
    }

    companion object {
        val key = Extras.Key<EmoteTraffic?>(null)
    }
}
