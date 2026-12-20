package com.github.andreyasadchy.xtra.ui.chat

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.core.text.bold
import androidx.core.text.color
import androidx.core.view.isVisible
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.ViewPinnedMentionItemBinding
import com.github.andreyasadchy.xtra.databinding.ViewPinnedMentionsBinding
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessage
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import com.google.android.material.color.MaterialColors
import com.google.android.material.snackbar.Snackbar
import kotlin.math.roundToInt

/** Keeps a bounded queue of personal mentions while rendering the chat's pinned overlay. */
internal class PinnedChatMentionsController(
    private val highlightSettingsProvider: (Context) -> ChatHighlightSettings = ::resolveChatHighlightSettings,
) {
    private val mentions = LinkedHashMap<String, PinnedChatMention>()
    private var context: Context? = null
    private var binding: ViewPinnedMentionsBinding? = null
    private var restored = false
    private var enabled = true
    private var expanded = false
    private var collapsed = false
    private var lastObservedMessageId: String? = null
    private var lastObservedMessageTimestampMs: Long? = null
    private var hasObservedMessages = false

    val overlayView: View? get() = binding?.pinnedMentionsOverlay

    fun attach(context: Context, binding: ViewPinnedMentionsBinding) {
        this.context = context
        this.binding = binding
        binding.pinnedMentionsMarkAllSeen.setOnClickListener { markAllSeen() }
        enabled = context.prefs().getBoolean(C.CHAT_PIN_MENTIONS, true)
        if (!enabled) mentions.clear()
        render()
    }

    fun detach() {
        binding = null
        context = null
    }

    fun restore(savedState: Bundle?) {
        if (restored) return
        restored = true
        if (savedState != null) {
            hasObservedMessages = savedState.getBoolean(KEY_HAS_OBSERVED_MESSAGES, false)
            collapsed = savedState.getBoolean(KEY_COLLAPSED)
        expanded = savedState.getBoolean(KEY_EXPANDED, false)
            lastObservedMessageId = savedState.getString(KEY_LAST_OBSERVED_MESSAGE_ID)
            lastObservedMessageTimestampMs = savedState
                .takeIf { it.containsKey(KEY_LAST_OBSERVED_MESSAGE_TIMESTAMP) }
                ?.getLong(KEY_LAST_OBSERVED_MESSAGE_TIMESTAMP)
            val ids = savedState.getStringArrayList(KEY_IDS).orEmpty()
            val senders = savedState.getStringArrayList(KEY_SENDERS).orEmpty()
            val texts = savedState.getStringArrayList(KEY_TEXTS).orEmpty()
            val timestamps = savedState.getLongArray(KEY_TIMESTAMPS) ?: LongArray(0)
            val count = minOf(ids.size, senders.size, texts.size, timestamps.size, MAX_MENTIONS)
            repeat(count) { index ->
                mentions[ids[index]] = PinnedChatMention(
                    id = ids[index],
                    sender = senders[index],
                    text = texts[index],
                    timestampMs = timestamps[index],
                )
            }
        }
        if (!enabled) mentions.clear()
        render()
    }

    fun save(outState: Bundle) {
        val savedMentions = mentions.values.sortedBy { it.timestampMs }
        outState.putStringArrayList(KEY_IDS, ArrayList(savedMentions.map { it.id }))
        outState.putStringArrayList(KEY_SENDERS, ArrayList(savedMentions.map { it.sender }))
        outState.putStringArrayList(KEY_TEXTS, ArrayList(savedMentions.map { it.text }))
        outState.putLongArray(KEY_TIMESTAMPS, savedMentions.map { it.timestampMs }.toLongArray())
        outState.putBoolean(KEY_HAS_OBSERVED_MESSAGES, hasObservedMessages)
        outState.putBoolean(KEY_COLLAPSED, collapsed)
        outState.putBoolean(KEY_EXPANDED, expanded)
        outState.putString(KEY_LAST_OBSERVED_MESSAGE_ID, lastObservedMessageId)
        lastObservedMessageTimestampMs?.let { outState.putLong(KEY_LAST_OBSERVED_MESSAGE_TIMESTAMP, it) }
    }

    fun onPinSettingChanged(enabled: Boolean) {
        this.enabled = enabled
        if (!enabled) mentions.clear()
        render()
    }

    fun onChatMessages(messages: List<ChatMessage>, appendedCount: Int?) {
        val currentContext = context ?: return
        if (enabled) {
            val previousIndex = lastObservedMessageId?.let { id ->
                messages.indexOfLast { it.id.value == id }
            } ?: -1
            val newMessages = when {
                previousIndex >= 0 -> messages.drop(previousIndex + 1)
                appendedCount != null && appendedCount > 0 -> messages.takeLast(appendedCount)
                lastObservedMessageTimestampMs != null -> messages.filter {
                    it.timestampMs > requireNotNull(lastObservedMessageTimestampMs)
                }
                else -> emptyList()
            }
            val highlightSettings = highlightSettingsProvider(currentContext)
            var changed = false
            newMessages.forEach { message ->
                if (isChatViewerMention(message, highlightSettings)) {
                    message.toPinnedChatMention()?.let { mention ->
                        if (!mentions.containsKey(mention.id)) {
                            mentions[mention.id] = mention
                            changed = true
                        }
                    }
                }
            }
            while (mentions.size > MAX_MENTIONS) {
                mentions.values.minByOrNull { it.timestampMs }?.let { mentions.remove(it.id) }
                changed = true
            }
            if (changed) render()
        }
        messages.lastOrNull()?.let { tail ->
            hasObservedMessages = true
            lastObservedMessageId = tail.id.value
            lastObservedMessageTimestampMs = tail.timestampMs
        }
    }

    private fun render() {
        val currentContext = context ?: return
        val currentBinding = binding ?: return
        val orderedMentions = if (enabled) mentions.values.sortedBy { it.timestampMs } else emptyList()
        if (orderedMentions.size <= MAX_VISIBLE_MENTIONS) expanded = false
        currentBinding.pinnedMentionsOverlay.isVisible = orderedMentions.isNotEmpty()
        currentBinding.pinnedMentionsList.removeAllViews()
        // Avoid initializing ICU plural rules on first playback for an empty overlay.
        if (orderedMentions.isEmpty()) {
            currentBinding.pinnedMentionsMore.isVisible = false
            currentBinding.pinnedMentionsMore.setOnClickListener(null)
            return
        }
        currentBinding.pinnedMentionsCount.text = currentContext.resources.getQuantityString(
            R.plurals.chat_pinned_mentions_count,
            orderedMentions.size,
            orderedMentions.size,
        )
        currentBinding.mentionsToggle.apply {
            setImageResource(if (collapsed) R.drawable.ic_happening_now_chevron_down else R.drawable.ic_happening_now_chevron_up)
            contentDescription = currentBinding.pinnedMentionsTitle.text
            setOnClickListener {
                collapsed = !collapsed
                if (collapsed) expanded = false
                render()
            }
        }
        currentBinding.mentionsScroll.isVisible = !collapsed
        val visibleMentions = orderedMentions.take(
            if (expanded) MAX_MENTIONS else MAX_VISIBLE_MENTIONS,
        )
        visibleMentions.forEachIndexed { index, mention ->
            val item = ViewPinnedMentionItemBinding.inflate(
                LayoutInflater.from(currentContext),
                currentBinding.pinnedMentionsList,
                false,
            )
            item.pinnedMentionText.setOnClickListener {
                with(item.pinnedMentionText) { maxLines = if (maxLines == 2) Int.MAX_VALUE else 2 }
            }
            item.pinnedMentionText.text = androidx.core.text.buildSpannedString {
                bold { color(MaterialColors.getColor(item.root, androidx.appcompat.R.attr.colorPrimary)) { append(mention.sender) } }
                append(": ")
                append(mention.text)
            }
            item.pinnedMentionDismiss.contentDescription = currentContext.getString(
                R.string.chat_pinned_mention_dismiss_from,
                mention.sender,
            )
            item.pinnedMentionDismiss.setOnClickListener { dismiss(mention.id) }
            currentBinding.pinnedMentionsList.addView(item.root)
            if (index < visibleMentions.lastIndex) {
                currentBinding.pinnedMentionsList.addView(View(currentContext).apply {
                    setBackgroundColor(
                        MaterialColors.getColor(
                            currentBinding.pinnedMentionsOverlay,
                            com.google.android.material.R.attr.colorOutlineVariant,
                        ),
                    )
                }, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    currentContext.resources.displayMetrics.density.roundToInt().coerceAtLeast(1),
                ))
            }
        }
        val remaining = orderedMentions.size - MAX_VISIBLE_MENTIONS
        currentBinding.pinnedMentionsMore.isVisible = remaining > 0
        if (remaining > 0) {
            currentBinding.pinnedMentionsMore.text = if (expanded) {
                currentContext.getString(R.string.chat_pinned_mentions_show_less)
            } else {
                currentContext.resources.getQuantityString(
                    R.plurals.chat_pinned_mentions_show_more,
                    remaining,
                    remaining,
                )
            }
            currentBinding.pinnedMentionsMore.setOnClickListener {
                expanded = !expanded
                collapsed = false
                render()
            }
        } else {
            currentBinding.pinnedMentionsMore.setOnClickListener(null)
        }
    }

    private fun dismiss(id: String) {
        val mention = mentions.remove(id) ?: return
        render()
        val root = snackbarHost() ?: return
        Snackbar.make(root, R.string.chat_pinned_mention_dismissed, Snackbar.LENGTH_LONG)
            .setAction(R.string.chat_pinned_mentions_undo) {
                if (enabled) add(mention)
            }
            .show()
    }

    private fun markAllSeen() {
        if (mentions.isEmpty()) return
        val previousMentions = mentions.values.toList()
        mentions.clear()
        render()
        val root = snackbarHost() ?: return
        Snackbar.make(root, R.string.chat_pinned_mentions_seen, Snackbar.LENGTH_LONG)
            .setAction(R.string.chat_pinned_mentions_undo) {
                if (enabled) previousMentions.forEach(::add)
            }
            .show()
    }

    private fun add(mention: PinnedChatMention) {
        if (mentions.containsKey(mention.id)) return
        mentions[mention.id] = mention
        while (mentions.size > MAX_MENTIONS) {
            mentions.values.minByOrNull { it.timestampMs }?.let { mentions.remove(it.id) }
        }
        render()
    }

    private fun snackbarHost(): View? {
        val decorView = binding?.root?.rootView ?: return null
        return decorView.findViewById(android.R.id.content) ?: decorView
    }

    private companion object {
        const val MAX_MENTIONS = 50
        const val MAX_VISIBLE_MENTIONS = 1
        const val KEY_IDS = "pinnedMentionIds"
        const val KEY_SENDERS = "pinnedMentionSenders"
        const val KEY_TEXTS = "pinnedMentionTexts"
        const val KEY_TIMESTAMPS = "pinnedMentionTimestamps"
        const val KEY_HAS_OBSERVED_MESSAGES = "hasObservedChatMessages"
        const val KEY_COLLAPSED = "mentionsCollapsed"
        const val KEY_EXPANDED = "pinnedMentionsExpanded"
        const val KEY_LAST_OBSERVED_MESSAGE_ID = "lastObservedChatMessageId"
        const val KEY_LAST_OBSERVED_MESSAGE_TIMESTAMP = "lastObservedChatMessageTimestamp"
    }
}
