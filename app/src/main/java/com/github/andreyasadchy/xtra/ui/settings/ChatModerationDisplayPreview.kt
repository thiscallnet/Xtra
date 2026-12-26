package com.github.andreyasadchy.xtra.ui.settings

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatModerationDisplayMode
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import com.google.android.material.color.MaterialColors

class ChatModerationDisplayPreviewPreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : Preference(context, attrs) {

    init {
        layoutResource = R.layout.preference_chat_moderation_display_preview
        isSelectable = false
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        holder.itemView.findViewById<ChatModerationDisplayPreviewView>(R.id.chatModerationDisplayPreview)
            .setMode(
                ChatModerationDisplayMode.fromPreference(
                    context.prefs().getString(C.CHAT_MODERATION_DISPLAY, "notice"),
                ),
            )
    }

    fun refreshPreview() = notifyChanged()
}

class ChatModerationDisplayPreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {

    private val density = resources.displayMetrics.density
    private val primaryColor = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface)
    private val secondaryColor = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant)

    init {
        orientation = VERTICAL
        setPadding(dp(12), dp(9), dp(12), dp(9))
        background = GradientDrawable().apply {
            cornerRadius = dp(8).toFloat()
            setColor(MaterialColors.getColor(this@ChatModerationDisplayPreviewView, com.google.android.material.R.attr.colorSurfaceContainerHigh))
        }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun setMode(mode: ChatModerationDisplayMode) {
        removeAllViews()
        fun message(reply: Boolean = false, deleted: Boolean = false) {
            addView(ChatSampleLine(
                context, reply,
                if (reply) R.string.chat_moderation_preview_new_message else R.string.chat_moderation_preview_message,
                deleted,
            ).apply {
                setTextColor(if (deleted) secondaryColor else primaryColor)
            })
        }
        fun notice() {
            addView(TextView(context).apply {
                setText(R.string.chat_message_deleted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(secondaryColor)
                setPadding(0, dp(1), 0, dp(1))
            })
        }
        when (mode) {
            ChatModerationDisplayMode.NOTICE -> {
                message()
                notice()
            }
            ChatModerationDisplayMode.STRIKETHROUGH -> message(deleted = true)
            ChatModerationDisplayMode.HIDE -> {
                notice()
                message(reply = true)
            }
        }
    }

    private fun dp(value: Int): Int = (value * density).toInt()
}
