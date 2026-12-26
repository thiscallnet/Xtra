package com.github.andreyasadchy.xtra.ui.settings

import android.content.Context
import android.graphics.Canvas
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.style.ImageSpan
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import coil3.imageLoader
import coil3.request.Disposable
import coil3.request.ImageRequest
import coil3.request.target
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.ui.chat.ChatBackgroundImageView
import com.github.andreyasadchy.xtra.ui.chat.ChatSizing
import com.github.andreyasadchy.xtra.ui.chat.ChatStripePainter
import com.github.andreyasadchy.xtra.ui.chat.chatEdgePaddingDp
import com.github.andreyasadchy.xtra.ui.chat.resolveChatAppearance
import com.github.andreyasadchy.xtra.ui.chat.resolveChatSizing
import com.github.andreyasadchy.xtra.ui.chat.shouldRenderChatBackground
import com.google.android.material.color.MaterialColors
import kotlin.math.roundToInt

class ChatAppearancePreviewPreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : Preference(context, attrs) {

    init {
        layoutResource = R.layout.preference_chat_appearance_preview
        isSelectable = false
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        holder.itemView.findViewById<ChatAppearancePreviewView>(R.id.chatAppearancePreview)
            .render()
    }

    fun refreshPreview() = notifyChanged()
}

class ChatAppearancePreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {

    private val density = resources.displayMetrics.density
    private val image = ChatBackgroundImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val scrim = View(context).apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val stripes: ChatStripePainter
    private val rows: LinearLayout
    private var previewTint: Int? = null
    private val surface = MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurface)
    private val message = TextView(context)
    private val metadata = TextView(context)
    private val notice = TextView(context)
    private var imageRequest: Disposable? = null
    private var imageRequestGeneration = 0

    init {
        setPadding(dp(10), dp(10), dp(10), dp(10))
        background = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            setColor(surface)
        }
        clipToOutline = true
        addView(image, LayoutParams(-1, -1))
        addView(scrim, LayoutParams(-1, -1))
        rows = object : LinearLayout(context) {
            override fun dispatchDraw(canvas: Canvas) {
                if (stripes.enabled) {
                    canvas.save()
                    canvas.clipRect(0, metadata.top, width, notice.bottom)
                    canvas.drawPaint(stripes.tint)
                    canvas.restore()
                }
                super.dispatchDraw(canvas)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), 0, dp(8), 0)
            message.setPadding(0, dp(6), 0, dp(6))
            metadata.setPadding(0, dp(4), 0, 0)
            notice.setPadding(0, 0, 0, dp(6))
            addView(message, LinearLayout.LayoutParams(-1, -2))
            addView(metadata, LinearLayout.LayoutParams(-1, -2))
            addView(notice, LinearLayout.LayoutParams(-1, -2))
        }
        stripes = ChatStripePainter(rows).also { it.background = image }
        image.alternateClip = { path ->
            val y = rows.y - image.y
            path.addRect(0f, y + metadata.top, image.width.toFloat(), y + notice.bottom, android.graphics.Path.Direction.CW)
        }
        rows.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> image.invalidate() }
        addView(rows, LayoutParams(-1, -2).apply {
            gravity = android.view.Gravity.CENTER_VERTICAL
        })
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    // Dragging in the picker should only redraw the rows, never reload either photo.
    internal fun previewStripeColor(color: Int) {
        previewTint = color
        stripes.tint.color = color
        rows.invalidate()
    }

    internal fun stripeContrast(): Double {
        val background = ColorUtils.compositeColors(stripes.tint.color, surface)
        return minOf(
            ColorUtils.calculateContrast(notice.currentTextColor, background),
            ColorUtils.calculateContrast(metadata.currentTextColor, background),
        )
    }

    fun render() {
        stripes.refresh()
        previewTint?.let { stripes.tint.color = it }
        val primary = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface)
        val secondary = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant)
        val appearance = resolveChatAppearance(context, surface, primary, secondary)
        val requestGeneration = ++imageRequestGeneration
        imageRequest?.dispose()
        imageRequest = null
        image.setImageDrawable(null)
        if (shouldRenderChatBackground(appearance)) {
            image.visibility = View.VISIBLE
            image.alpha = appearance.backgroundVisibility / 100f
            scrim.visibility = View.VISIBLE
            scrim.setBackgroundColor(ColorUtils.setAlphaComponent(surface, 0xB8))
            imageRequest = context.imageLoader.enqueue(
                ImageRequest.Builder(context)
                    .data(appearance.backgroundUri)
                    .target(image)
                    .listener(object : ImageRequest.Listener {
                        override fun onError(request: ImageRequest, result: coil3.request.ErrorResult) {
                            if (imageRequestGeneration != requestGeneration) return
                            image.setImageDrawable(null)
                            image.visibility = View.GONE
                            scrim.visibility = View.GONE
                            imageRequest = null
                        }
                    })
                    .build(),
            )
        } else {
            image.visibility = View.GONE
            scrim.visibility = View.GONE
        }
        message.setTextColor(appearance.messageTextColor)
        metadata.setTextColor(appearance.metadataTextColor)
        notice.setTextColor(appearance.messageTextColor)
        metadata.text = context.getString(R.string.settings_chat_preview_metadata)
        showSizes(resolveChatSizing(context), chatEdgePaddingDp(context))
    }

    internal fun showSizes(sizing: ChatSizing, edge: Int) {
        (message.parent as View).setPadding(dp(edge), dp(4), dp(edge), dp(4))
        fun SpannableStringBuilder.icon(res: Int, size: Int) {
            val icon = requireNotNull(context.getDrawable(res)).mutate()
            icon.setBounds(0, 0, size, size)
            if (res == R.drawable.ic_picker_star_24) icon.setTint(message.currentTextColor)
            append("\uFFFC", ImageSpan(icon), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        message.text = SpannableStringBuilder().apply {
            icon(R.drawable.ic_picker_star_24, sizing.badgeHeightPx)
            append(" Mira: ").append(context.getString(R.string.settings_chat_preview_message))
        }
        notice.text = SpannableStringBuilder().apply {
            append("Kai: ").append(context.getString(R.string.settings_chat_preview_notice)).append(" ")
            icon(R.drawable.preview_emote, sizing.emoteHeightPx)
        }
        val surface = MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurface)
        background.setTint(surface)
        message.textSize = sizing.textSizeSp
        metadata.textSize = sizing.textSizeSp * 12f / 14f
        notice.textSize = sizing.textSizeSp
        image.invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (imageRequest == null) render()
    }

    override fun onDetachedFromWindow() {
        stripes.clear()
        imageRequestGeneration++
        imageRequest?.dispose()
        imageRequest = null
        super.onDetachedFromWindow()
    }

    private fun dp(value: Int): Int = (value * density).roundToInt()
}
