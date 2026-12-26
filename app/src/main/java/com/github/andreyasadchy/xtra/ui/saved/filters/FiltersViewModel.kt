package com.github.andreyasadchy.xtra.ui.saved.filters

import android.database.sqlite.SQLiteException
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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

internal data class FilterSaveResult(val id: Int, val updated: Boolean)

class FiltersViewModel(
    private val savedFiltersRepository: SavedFiltersRepository,
) : ViewModel() {

    // Keep drafts while trying a filter in Browse, including when the pager recreates the tab.
    internal val drafts = mutableMapOf<Int, FilterDraft>()
    private val results = Channel<FilterSaveResult>(Channel.BUFFERED)
    internal val saveResults = results.receiveAsFlow()

    val flow = Pager(
        PagingConfig(pageSize = 30, prefetchDistance = 3, initialLoadSize = 30),
    ) {
        savedFiltersRepository.getAll()
    }.flow.cachedIn(viewModelScope)

    fun update(item: SavedFilter) {
        val submitted = drafts[item.id] ?: return
        viewModelScope.launch {
            val updated = try {
                savedFiltersRepository.update(item)
            } catch (_: SQLiteException) {
                false
            }
            if (!updated && drafts[item.id] === submitted) {
                drafts[item.id] = submitted.copy(saving = false)
            }
            results.send(FilterSaveResult(item.id, updated))
        }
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
