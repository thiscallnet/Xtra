package com.github.andreyasadchy.xtra.ui.player

internal fun isVideoCompleted(positionMs: Long?, durationSeconds: Int?): Boolean =
    positionMs != null && durationSeconds != null && durationSeconds > 0 && positionMs >= durationSeconds * 1000L

internal fun resolveVideoResumePosition(
    remoteMs: Long?,
    localMs: Long?,
    restoredMs: Long?,
    durationSeconds: Int,
): Long {
    val position = remoteMs ?: localMs ?: restoredMs ?: 0L
    // A fresh tap can arrive before the list has loaded the completion flag.
    // Restoring an existing player keeps its original position rules.
    return if (restoredMs == null && isVideoCompleted(position, durationSeconds)) 0L else position
}
