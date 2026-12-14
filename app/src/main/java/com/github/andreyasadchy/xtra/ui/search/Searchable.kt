package com.github.andreyasadchy.xtra.ui.search

interface Searchable {
    /** Render available local matches while the network search is still debounced. */
    fun previewQuery(query: String) {}
    fun search(query: String)
}
