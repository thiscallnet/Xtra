package com.github.andreyasadchy.xtra.ui.chat

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.model.chat.Emote
import com.github.andreyasadchy.xtra.model.chat.TwitchEmoteGroup
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatEmoteScope

internal class GroupedEmotesAdapter(
    private val emoteAdapter: EmotesAdapter,
    private val section: EmotePickerSection,
    private val recycler: RecyclerView,
    private val pinned: TextView,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private var items: List<Item> = emptyList()
    private val headings = java.util.TreeMap<Int, String>()
    init {
        if (section != EmotePickerSection.TWITCH) {
            recycler.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    updateHeading()
                }
            })
        }
    }

    private fun updateHeading() {
        val first = (recycler.layoutManager as? GridLayoutManager)?.findFirstVisibleItemPosition() ?: 0
        val title = headings.floorEntry(first.coerceAtLeast(0))?.value
        if (pinned.text != title) pinned.text = title
    }

    fun submitList(emotes: List<Emote>) {
        headings.clear()
        items = if (section == EmotePickerSection.TWITCH) twitchItems(emotes) else buildList {
            for ((group, members) in providerGroups(emotes)) {
                val scopeLabel = when (group.scope) {
                    ChatEmoteScope.CHANNEL -> if (section == EmotePickerSection.CHANNEL) null else R.string.picker_scope_channel
                    ChatEmoteScope.GLOBAL -> R.string.picker_scope_global
                    ChatEmoteScope.PERSONAL -> R.string.picker_scope_personal
                    else -> null
                }
                val title = scopeLabel?.let { recycler.context.getString(it, group.provider) } ?: group.provider
                // The first heading lives above the grid. Subsequent dividers become
                // the pinned heading when their first row reaches the top.
                if (isNotEmpty()) add(Item.Header(title))
                headings[size] = title
                members.mapTo(this, Item::EmoteItem)
            }
        }
        emoteAdapter.prefetch(items.asSequence().filterIsInstance<Item.EmoteItem>().map { it.emote }.asIterable())
        updateHeading()
        notifyDataSetChanged()
    }

    fun refreshFavorites() {
        if (itemCount > 0) notifyDataSetChanged()
    }

    fun isHeader(position: Int): Boolean = items.getOrNull(position) is Item.Header

    override fun getItemCount(): Int = items.size

    override fun getItemViewType(position: Int): Int = when (items[position]) {
        is Item.Header -> VIEW_TYPE_HEADER
        is Item.EmoteItem -> VIEW_TYPE_EMOTE
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder = when (viewType) {
        VIEW_TYPE_HEADER -> SectionHeaderViewHolder(
            LayoutInflater.from(parent.context)
                .inflate(R.layout.fragment_emotes_section_header, parent, false),
        )
        else -> emoteAdapter.onCreateViewHolder(parent, viewType)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = items[position]) {
            is Item.Header -> (holder as SectionHeaderViewHolder).title.text =
                item.title
            is Item.EmoteItem -> {
                (holder as EmotesAdapter.ViewHolder).bind(item.emote)
                emoteAdapter.prefetch(
                    items.subList(position + 1, items.size).asSequence()
                        .mapNotNull { (it as? Item.EmoteItem)?.emote }
                        .take(EmotePickerImageLoader.LOOKAHEAD_PREFETCH_LIMIT)
                        .asIterable(),
                )
            }
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        if (holder is EmotesAdapter.ViewHolder) emoteAdapter.onViewRecycled(holder)
        super.onViewRecycled(holder)
    }

    override fun onViewAttachedToWindow(holder: RecyclerView.ViewHolder) {
        super.onViewAttachedToWindow(holder)
        if (holder is EmotesAdapter.ViewHolder) emoteAdapter.onViewAttachedToWindow(holder)
    }

    override fun onViewDetachedFromWindow(holder: RecyclerView.ViewHolder) {
        if (holder is EmotesAdapter.ViewHolder) emoteAdapter.onViewDetachedFromWindow(holder)
        super.onViewDetachedFromWindow(holder)
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        emoteAdapter.onDetachedFromRecyclerView(recyclerView)
        super.onDetachedFromRecyclerView(recyclerView)
    }

    private fun twitchItems(emotes: List<Emote>): List<Item> {
        val grouped = emotes
            .filter { !it.name.isNullOrBlank() }
            .groupBy { it.twitchGroup ?: TwitchEmoteGroup.GLOBAL }
        return TwitchEmoteGroup.entries.flatMap { group ->
            val groupEmotes = grouped[group].orEmpty()
            if (groupEmotes.isEmpty()) emptyList()
            else listOf(Item.Header(recycler.context.getString(group.titleRes))) + groupEmotes.map(Item::EmoteItem)
        }
    }

    private sealed interface Item {
        data class Header(val title: String) : Item
        data class EmoteItem(val emote: Emote) : Item
    }

    private class SectionHeaderViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val title: TextView = view.findViewById(R.id.title)
    }

    private companion object {
        const val VIEW_TYPE_HEADER = 1
        const val VIEW_TYPE_EMOTE = 2

        val TwitchEmoteGroup.titleRes: Int
            get() = when (this) {
                TwitchEmoteGroup.CURRENT_CHANNEL -> R.string.channel_emotes
                TwitchEmoteGroup.UNLOCKED -> R.string.twitch_emote_group_unlocked
                TwitchEmoteGroup.HYPE_TRAIN -> R.string.twitch_emote_group_hype_train
                TwitchEmoteGroup.SUBSCRIBER -> R.string.twitch_emote_group_subscriber
                TwitchEmoteGroup.GLOBAL -> R.string.twitch_emote_group_global
            }
    }
}
