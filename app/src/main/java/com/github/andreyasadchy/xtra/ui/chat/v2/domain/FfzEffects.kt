package com.github.andreyasadchy.xtra.ui.chat.v2.domain

/** FFZ modifier_flags from /v1/set/global. Hidden modifiers transform the preceding image. */
internal object FfzEffects {
    const val HIDDEN = 1
    const val FLIP_X = 1 shl 1
    const val FLIP_Y = 1 shl 2
    const val WIDE = 1 shl 3
    const val SLIDE = 1 shl 4
    const val ARRIVE = 1 shl 5
    const val LEAVE = 1 shl 6
    const val SPIN = 1 shl 7
    const val RAINBOW = 1 shl 11
    const val RED = 1 shl 12
    const val SHAKE = 1 shl 13
    const val CURSED = 1 shl 14
    const val JAM = 1 shl 15
    const val BOUNCE = 1 shl 16
    const val MOTION = SLIDE or ARRIVE or LEAVE or SPIN or RAINBOW or SHAKE or JAM or BOUNCE
    const val SUPPORTED = MOTION or RED or CURSED or FLIP_X or FLIP_Y or WIDE

    // Older catalog snapshots stored FFZ ids but discarded the flags.
    fun legacyFlags(id: String): Int = when (id) {
        "720508" -> HIDDEN or FLIP_X
        "720509" -> HIDDEN or FLIP_Y
        "723890" -> HIDDEN or WIDE
        "720729" -> HIDDEN or CURSED
        else -> 0
    }
}
