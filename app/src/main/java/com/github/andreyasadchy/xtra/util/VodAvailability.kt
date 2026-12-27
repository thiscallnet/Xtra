package com.github.andreyasadchy.xtra.util

internal enum class VodAvailability { RESTRICTED, UNAVAILABLE }

internal fun vodAvailability(status: Int): VodAvailability? = when (status) {
    401, 403 -> VodAvailability.RESTRICTED
    404, 410 -> VodAvailability.UNAVAILABLE
    else -> null
}
