package com.github.andreyasadchy.xtra.ui.settings

import com.github.andreyasadchy.xtra.model.ui.SettingsDragListItem

private const val DEFAULT_SPEEDS = "0.25,0.5,0.75,1.0,1.25,1.5,1.75,2.0,3.0,4.0,8.0"

internal fun parsePlaybackSpeed(text: String): Double? =
    text.replace(',', '.').toDoubleOrNull()?.takeIf { it.toFloat() > 0f && it <= 16.0 }

internal fun playbackSpeedLabels(stored: String?): List<String> {
    if (stored == null) return DEFAULT_SPEEDS.split(',')
    return stored.lineSequence().mapNotNull { parsePlaybackSpeed(it)?.toString() }
        .toList().ifEmpty { listOf("1.0") }
}

internal fun List<String>.indexOfPlaybackSpeed(speed: Float): Int {
    // Older settings can store more precision than Media3. Prefer an exact label if two rows round alike.
    val exact = indexOf(speed.toString())
    return if (exact >= 0) exact else indexOfFirst { parsePlaybackSpeed(it)?.toFloat() == speed }
}

internal fun speedOptionItems(stored: String?): MutableList<SettingsDragListItem> {
    val items = (stored ?: DEFAULT_SPEEDS).split(',').mapNotNull { entry ->
        val speed = parsePlaybackSpeed(entry.substringBefore(':')) ?: return@mapNotNull null
        val flag = entry.substringAfter(':', "1")
        SettingsDragListItem(
            key = speed.toString(),
            text = "${speed}×",
            default = false,
            enabled = flag == "1" || flag.equals("true", ignoreCase = true),
        )
    }.distinctBy { it.key }.toMutableList()
    // Older versions allowed saving every option as hidden. Keep the custom order.
    if (items.none { it.enabled }) {
        val normal = items.find { it.key == "1.0" }
        if (normal != null) normal.enabled = true
        else items.add(SettingsDragListItem("1.0", "1.0×", default = false, enabled = true))
    }
    return items
}

internal fun serializeSpeedOptions(items: List<SettingsDragListItem>): String =
    items.joinToString(",") { "${it.key}:${if (it.enabled) "1" else "0"}" }
