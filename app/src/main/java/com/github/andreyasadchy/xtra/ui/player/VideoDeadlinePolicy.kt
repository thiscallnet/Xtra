package com.github.andreyasadchy.xtra.ui.player

/** Cap the experimental retry interval at two normal Media3 playing polls.
 * Earlier requests, including immediate retries and synchronous fallback, pass through.
 */
internal enum class VideoDeadlinePolicy {
    DEFAULT, MEDIA3, BOUNDED;

    fun intervalUs(requestUs: Long, started: Boolean): Long =
        if (this == BOUNDED && started) minOf(requestUs, 20_000L) else requestUs
}
