package com.github.andreyasadchy.xtra.ui.chat.v2.recommendations

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.text.Spannable
import android.text.Spanned
import android.text.style.ReplacementSpan
import android.widget.TextView
import com.github.andreyasadchy.xtra.ui.chat.v2.ui.DraftAnimationCallback
import com.github.andreyasadchy.xtra.ui.chat.v2.ui.connectAnimation
import com.github.andreyasadchy.xtra.ui.chat.v2.ui.disconnectAnimation
import com.github.andreyasadchy.xtra.ui.chat.v2.ui.setChatBounds
import com.github.andreyasadchy.xtra.ui.view.CursorAwareMultiAutoCompleteTextView
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.ChatAssetRepository
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.ChatAssetState
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.ChatImageHandle
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogEmote
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetKey
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetSpec
import com.github.andreyasadchy.xtra.ui.chat.EmojiPickerCatalog
import kotlin.math.max
import kotlin.math.roundToInt

internal data class ChatInputEmoteToken(
    val text: String,
    val start: Int,
    val end: Int,
)

internal fun chatInputEmoteTokens(text: CharSequence): List<ChatInputEmoteToken> {
    val value = text.toString()
    if (value.isEmpty()) return emptyList()

    val tokens = ArrayList<ChatInputEmoteToken>()
    var index = 0
    while (index < value.length) {
        while (index < value.length && value[index].isWhitespace()) index++
        if (index == value.length) break
        val start = index
        while (index < value.length && !value[index].isWhitespace()) index++
        tokens += ChatInputEmoteToken(
            text = value.substring(start, index),
            start = start,
            end = index,
        )
    }
    return tokens
}

/** Replaces recognized sendable tokens with images while retaining their text underneath. */
internal class ChatInputEmoteRenderer(
    private val textView: TextView,
    private val assets: ChatAssetRepository,
    private val animateGifs: Boolean,
) {
    private var emotesByName = emptyMap<String, ChatCatalogEmote>()
    private val observers = LinkedHashMap<ChatAssetKey, () -> Unit>()

    // Edits can delete an exclusive span before render() gets the new Editable.
    private val playing = mutableSetOf<ChatInputEmoteSpan>()

    init {
        (textView as? CursorAwareMultiAutoCompleteTextView)?.onAggregatedVisibilityChanged = { visible ->
            if (visible) refreshDraft() else stopAll()
        }
    }

    private fun refreshDraft() {
        // An editable can reuse its recorded text after hiding. Mark the span ranges
        // dirty so the next visible draw reconnects their animation callbacks.
        val text = textView.text as? Spannable ?: return
        for (span in text.getSpans(0, text.length, ChatInputEmoteSpan::class.java)) {
            val start = text.getSpanStart(span)
            if (start >= 0) text.setSpan(span, start, text.getSpanEnd(span), text.getSpanFlags(span))
        }
        textView.invalidate()
    }

    private fun stopAll() {
        playing.toList().forEach { it.dispose() }
    }

    fun setCatalog(catalog: EmoteRecommendationCatalog?) {
        val next = catalog?.emotesByName.orEmpty()
        if (next === emotesByName) return
        emotesByName = next
        render()
    }

    fun render() {
        val spannable = textView.text as? Spannable ?: return
        if (playing.isNotEmpty()) {
            playing.filter { spannable.getSpanStart(it) < 0 }.forEach { it.dispose() }
        }
        val existingSpans = spannable
            .getSpans(0, spannable.length, ChatInputEmoteSpan::class.java)
            .associateBy { span ->
                SpanPlacement(start = spannable.getSpanStart(span), end = spannable.getSpanEnd(span))
            }
            .toMutableMap()
        val observedKeys = LinkedHashSet<ChatAssetKey>()
        val emojiMatches = EmojiPickerCatalog.findAliasMatches(spannable)
        emojiMatches.forEach { match ->
            val placement = SpanPlacement(match.start, match.end)
            val spec = match.item.artwork
            val existing = existingSpans.remove(placement)
            if (existing == null || !existing.matches(spec, match.item.value)) {
                existing?.let { span ->
                    span.dispose()
                    spannable.removeSpan(span)
                }
                spannable.setSpan(
                    ChatInputEmoteSpan(
                        textView = textView,
                        playing = playing,
                        assets = assets,
                        spec = spec,
                        fallback = match.item.value,
                        animateGifs = false,
                    ),
                    match.start,
                    match.end,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
            }
            observedKeys += spec.key
        }
        chatInputEmoteTokens(spannable).forEach { token ->
            val emote = emotesByName[token.text] ?: return@forEach
            val placement = SpanPlacement(token.start, token.end)
            val existing = existingSpans.remove(placement)
            if (existing == null || !existing.matches(emote.asset, token.text)) {
                existing?.let { span ->
                    span.dispose()
                    spannable.removeSpan(span)
                }
                spannable.setSpan(
                    ChatInputEmoteSpan(
                        textView = textView,
                        playing = playing,
                        assets = assets,
                        spec = emote.asset,
                        fallback = token.text,
                        animateGifs = animateGifs,
                    ),
                    token.start,
                    token.end,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
            }
            observedKeys += emote.asset.key
        }

        existingSpans.values.forEach { span ->
            span.dispose()
            spannable.removeSpan(span)
        }

        observers.keys.toList().filterNot(observedKeys::contains).forEach { key ->
            observers.remove(key)?.let { callback -> assets.removeObserver(key, callback) }
        }
        observedKeys.forEach(::observe)
    }

    fun dispose() {
        (textView as? CursorAwareMultiAutoCompleteTextView)?.onAggregatedVisibilityChanged = null
        stopAll()
        detachObservers()
        val spannable = textView.text as? Spannable ?: return
        spannable.getSpans(0, spannable.length, ChatInputEmoteSpan::class.java).forEach { span ->
            span.dispose()
            spannable.removeSpan(span)
        }
    }

    private fun observe(key: ChatAssetKey) {
        if (observers.containsKey(key)) return
        lateinit var callback: () -> Unit
        callback = {
            textView.post {
                if (observers[key] !== callback) return@post
                textView.requestLayout()
                textView.invalidate()
            }
        }
        observers[key] = callback
        assets.observe(key, callback)
    }

    private fun detachObservers() {
        observers.forEach { (key, callback) -> assets.removeObserver(key, callback) }
        observers.clear()
    }

    private data class SpanPlacement(
        val start: Int,
        val end: Int,
    )
}

private class ChatInputEmoteSpan(
    private val textView: TextView,
    private val assets: ChatAssetRepository,
    private val spec: ChatAssetSpec,
    private val playing: MutableSet<ChatInputEmoteSpan>,
    private val fallback: String,
    private val animateGifs: Boolean,
) : ReplacementSpan() {
    private var owner: DraftAnimationCallback? = null
    private var resolvedHandle: ChatImageHandle? = null
    private var drawable: Drawable? = null
    private var width = 1
    private var height = 1

    fun matches(nextSpec: ChatAssetSpec, nextFallback: String): Boolean =
        spec == nextSpec && fallback == nextFallback

    override fun getSize(
        paint: Paint,
        text: CharSequence,
        start: Int,
        end: Int,
        fm: Paint.FontMetricsInt?,
    ): Int {
        updateSize(paint)
        if (fm != null) {
            val currentHeight = fm.descent - fm.ascent
            if (height > currentHeight) {
                val extra = height - currentHeight
                val above = extra / 2
                val below = extra - above
                fm.ascent -= above
                fm.top = fm.ascent
                fm.descent += below
                fm.bottom = fm.descent
            }
        }
        return if (drawable() == null) {
            max(width, paint.measureText(fallback).roundToInt())
        } else {
            width
        }
    }

    override fun draw(
        canvas: Canvas,
        text: CharSequence,
        start: Int,
        end: Int,
        x: Float,
        top: Int,
        y: Int,
        bottom: Int,
        paint: Paint,
    ) {
        val image = drawable()
        if (image == null) {
            val label = fallback
            val labelWidth = paint.measureText(fallback)
            canvas.drawText(label, x + (width - labelWidth).coerceAtLeast(0f) / 2f, y.toFloat(), paint)
            return
        }

        if (animateGifs && image is Animatable && textView.isShown && textView.windowVisibility == TextView.VISIBLE) {
            val callback = owner ?: DraftAnimationCallback(textView).also { owner = it }
            image.connectAnimation(callback)
            playing.add(this)
            if (!image.isRunning) image.start()
        }
        image.setChatBounds(width, height)
        val centerY = (top + bottom) / 2f
        val saveCount = canvas.save()
        canvas.translate(x, centerY - height / 2f)
        image.draw(canvas)
        canvas.restoreToCount(saveCount)
    }

    fun dispose() {
        owner?.let { drawable?.disconnectAnimation(it) }
        playing.remove(this)
        drawable = null
        resolvedHandle = null
    }

    private fun updateSize(paint: Paint) {
        height = (paint.fontMetricsInt.descent - paint.fontMetricsInt.ascent).coerceAtLeast(1)
        width = (spec.sourceWidth.toLong() * height / spec.sourceHeight.coerceAtLeast(1))
            .toInt()
            .coerceAtLeast(1)
    }

    private fun drawable(): Drawable? {
        val handle = (assets.peek(spec.key) as? ChatAssetState.Ready)?.image
        if (handle === resolvedHandle) return drawable
        dispose()
        if (handle == null) return null
        resolvedHandle = handle
        drawable = handle.newDrawable()
        if (drawable == null) {
            resolvedHandle = null
            assets.retryIfDrawableUnavailable(spec.key)
        }
        return drawable
    }
}
