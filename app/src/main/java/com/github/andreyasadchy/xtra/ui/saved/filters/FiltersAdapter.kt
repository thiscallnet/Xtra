package com.github.andreyasadchy.xtra.ui.saved.filters

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.children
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

internal data class FilterDraft(
    val tags: String?,
    val languages: String?,
    val excluded: Set<Int>,
    val saving: Boolean = false,
)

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
            // Room can deliver the new row before or after the write returns. Only
            // release a successful save when the adapter has the new criteria.
            drafts[item.id]?.let {
                if (it.tags != item.tags || it.languages != item.languages) drafts.remove(item.id)
            }
            val excluded = drafts[item.id]?.excluded.orEmpty().toMutableSet()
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
                val editable = drafts[item.id]?.saving != true
                criteria.children.forEach { it.isEnabled = editable }
                resetFilters.isEnabled = editable
                options.isEnabled = editable
                root.isLongClickable = editable
                updateFilter.isEnabled = editable &&
                    (excluded.size < labels.size || item.gameId != null || item.gameSlug != null)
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
            root.setOnClickListener { browse(selection()) }
            tryFilters.setOnClickListener { browse(selection()) }
            updateFilter.setOnClickListener {
                val draft = drafts[item.id] ?: return@setOnClickListener
                if (draft.saving) return@setOnClickListener
                drafts[item.id] = draft.copy(saving = true)
                refresh()
                saveChanges(selection())
            }
            resetFilters.setOnClickListener {
                drafts.remove(item.id)
                bind(item)
            }
            root.setOnLongClickListener {
                deleteFilter(item)
                true
            }
            refresh()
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
