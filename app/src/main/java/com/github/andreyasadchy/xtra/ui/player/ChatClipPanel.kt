package com.github.andreyasadchy.xtra.ui.player

internal data class ClipPanelSize(val width: Int, val height: Int, val replayWidth: Int)

internal fun clipPanelSize(
    width: Int,
    height: Int,
    header: Int,
    portrait: Boolean,
    replay: Boolean,
    chatPercent: Int,
): ClipPanelSize {
    val maxVideoHeight = (height - header).coerceAtLeast(0)
    // Keep at least two header heights for legible chat on compact landscape displays.
    val side = if (replay && !portrait) {
        (landscapeChatWidthForAvailableWidth(width, chatPercent) / 2).coerceIn(minOf(header * 2, width / 4), width / 4)
    } else 0
    val videoWidth = minOf((width * 0.9f).toInt() - side, (maxVideoHeight * 0.9f * 16 / 9).toInt()).coerceAtLeast(0)
    val videoHeight = (videoWidth / (16f / 9f)).toInt()
    val below = if (replay && portrait) (maxVideoHeight - videoHeight) / 2 else 0
    // On letterboxed phones the chat column can squeeze the video below the height
    // needed for the HUD and timeline. Keep their touch targets clear of one another.
    val bodyHeight = if (side > 0) {
        videoHeight.coerceAtLeast(header * 4).coerceAtMost(maxVideoHeight)
    } else videoHeight + below
    return ClipPanelSize(videoWidth + side, header + bodyHeight, side)
}

internal fun clipPosition(offset: Float, travel: Int): Float =
    if (travel > 0) (offset / travel).coerceIn(0f, 1f) else 0.5f
