package com.github.andreyasadchy.xtra.ui.statistics

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.repository.ViewingStatsRepository
import com.github.andreyasadchy.xtra.repository.ViewingStatsSnapshot
import com.github.andreyasadchy.xtra.util.viewingstats.ViewingStatsRange
import com.github.andreyasadchy.xtra.util.viewingstats.ViewingStatsRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.TimeZone

class StatisticsViewModel(
    private val repository: ViewingStatsRepository,
    private val recorder: ViewingStatsRecorder,
    private val categoryImageResolver: StatisticsCategoryImageResolver? = null,
) : ViewModel() {

    private val selectedRange = MutableStateFlow(ViewingStatsRange.LAST_7_DAYS)
    private val _uiState = MutableStateFlow(
        StatisticsUiState(
            range = ViewingStatsRange.LAST_7_DAYS,
            isLoading = true,
            snapshot = ViewingStatsSnapshot.empty(ViewingStatsRange.LAST_7_DAYS, null),
        )
    )
    val uiState: StateFlow<StatisticsUiState> = _uiState.asStateFlow()
    private val resetting = MutableStateFlow(false)
    private var bucketDetailJob: Job? = null

    /** One collector per visible tab. The first Room emission includes our own checkpoint. */
    suspend fun observeStatistics() {
        combine(selectedRange, resetting) { range, reset -> if (reset) null else range }
            .collectLatest { range ->
                if (range == null) return@collectLatest
                if (_uiState.value.range != range) {
                    _uiState.value = _uiState.value.copy(range = range, isLoading = true)
                }
                withContext(Dispatchers.IO) { recorder.flush() }
                repository.observeChanges().collectLatest { load(range) }
            }
    }

    fun selectRange(range: ViewingStatsRange) {
        bucketDetailJob?.cancel()
        selectedRange.value = range
        _uiState.value = _uiState.value.copy(selectedBucketIndex = -1, selectedBucketDetail = null)
    }

    fun selectBucket(index: Int) {
        val snapshot = _uiState.value.snapshot
        val bucket = snapshot.timeline.getOrNull(index) ?: return
        val bucketStart = bucket.startAt
        val bucketEnd = bucket.endAt
        bucketDetailJob?.cancel()
        _uiState.value = _uiState.value.copy(selectedBucketIndex = index, selectedBucketDetail = null)
        bucketDetailJob = viewModelScope.launch {
            val detail = withContext(Dispatchers.IO) {
                repository.loadBucketDetail(bucketStart, bucketEnd, TimeZone.getDefault())
            }
            currentCoroutineContext().ensureActive()
            val currentBucket = _uiState.value.snapshot.timeline.getOrNull(_uiState.value.selectedBucketIndex)
            if (currentBucket?.startAt == bucketStart && currentBucket.endAt == bucketEnd) {
                _uiState.value = _uiState.value.copy(selectedBucketDetail = detail)
            }
        }
    }

    fun resetStatistics() {
        if (resetting.value) return
        resetting.value = true
        bucketDetailJob?.cancel()
        _uiState.value = _uiState.value.copy(isLoading = true)
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    recorder.reset()
                    recorder.awaitIdle()
                }
            } finally {
                resetting.value = false
            }
        }
    }

    private suspend fun load(range: ViewingStatsRange) {
        val snapshot = withContext(Dispatchers.IO) {
            repository.loadStatistics(
                range = range,
                timeZone = TimeZone.getDefault(),
            ).let { data ->
                if (categoryImageResolver == null) data
                else data.copy(topCategories = categoryImageResolver.cached(data.topCategories))
            }
        }
        if (resetting.value || selectedRange.value != range) return
        val previousState = _uiState.value
        val previousBucket = previousState.snapshot.timeline.getOrNull(previousState.selectedBucketIndex)
        val selectedBucketIndex = previousBucket?.let { bucket ->
            snapshot.timeline.indexOfFirst { it.startAt == bucket.startAt && it.endAt == bucket.endAt }
        }?.takeIf { it >= 0 } ?: -1
        _uiState.value = StatisticsUiState(
            range = range,
            isLoading = false,
            snapshot = snapshot,
            selectedBucketIndex = selectedBucketIndex,
            selectedBucketDetail = if (selectedBucketIndex >= 0) previousState.selectedBucketDetail else null,
        )
        if (categoryImageResolver == null || snapshot.topCategories.isEmpty()) return
        val resolvedCategories = withContext(Dispatchers.IO) {
            categoryImageResolver.resolve(snapshot.topCategories)
        }
        if (!resetting.value && selectedRange.value == range && resolvedCategories != snapshot.topCategories) {
            _uiState.value = _uiState.value.copy(snapshot = snapshot.copy(topCategories = resolvedCategories))
        }
    }

    companion object {
        val StatisticsViewModelFactory = viewModelFactory {
            initializer {
                val application = this[APPLICATION_KEY] as XtraApp
                val module = application.xtraModule
                StatisticsViewModel(
                    repository = module.viewingStatsRepository,
                    recorder = module.viewingStatsRecorder,
                    categoryImageResolver = module.viewingStatsCategoryImageResolver,
                )
            }
        }
    }
}

data class StatisticsUiState(
    val range: ViewingStatsRange,
    val isLoading: Boolean,
    val snapshot: ViewingStatsSnapshot,
    val selectedBucketIndex: Int = -1,
    val selectedBucketDetail: com.github.andreyasadchy.xtra.repository.ViewingStatsDetailSnapshot? = null,
)
