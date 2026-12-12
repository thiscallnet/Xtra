package com.github.andreyasadchy.xtra.util.coil

import coil3.Extras

internal enum class EmoteTraffic {
    CHAT, PICKER, PREVIEW;

    companion object {
        val key = Extras.Key<EmoteTraffic?>(null)
    }
}
