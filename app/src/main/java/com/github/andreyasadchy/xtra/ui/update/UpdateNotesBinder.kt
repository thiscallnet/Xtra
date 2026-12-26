package com.github.andreyasadchy.xtra.ui.update

import android.content.Context
import android.widget.LinearLayout
import android.widget.TextView
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.util.updater.ChangeItem
import com.github.andreyasadchy.xtra.util.updater.ChangeKind
import com.github.andreyasadchy.xtra.util.updater.UpdateRelease

object UpdateNotesBinder {
    fun bind(container: LinearLayout, release: UpdateRelease?, maxItems: Int? = null): Int {
        container.removeAllViews()
        return append(container, release, maxItems)
    }

    fun bindHistory(
        container: LinearLayout,
        releases: List<UpdateRelease>,
        maxItems: Int? = null,
        currentRelease: UpdateRelease? = null,
    ): Int {
        container.removeAllViews()
        var itemCount = 0
        releases.forEachIndexed { index, release ->
            // A single visible group can belong to an older build when the latest is internal.
            if (releases.size > 1 || release.id != currentRelease?.id) {
                addReleaseTitle(container, release, addTopMargin = index > 0)
            }
            itemCount += append(container, release, maxItems)
        }
        return itemCount
    }

    private fun append(container: LinearLayout, release: UpdateRelease?, maxItems: Int?): Int {
        if (release == null) return 0

        val items = release.structuredReleaseNotes.items.let { notes ->
            maxItems?.let(notes::take) ?: notes
        }
        if (items.isEmpty()) {
            addText(container, container.context.getString(R.string.update_no_release_notes))
        } else {
            listOf(ChangeKind.NEW, ChangeKind.IMPROVED, ChangeKind.FIXED, ChangeKind.SECURITY, ChangeKind.OTHER)
                .forEach { kind ->
                    val grouped = items.filter { it.kind == kind }
                    if (grouped.isNotEmpty()) addGroup(container, kind, grouped)
                }
        }
        return items.size
    }

    private fun addReleaseTitle(container: LinearLayout, release: UpdateRelease, addTopMargin: Boolean) {
        container.addView(TextView(container.context).apply {
            text = buildString {
                append(release.displayVersion)
                release.publishedAt?.substringBefore('T')?.takeIf { it.isNotBlank() }?.let {
                    append(container.context.getString(R.string.update_meta_separator))
                    append(it)
                }
            }
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleSmall)
            if (addTopMargin) {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = container.context.dp(18) }
            }
        })
    }

    private fun addGroup(container: LinearLayout, kind: ChangeKind, items: List<ChangeItem>) {
        val context = container.context
        val title = TextView(context).apply {
            text = context.getString(
                when (kind) {
                    ChangeKind.NEW -> R.string.update_section_new
                    ChangeKind.IMPROVED -> R.string.update_section_improved
                    ChangeKind.FIXED -> R.string.update_section_fixed
                    ChangeKind.SECURITY -> R.string.update_section_security
                    ChangeKind.OTHER -> R.string.update_section_other
                },
            )
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleSmall)
        }
        container.addView(title)
        items.forEach { item ->
            addText(container, context.getString(R.string.update_release_note_item, item.text), topMarginDp = 5)
        }
    }

    private fun addText(container: LinearLayout, value: String, topMarginDp: Int = 0) {
        container.addView(TextView(container.context).apply {
            text = value
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
            if (topMarginDp > 0) {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = container.context.dp(topMarginDp) }
            }
        })
    }

    private fun Context.dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
