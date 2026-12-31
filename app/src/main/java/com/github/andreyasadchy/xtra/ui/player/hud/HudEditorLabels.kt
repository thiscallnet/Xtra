package com.github.andreyasadchy.xtra.ui.player.hud

import androidx.annotation.StringRes
import com.github.andreyasadchy.xtra.R

@StringRes
internal fun HudElementId.editorLabel(playback: HudPlayback): Int = when (this) {
    HudElementId.STREAM_INFO -> R.string.settings_hud_stream_info
    HudElementId.TIMELINE -> R.string.settings_hud_playback_timeline
    HudElementId.TIME_STATUS -> R.string.settings_hud_time
    HudElementId.SEEK_BACK -> R.string.player_rewind
    HudElementId.PLAY_PAUSE -> R.string.settings_hud_play_pause
    HudElementId.SEEK_FORWARD -> R.string.forward
    HudElementId.FOLLOW -> R.string.user_card_follow
    HudElementId.QUALITY -> R.string.player_quality
    HudElementId.ASPECT_RATIO -> R.string.aspect_ratio
    HudElementId.VOLUME -> R.string.player_volume
    HudElementId.CLIP -> R.string.player_clip
    HudElementId.CAPTIONS -> if (playback == HudPlayback.LIVE) R.string.preview_caption_title else R.string.subtitles
    HudElementId.CHAT -> R.string.chat
    HudElementId.FULLSCREEN -> R.string.fullscreen
    HudElementId.MORE -> R.string.more_options
    HudElementId.INTERACTION_LOCK -> R.string.settings_hud_lock
    HudElementId.MINIMIZE -> R.string.minimize
    HudElementId.DOWNLOAD -> R.string.download
    HudElementId.SPEED -> R.string.player_playback_speed
    HudElementId.CHAPTERS -> R.string.chapters
    HudElementId.RESTART -> R.string.player_restart
    HudElementId.GO_LIVE -> R.string.player_seek_live
    HudElementId.AUDIO_MODE -> R.string.audio_only
    HudElementId.AUDIO_COMPRESSOR -> R.string.audio_compressor
    HudElementId.CHAT_INPUT -> R.string.chat_input_toggle
    HudElementId.SLEEP_TIMER -> R.string.player_sleep_timer
    HudElementId.CAST -> R.string.player_cast_to_device
}
