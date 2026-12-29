package com.github.andreyasadchy.xtra.ui.settings

import com.github.andreyasadchy.xtra.model.ui.SettingsSearchItem
import java.text.Normalizer
import java.util.Locale

internal val searchAliases = mapOf(
    "customize_hud" to "player layout toolbar icons buttons position move resize template timer fullscreen lock controls",
    "player_picture_in_picture" to "pip floating window mini player popup",
    "settings_background_playback" to "audio only screen off lock screen music",
    "player_live_target_offset" to "low latency stream delay lag",
    "player_buffering_popup" to "stream buffered troubleshooting warning dialog",
    "player_live_rewind" to "dvr timeshift replay go back",
    "player_fast_rewind" to "back buffer memory ram seek skip back vod",
    "player_video_delay_ms" to "lip sync av sync bluetooth headphones",
    "player_audio_delay_ms" to "lip sync av sync bluetooth headphones sound",
    "live_caption_page" to "cc subtitles closed captions speech to text",
    "player_use_videopositions" to "vod resume continue watching history",
    "player_doubletap" to "double tap skip seek",
    "player_swipe_controls" to "swipe volume brightness speed zones",
    "chat_enable_stv" to "7tv seven tv",
    "chat_enable_bttv" to "better twitch tv betterttv",
    "chat_enable_ffz" to "frankerfacez",
    "chat_text_size" to "font size bigger smaller",
    "chat_points_collect" to "channel points bonus automatic claim",
    "chat_remember_dismissed_pinned_messages" to "unpin hide pinned messages",
    "chat_translate" to "translation translator",
    "chat_profile_popout_gesture" to "long press hold user card",
    "settings_theme_mode" to "night mode dark light amoled oled black",
    "settings_device_colors" to "material you dynamic colors colours",
    "app_language_page" to "locale translation",
    "app_cached_images_page" to "storage clear cache disk space",
    "app_backup_page" to "import export transfer preferences",
    "app_updates_page" to "apk releases changelog",
    "account_action" to "login logout log in log out sign in sign out",
    "diagnostics_page" to "logs bug report troubleshooting",
)

private val accents = Regex("[\\u0300-\\u036f\\u064b-\\u065f]")
private val separators = Regex("[^\\p{L}\\p{N}\\p{M}]+")
private fun String.normalized(): String = Normalizer.normalize(lowercase(Locale.ROOT), Normalizer.Form.NFKD)
    .replace(accents, "").replace('ł', 'l').replace('ı', 'i').replace("ß", "ss")
    .replace(separators, " ").trim()

/** Built off the UI thread, once per settings snapshot. Preserve screen order for ties. */
internal class SettingsSearchIndex(items: List<SettingsSearchItem>) {
    private class Entry(val item: SettingsSearchItem) {
        val title = item.title?.toString().orEmpty().normalized()
        val fields = listOf(
            title,
            listOfNotNull(item.summary, item.value).joinToString(" ").normalized(),
            item.keywords.joinToString(" ").normalized(),
            listOfNotNull(item.location, item.key).joinToString(" ").normalized(),
        )

        fun rank(query: String, words: List<String>): Int {
            if (title == query) return 0
            if (title.contains(query)) return 1
            var rank = 2
            for (word in words) {
                val field = fields.indexOfFirst { word in it }
                if (field == -1) return -1
                rank = maxOf(rank, field + 2)
            }
            return rank
        }
    }

    private val entries = items.map(::Entry)

    private var lastQuery = ""
    private var matches = entries
    private var ranked: List<SettingsSearchItem> = emptyList()

    fun search(text: String): List<SettingsSearchItem> {
        val query = text.normalized()
        if (query == lastQuery) return ranked
        if (query.isEmpty()) {
            lastQuery = ""
            matches = entries
            ranked = emptyList()
            return ranked
        }

        // Extending a normalized query can only narrow the matches. Keep them in
        // screen order because a better title match can become a tie on the next key.
        val candidates = if (query.startsWith(lastQuery)) matches else entries
        val words = query.split(' ').distinct()
        val results = List(6) { mutableListOf<SettingsSearchItem>() }
        matches = candidates.filter { entry ->
            val rank = entry.rank(query, words)
            if (rank >= 0) results[rank].add(entry.item)
            rank >= 0
        }
        lastQuery = query
        ranked = results.flatten()
        return ranked
    }
}
