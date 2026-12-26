package com.github.andreyasadchy.xtra.ui.saved.filters

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import androidx.paging.PagingDataAdapter
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.FragmentFiltersListItemBinding
import com.github.andreyasadchy.xtra.model.ui.SavedFilter
import com.github.andreyasadchy.xtra.ui.common.filterLanguageName
import com.github.andreyasadchy.xtra.ui.game.GamePagerFragmentDirections
import com.github.andreyasadchy.xtra.ui.top.TopStreamsFragmentDirections
import com.google.android.material.chip.Chip

internal fun String?.filterValues(): Array<String> = this?.split(',')?.toTypedArray() ?: emptyArray()

internal data class FilterDraft(val tags: String?, val languages: String?, val excluded: Set<Int>)

internal class FiltersAdapter(
    private val fragment: Fragment,
    private val drafts: MutableMap<Int, FilterDraft>,
    private val saveChanges: (SavedFilter) -> Unit,
    private val deleteFilter: (SavedFilter) -> Unit,
) : PagingDataAdapter<SavedFilter, FiltersAdapter.PagingViewHolder>(
    object : DiffUtil.ItemCallback<SavedFilter>() {
        override fun areItemsTheSame(oldItem: SavedFilter, newItem: SavedFilter): Boolean =
            oldItem.id == newItem.id

        override fun areContentsTheSame(oldItem: SavedFilter, newItem: SavedFilter): Boolean =
            oldItem.gameId == newItem.gameId && oldItem.gameSlug == newItem.gameSlug &&
                    oldItem.gameName == newItem.gameName &&
                    oldItem.tags == newItem.tags &&
                    oldItem.languages == newItem.languages
    }) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = PagingViewHolder(
        FragmentFiltersListItemBinding.inflate(LayoutInflater.from(parent.context), parent, false)
    )

    override fun onBindViewHolder(holder: PagingViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    private fun browse(item: SavedFilter) {
        // Null arguments would reapply a feed's remembered defaults.
        val tags = item.tags.filterValues()
        val languages = item.languages.filterValues()
        val direction = if (item.gameId != null || item.gameSlug != null || item.gameName != null) {
            GamePagerFragmentDirections.actionGlobalGamePagerFragment(
                gameId = item.gameId, gameSlug = item.gameSlug, gameName = item.gameName,
                tags = tags, languages = languages,
            )
        } else {
            TopStreamsFragmentDirections.actionGlobalTopFragment(tags = tags, languages = languages)
        }
        fragment.findNavController().navigate(direction)
    }

    inner class PagingViewHolder(
        private val binding: FragmentFiltersListItemBinding,
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: SavedFilter?): Unit = with(binding) {
            root.isVisible = item != null
            if (item == null) return@with
            val context = root.context
            gameName.text = item.gameName ?: context.getString(R.string.browse)
            val tags = item.tags?.split(',').orEmpty()
            val languages = item.languages?.split(',').orEmpty()
            val labels = tags.map { "#$it" } + languages.map { context.filterLanguageName(it) }
            val excluded = drafts[item.id]?.takeIf {
                it.tags == item.tags && it.languages == item.languages
            }?.excluded.orEmpty().toMutableSet()
            fun selection(): SavedFilter {
                val chosenTags = tags.filterIndexed { i, _ -> i !in excluded }
                val chosenLanguages = languages.filterIndexed { i, _ -> i + tags.size !in excluded }
                return SavedFilter(
                    item.gameId, item.gameSlug, item.gameName,
                    chosenTags.joinToString(",").ifBlank { null },
                    chosenLanguages.joinToString(",").ifBlank { null },
                ).apply { id = item.id }
            }
            fun refresh() {
                actions.isVisible = excluded.isNotEmpty()
                resetFilters.isVisible = actions.isVisible
                updateFilter.isEnabled = excluded.size < labels.size || item.gameId != null || item.gameSlug != null
            }
            criteria.removeAllViews()
            labels.forEachIndexed { index, label ->
                criteria.addView(Chip(context).apply {
                    text = label
                    isCheckable = true
                    isCheckedIconVisible = true
                    isChecked = index !in excluded
                    setOnCheckedChangeListener { _, checked ->
                        if (checked) excluded.remove(index) else excluded.add(index)
                        if (excluded.isEmpty()) drafts.remove(item.id)
                        else drafts[item.id] = FilterDraft(item.tags, item.languages, excluded.toSet())
                        refresh()
                    }
                })
            }
            refresh()
            root.setOnClickListener { browse(selection()) }
            tryFilters.setOnClickListener { browse(selection()) }
            updateFilter.setOnClickListener { saveChanges(selection()) }
            resetFilters.setOnClickListener {
                drafts.remove(item.id)
                bind(item)
            }
            root.setOnLongClickListener {
                deleteFilter(item)
                true
            }
            options.setOnClickListener { anchor ->
                PopupMenu(context, anchor).apply {
                    inflate(R.menu.bookmark_item)
                    setOnMenuItemClickListener {
                        if (it.itemId != R.id.delete) return@setOnMenuItemClickListener false
                        deleteFilter(item)
                        true
                    }
                    show()
                }
            }
        }
    }
}
