package com.github.andreyasadchy.xtra.ui.settings

import android.content.Context
import android.content.SharedPreferences
import android.util.AttributeSet
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.PreferenceAlertPreviewBinding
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

/** Local sample only. Never builds a PendingIntent or requests notification permission. */
class AlertPreviewPreference(context: Context, attrs: AttributeSet) : Preference(context, attrs) {
    private var expanded = true
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key.startsWith("live_notification_")) notifyChanged()
    }

    init {
        layoutResource = R.layout.preference_alert_preview
    }

    override fun onAttached() {
        super.onAttached()
        context.prefs().registerOnSharedPreferenceChangeListener(listener)
    }

    override fun onDetached() {
        context.prefs().unregisterOnSharedPreferenceChangeListener(listener)
        super.onDetached()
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
