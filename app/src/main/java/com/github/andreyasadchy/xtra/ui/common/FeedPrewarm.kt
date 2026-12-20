package com.github.andreyasadchy.xtra.ui.common

import androidx.paging.PagingDataAdapter
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/** Inspect a bounded window without copying the loaded pages or sending Paging access hints. */
internal inline fun <T : Any> PagingDataAdapter<T, *>.prewarmVisiblePage(
    recyclerView: RecyclerView,
    request: (T) -> Unit,
) {
    val first = (recyclerView.layoutManager as? LinearLayoutManager)?.findFirstVisibleItemPosition() ?: 0
    val start = first.coerceIn(0, (itemCount - 32).coerceAtLeast(0))
    for (index in start until minOf(itemCount, start + 32)) {
        peek(index)?.let(request)
    }
}
