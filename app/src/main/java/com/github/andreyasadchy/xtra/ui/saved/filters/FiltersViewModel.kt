package com.github.andreyasadchy.xtra.ui.saved.filters

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.cachedIn
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.model.ui.SavedFilter
import com.github.andreyasadchy.xtra.repository.SavedFiltersRepository
import kotlinx.coroutines.launch

class FiltersViewModel(
    private val savedFiltersRepository: SavedFiltersRepository,
) : ViewModel() {

    // Keep drafts while trying a filter in Browse, including when the pager recreates the tab.
    internal val drafts = mutableMapOf<Int, FilterDraft>()

    val flow = Pager(
        PagingConfig(pageSize = 30, prefetchDistance = 3, initialLoadSize = 30),
    ) {
        savedFiltersRepository.getAll()
    }.flow.cachedIn(viewModelScope)

    suspend fun update(item: SavedFilter): Boolean {
        val updated = savedFiltersRepository.update(item)
        if (updated) drafts.remove(item.id)
        return updated
    }

    fun delete(item: SavedFilter) {
        viewModelScope.launch {
            savedFiltersRepository.delete(item)
            drafts.remove(item.id)
        }
    }

    companion object {
        val FiltersViewModelFactory = viewModelFactory {
            initializer {
                val application = (this[APPLICATION_KEY] as XtraApp)
                val xtraModule = application.xtraModule
                FiltersViewModel(xtraModule.savedFiltersRepository)
            }
        }
    }
}