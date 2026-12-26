package com.github.andreyasadchy.xtra.ui.settings

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.SpannableStringBuilder
import android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
import android.text.style.ForegroundColorSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import androidx.appcompat.widget.AppCompatTextView
import coil3.asDrawable
import coil3.imageLoader
import coil3.request.Disposable
import coil3.request.target
import coil3.request.ImageRequest
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.ui.chat.ChatSizing
import com.github.andreyasadchy.xtra.ui.chat.resolveChatSizing
import com.github.andreyasadchy.xtra.ui.view.CenteredImageSpan
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import com.google.android.material.color.MaterialColors

/** Fictional messages only. Fetch public artwork through the normal image cache, never a user's identity. */
internal class ChatSampleLine(
    context: Context,
    private val reply: Boolean = false,
    private val body: Int = if (reply) R.string.settings_chat_preview_notice else R.string.settings_chat_preview_message,
    private val deleted: Boolean = false,
) : AppCompatTextView(context) {
    companion object {
        const val VERIFIED_BADGE = "https://static-cdn.jtvnw.net/badges/v1/d12a2e27-16f6-41d0-ab77-b780518f00a3/3"
        const val MODERATOR_BADGE = "https://static-cdn.jtvnw.net/badges/v1/3267646d-33f0-4b17-b3df-f923a41db1d0/3"
        const val PEEPO_HAPPY = "https://cdn.7tv.app/emote/01GCW60HF80003A7ECGBKF859Y/3x.webp"
        const val KAPPA = "https://static-cdn.jtvnw.net/emoticons/v2/25/static/dark/3.0"
    }

    private val author = if (reply) "PixelMochi" else "MiraLoops"
    private val badgeUrl = if (reply) VERIFIED_BADGE else MODERATOR_BADGE
    private val sevenTv = reply && context.prefs().getBoolean(C.CHAT_ENABLE_STV, true)
    private val emoteName = if (sevenTv) "peepoHappy" else "Kappa"
    private val requests = mutableListOf<Disposable>()
    private var badge: Drawable? = null
    private var emote: Drawable? = null
    private var sizing = resolveChatSizing(context)
    private var nameColor = MaterialColors.getColor(this, if (reply)
        com.google.android.material.R.attr.colorTertiary else androidx.appcompat.R.attr.colorPrimary)

    init {
        showSize(sizing)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        fun load(url: String, apply: (Drawable) -> Unit) {
            requests += context.imageLoader.enqueue(
                ImageRequest.Builder(context).data(url).target(onSuccess = {
                    apply(it.asDrawable(resources))
                    render()
                }).build()
            )
        }
        if (badge == null) load(badgeUrl) { badge = it }
        if (emote == null) {
            load(if (sevenTv) PEEPO_HAPPY else KAPPA) { emote = it }
        }
    }

    override fun onDetachedFromWindow() {
        requests.forEach { it.dispose() }
        requests.clear()
        super.onDetachedFromWindow()
    }

    fun showSize(size: ChatSizing) {
        sizing = size
        textSize = size.textSizeSp
        render()
    }

    fun showNameColor(color: Int) {
        nameColor = color
        render()
    }

    private fun render() {
        val message = context.getString(body)
        val suffix = if (deleted) " (${context.getString(R.string.chat_message_deleted)})" else ""
        val badgeName = context.getString(if (reply) R.string.preview_verified else R.string.preview_moderator)
        contentDescription = "$badgeName, $author: $message $emoteName$suffix"
        text = SpannableStringBuilder().apply {
            fun icon(drawable: Drawable, size: Int) {
                append("\uFFFC", CenteredImageSpan(drawable, size, size), SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            badge?.let { icon(it, sizing.badgeHeightPx); append(" ") }
            val start = length
            append(author)
            setSpan(StyleSpan(Typeface.BOLD), start, length, SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(ForegroundColorSpan(nameColor), start, length, SPAN_EXCLUSIVE_EXCLUSIVE)
            append(": ").append(message).append(" ")
            emote?.let { icon(it, sizing.emoteHeightPx) } ?: append(emoteName)
            if (deleted) setSpan(StrikethroughSpan(), start, length, SPAN_EXCLUSIVE_EXCLUSIVE)
            append(suffix)
        }
    }
}
