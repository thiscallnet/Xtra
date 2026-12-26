package com.github.andreyasadchy.xtra.ui.settings

import android.content.Context
import android.content.SharedPreferences
import android.util.AttributeSet
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.PreferenceAlertPreviewBinding
import com.github.andreyasadchy.xtra.databinding.PreferenceSystemMediaPreviewBinding
import com.google.android.material.color.MaterialColors
import com.github.andreyasadchy.xtra.ui.player.captions.LiveCaptionOverlayView
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs

class CaptionPreviewPreference(context: Context, attrs: AttributeSet) : Preference(context, attrs) {
    init {
        layoutResource = R.layout.preference_caption_preview
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        val overlay = holder.itemView.findViewById<LiveCaptionOverlayView>(R.id.captionExample)
        // The overlay fits each line against its parent width, which is zero during the first bind.
        holder.itemView.doOnLayout {
            overlay.submitCaption(
                context.getString(R.string.settings_chat_preview_message) + "\n" +
                    context.getString(R.string.settings_chat_preview_notice),
                0L,
            )
        }
    }
}

abstract class MediaPreviewPreference(
    context: Context,
    attrs: AttributeSet,
    private val prefix: String,
) : Preference(context, attrs) {
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key.startsWith(prefix) || key == C.PLAYER_LIVE_REWIND) notifyChanged()
    }

    override fun onAttached() {
        super.onAttached()
        context.prefs().registerOnSharedPreferenceChangeListener(listener)
    }

    override fun onDetached() {
        context.prefs().unregisterOnSharedPreferenceChangeListener(listener)
        super.onDetached()
    }

}

/** Local sample only. Never builds a PendingIntent or requests notification permission. */
class AlertPreviewPreference(context: Context, attrs: AttributeSet) :
    MediaPreviewPreference(context, attrs, "live_notification_") {
    private var expanded = true
    init {
        layoutResource = R.layout.preference_alert_preview
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        val prefs = context.prefs()
        val rich = prefs.getBoolean(C.LIVE_NOTIFICATION_RICH_CONTENT, true)
        val game = context.getString(R.string.games).takeIf { !rich || prefs.getBoolean(C.LIVE_NOTIFICATION_SHOW_CATEGORY, true) }
        with(PreferenceAlertPreviewBinding.bind(holder.itemView)) {
            alertToggle.setText(if (expanded) R.string.alert_collapse else R.string.alert_expand)
            alertToggle.setOnClickListener {
                expanded = !expanded
                notifyChanged()
            }
            alertMeta.text = listOfNotNull(
                context.getString(R.string.settings_layout_preview),
                game,
                context.getString(R.string.settings_app_background_preview_viewers)
                    .takeIf { rich && prefs.getBoolean(C.LIVE_NOTIFICATION_SHOW_VIEWERS, false) },
            ).joinToString(" · ")
            alertTitle.text = context.getString(R.string.live_notification, "Mira")
            val avatar = rich && prefs.getBoolean(C.LIVE_NOTIFICATION_SHOW_AVATAR, true)
            alertTitle.setCompoundDrawablesRelativeWithIntrinsicBounds(if (avatar) R.drawable.preview_emote else 0, 0, 0, 0)
            alertDetail.text = when {
                !rich || prefs.getBoolean(C.LIVE_NOTIFICATION_SHOW_TITLE, true) ->
                    context.getString(R.string.settings_app_background_preview_stream_title)
                game != null -> context.getString(R.string.live_notification_streaming, game)
                else -> context.getString(R.string.live_notification_live_now)
            }
            alertPicture.imageTintList = null
            alertPicture.isVisible = expanded && rich && prefs.getBoolean(C.LIVE_NOTIFICATION_SHOW_PREVIEW, true)
            alertActions.text = listOfNotNull(
                context.getString(R.string.live_notification_watch).takeIf { prefs.getBoolean(C.LIVE_NOTIFICATION_WATCH_ACTION, true) },
                context.getString(R.string.live_notification_chat).takeIf { prefs.getBoolean(C.LIVE_NOTIFICATION_CHAT_ACTION, true) },
            ).joinToString("      ")
            alertActions.isVisible = expanded && alertActions.text.isNotEmpty()
        }
    }
}

/** Only illustrates metadata and available controls. No media session or playback commands. */
class SystemMediaPreviewPreference(context: Context, attrs: AttributeSet) :
    MediaPreviewPreference(context, attrs, "system_media_") {
    private var mode = R.id.liveExample

    init {
        layoutResource = R.layout.preference_system_media_preview
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        val prefs = context.prefs()
        with(PreferenceSystemMediaPreviewBinding.bind(holder.itemView)) {
            root.isVisible = prefs.getBoolean(C.SYSTEM_MEDIA_CONTROLS_ENABLED, true)
            val rewind = prefs.getBoolean(C.PLAYER_LIVE_REWIND, true)
            delayedExample.isVisible = rewind
            if (!rewind && mode == R.id.delayedExample) mode = R.id.liveExample
            mediaExamples.setOnCheckedStateChangeListener(null)
            mediaExamples.check(mode)
            mediaExamples.setOnCheckedStateChangeListener { _, ids ->
                ids.singleOrNull()?.let { mode = it; notifyChanged() }
            }
            val video = mode == R.id.videoExample
            val delayed = mode == R.id.delayedExample
            val title = context.getString(R.string.settings_app_background_preview_stream_title)
            val category = context.getString(R.string.games).takeIf { prefs.getBoolean(C.SYSTEM_MEDIA_SHOW_CATEGORY, true) }
            val channel = "MiraLoops"
            mediaTitle.text = if (video) title else channel
            val status = when {
                video -> channel
                delayed -> context.getString(R.string.system_media_behind_live, "2:00")
                else -> context.getString(R.string.player_live)
            }
            mediaDetail.text = listOfNotNull(status, category,
                title.takeIf { !video && prefs.getBoolean(C.SYSTEM_MEDIA_SHOW_TITLE, true) }
            ).joinToString(" · ")
            val artwork = prefs.getString(C.SYSTEM_MEDIA_ARTWORK_SOURCE, C.SYSTEM_MEDIA_ARTWORK_STREAM_PREVIEW)
            mediaArtwork.isVisible = artwork != C.SYSTEM_MEDIA_ARTWORK_NONE
            mediaArtwork.scaleType = if (artwork == C.SYSTEM_MEDIA_ARTWORK_STREAM_PREVIEW)
                ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.FIT_CENTER
            mediaArtwork.setImageResource(when (artwork) {
                C.SYSTEM_MEDIA_ARTWORK_STREAMER_AVATAR -> R.drawable.preview_emote
                C.SYSTEM_MEDIA_ARTWORK_CATEGORY -> R.drawable.ic_pref_gamepad
                else -> R.drawable.preview_ridge
            })
            val color = MaterialColors.getColor(root, androidx.appcompat.R.attr.colorPrimary)
            mediaArtwork.imageTintList = if (artwork == C.SYSTEM_MEDIA_ARTWORK_CATEGORY)
                android.content.res.ColorStateList.valueOf(color) else null
            mediaActions.removeAllViews()
            fun icon(image: Int, description: Int) {
                val height = (32 * context.resources.displayMetrics.density).toInt()
                mediaActions.addView(ImageView(context).apply {
                    setImageResource(image)
                    contentDescription = context.getString(description)
                    setColorFilter(color)
                }, LinearLayout.LayoutParams(0, height, 1f))
            }
            val seek = prefs.getBoolean(C.SYSTEM_MEDIA_SHOW_SEEK_BUTTONS, true)
            if (seek && (video || rewind)) {
                if (video || delayed) icon(R.drawable.ic_pref_rewind, R.string.settings_system_media_seek_back)
                else mediaActions.addView(android.widget.TextView(context).apply {
                    text = context.getString(R.string.system_media_replay_30)
                    setTextColor(color)
                    gravity = android.view.Gravity.CENTER
                }, LinearLayout.LayoutParams(0, -2, 1.5f))
            }
            icon(R.drawable.ic_pref_pause, R.string.pause)
            if (seek && (video || delayed)) icon(R.drawable.ic_pref_forward, R.string.settings_system_media_seek_forward)
            if (!video) {
                if (prefs.getBoolean(C.SYSTEM_MEDIA_SHOW_GO_LIVE, true)) {
                    mediaActions.addView(android.widget.TextView(context).apply {
                        text = context.getString(R.string.seek_to_live)
                        setTextColor(color)
                        gravity = android.view.Gravity.CENTER
                    }, LinearLayout.LayoutParams(0, -2, 1.5f))
                }
                icon(R.drawable.ic_media_audio, R.string.audio_only)
            }
        }
    }
}
