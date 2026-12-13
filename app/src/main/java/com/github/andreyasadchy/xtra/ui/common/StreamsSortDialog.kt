package com.github.andreyasadchy.xtra.ui.common

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.RadioButton
import androidx.appcompat.widget.TooltipCompat
import androidx.core.view.isVisible
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.DialogStreamsSortBinding
import com.github.andreyasadchy.xtra.model.ui.Tag
import com.github.andreyasadchy.xtra.ui.game.streams.GameStreamsFragment
import com.github.andreyasadchy.xtra.ui.top.TopStreamsFragment
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.chip.Chip

class StreamsSortDialog : BottomSheetDialogFragment(), SearchTagsDialog.OnTagSelectedListener, SelectLanguagesDialog.OnSelectedLanguagesChanged {

    interface OnFilter {
        fun onChange(sort: String, sortText: CharSequence, tags: Array<String>, languages: Array<String>, changed: Boolean, saveFilters: Boolean, saveSort: Boolean, saveDefault: Boolean)
        fun deleteSavedSort()
    }

    companion object {
        const val MOST_WATCHED = "MOST_WATCHED"
        const val SORT_VIEWERS = "VIEWER_COUNT"
        const val SORT_VIEWERS_ASC = "VIEWER_COUNT_ASC"
        const val RECENT = "RECENT"
        const val RELEVANCE = "RELEVANCE"

        private const val SORT = "sort"
        private const val TAGS = "tags"
        private const val LANGUAGES = "languages"
        private const val SAVED = "saved"
        private const val SHOW_FILTERS = "showFilters"

        fun newInstance(
            sort: String?,
            tags: Array<String>?,
            languages: Array<String>?,
            saved: Boolean = false,
            showFilters: Boolean = true,
        ): StreamsSortDialog {
            return StreamsSortDialog().apply {
                arguments = Bundle().apply {
                    putString(SORT, sort)
                    putStringArray(TAGS, tags)
                    putStringArray(LANGUAGES, languages)
                    putBoolean(SAVED, saved)
                    putBoolean(SHOW_FILTERS, showFilters)
                }
            }
        }

        fun defaultSort(context: Context): String {
            return context.prefs().getString(C.UI_STREAM_SORT, RELEVANCE) ?: RELEVANCE
        }

        fun labelRes(sort: String): Int = when (sort) {
            MOST_WATCHED -> R.string.most_watched
            SORT_VIEWERS -> R.string.viewers_high
            SORT_VIEWERS_ASC -> R.string.viewers_low
            RECENT -> R.string.recent
            else -> R.string.recommended
        }
    }

    private var _binding: DialogStreamsSortBinding? = null
    private val binding get() = _binding!!
    private lateinit var listener: OnFilter
    private var hasSavedSort = false

    private var selectedTags = mutableListOf<String>()
    private var selectedLanguages: Array<String> = emptyArray()

    override fun onAttach(context: Context) {
        super.onAttach(context)
        listener = parentFragment as OnFilter
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        hasSavedSort = savedInstanceState?.takeIf { it.containsKey(SAVED) }?.getBoolean(SAVED)
            ?: requireArguments().getBoolean(SAVED)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = DialogStreamsSortBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val behavior = BottomSheetBehavior.from(view.parent as View)
        behavior.skipCollapsed = true
        behavior.state = BottomSheetBehavior.STATE_EXPANDED
        with(binding) {
            saveSort.setSingleLine(false)
            val args = requireArguments()
            val showFilters = args.getBoolean(SHOW_FILTERS, true)
            filtersTitle.isVisible = showFilters
            tagScroll.isVisible = showFilters
            selectTags.isVisible = showFilters
            selectLanguages.isVisible = showFilters
            saveFilters.isVisible = showFilters
            saveSortLayout.visibility = View.GONE
            when (parentFragment) {
                is GameStreamsFragment -> {
                    saveSortLayout.isVisible = parentFragment?.arguments?.getString(C.GAME_ID).isNullOrBlank() == false
                }
                is TopStreamsFragment -> {
                    saveSortLayout.visibility = View.GONE
                }
            }
            val originalSortId = when (args.getString(SORT)) {
                MOST_WATCHED -> R.id.most_watched
                SORT_VIEWERS -> R.id.viewers_high
                SORT_VIEWERS_ASC -> R.id.viewers_low
                RECENT -> R.id.recent
                RELEVANCE -> R.id.recommended
                else -> R.id.recommended
            }
            val originalTags = args.getStringArray(TAGS) ?: emptyArray()
            val originalLanguages = args.getStringArray(LANGUAGES) ?: emptyArray()
            deleteSavedSort.isVisible = hasSavedSort
            deleteSavedSort.contentDescription = getString(R.string.forget_tab_choices)
            TooltipCompat.setTooltipText(deleteSavedSort, deleteSavedSort.contentDescription)
            sort.check(originalSortId)
            selectedTags = (savedInstanceState?.getStringArray(TAGS) ?: originalTags).toMutableList()
            selectedLanguages = savedInstanceState?.getStringArray(LANGUAGES) ?: originalLanguages
            selectLanguages.showLanguageFilter(selectedLanguages)
            selectedTags.forEach { name ->
                tagGroup.addView(
                    Chip(requireContext()).apply {
                        text = name
                        isCloseIconVisible = true
                        setOnCloseIconClickListener {
                            selectedTags.remove(name)
                            tagGroup.removeView(this)
                        }
                    }
                )
            }
            selectTags.setOnClickListener {
                SearchTagsDialog.newInstance(false).show(childFragmentManager, null)
            }
            selectLanguages.setOnClickListener {
                SelectLanguagesDialog.newInstance(selectedLanguages).show(childFragmentManager, "closeOnPip")
            }
            saveFilters.setOnClickListener {
                applyFilters(originalSortId, originalTags, originalLanguages, saveFilters = true, saveSort = false, saveDefault = false)
                dismiss()
            }
            saveSort.setOnClickListener {
                applyFilters(originalSortId, originalTags, originalLanguages, saveFilters = false, saveSort = true, saveDefault = false)
                dismiss()
            }
            deleteSavedSort.setOnClickListener {
                listener.deleteSavedSort()
                hasSavedSort = false
                deleteSavedSort.visibility = View.GONE
            }
            saveDefault.setOnClickListener {
                applyFilters(originalSortId, originalTags, originalLanguages, saveFilters = false, saveSort = false, saveDefault = true)
                dismiss()
            }
            apply.setOnClickListener {
                applyFilters(originalSortId, originalTags, originalLanguages, saveFilters = false, saveSort = false, saveDefault = false)
                dismiss()
            }
        }
    }

    private fun applyFilters(originalSortId: Int, originalTags: Array<String>, originalLanguages: Array<String>, saveFilters: Boolean, saveSort: Boolean, saveDefault: Boolean) {
        with(binding) {
            val checkedSortId = sort.checkedRadioButtonId
            val tags = selectedTags.toTypedArray().sortedArray()
            val sortBtn = requireView().findViewById<RadioButton>(checkedSortId)
            listener.onChange(
                when (checkedSortId) {
                    R.id.recommended -> RELEVANCE
                    R.id.most_watched -> MOST_WATCHED
                    R.id.viewers_high -> SORT_VIEWERS
                    R.id.viewers_low -> SORT_VIEWERS_ASC
                    R.id.recent -> RECENT
                    else -> RELEVANCE
                },
                sortBtn.text,
                tags,
                selectedLanguages,
                checkedSortId != originalSortId || !tags.contentEquals(originalTags) || !selectedLanguages.contentEquals(originalLanguages),
                saveFilters,
                saveSort,
                saveDefault
            )
        }
    }

    override fun onTagSelected(tag: Tag) {
        tag.name?.let { name ->
            if (!selectedTags.contains(name)) {
                selectedTags.add(name)
                binding.tagGroup.addView(
                    Chip(requireContext()).apply {
                        text = name
                        isCloseIconVisible = true
                        setOnCloseIconClickListener {
                            selectedTags.remove(name)
                            binding.tagGroup.removeView(this)
                        }
                    }
                )
            }
        }
    }

    override fun onChange(languages: Array<String>) {
        selectedLanguages = languages
        binding.selectLanguages.showLanguageFilter(languages)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(SAVED, hasSavedSort)
        outState.putStringArray(TAGS, selectedTags.toTypedArray())
        outState.putStringArray(LANGUAGES, selectedLanguages)
        super.onSaveInstanceState(outState)
    }
}
