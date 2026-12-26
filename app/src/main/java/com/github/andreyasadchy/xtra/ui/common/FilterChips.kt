package com.github.andreyasadchy.xtra.ui.common

import android.widget.LinearLayout
import androidx.core.view.isVisible
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.SortBarBinding
import com.google.android.material.chip.Chip

/** Edits only the current feed. Keep identifiers separate from the localized labels. */
internal fun <T> SortBarBinding.showFilterChips(
    tags: List<T>,
    languages: List<String>,
    tagName: (T) -> String = { it.toString() },
    applyFilters: (List<T>, List<String>) -> Unit,
) {
    val context = root.context
    filterChips.removeAllViews()
    filterScroll.isVisible = tags.isNotEmpty() || languages.isNotEmpty()
    if (!filterScroll.isVisible) return
    fun chip(title: String, remove: Boolean = true, action: () -> Unit) {
        val chip = Chip(context).apply {
            text = title
            isCheckable = false
            if (remove) {
                setCloseIconResource(R.drawable.ic_close)
                isCloseIconVisible = true
                setOnCloseIconClickListener { action() }
                setOnClickListener { root.performClick() }
            } else {
                setOnClickListener { action() }
            }
        }
        filterChips.addView(chip, LinearLayout.LayoutParams(-2, -2).apply {
            marginEnd = (6 * context.resources.displayMetrics.density).toInt()
        })
    }
    if (tags.size + languages.size > 1) {
        chip(context.getString(R.string.filter_clear_all), remove = false) { applyFilters(emptyList(), emptyList()) }
    }
    tags.forEachIndexed { index, tag ->
        chip("#" + tagName(tag)) { applyFilters(tags.filterIndexed { i, _ -> i != index }, languages) }
    }
    if (languages.isNotEmpty()) {
        val codes = context.resources.getStringArray(R.array.gqlUserLanguageValues)
        val names = context.resources.getStringArray(R.array.gqlUserLanguageEntries)
        languages.forEachIndexed { index, code ->
            chip(names.getOrNull(codes.indexOf(code)) ?: code) {
                applyFilters(tags, languages.filterIndexed { i, _ -> i != index })
            }
        }
    }
}
