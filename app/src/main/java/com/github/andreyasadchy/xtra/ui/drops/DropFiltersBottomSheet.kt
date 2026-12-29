package com.github.andreyasadchy.xtra.ui.drops

import android.app.Dialog
import android.os.Build
import android.os.Bundle
import android.os.Parcelable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.widget.SearchView
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.databinding.DialogDropFiltersBinding
import com.github.andreyasadchy.xtra.databinding.ItemDropFilterBinding
import com.github.andreyasadchy.xtra.model.ui.DropStreamFilter
import com.github.andreyasadchy.xtra.model.ui.TwitchDrop
import com.github.andreyasadchy.xtra.model.ui.TwitchDropCampaign
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class DropFiltersBottomSheet : BottomSheetDialogFragment() {
    private var _binding: DialogDropFiltersBinding? = null
    private val binding get() = _binding!!
    private lateinit var adapter: DropFilterAdapter
    private var campaigns = emptyList<TwitchDropCampaign>()
    private var inventory = emptyList<TwitchDrop>()
    private var cachedOptions: DropFilterOptions? = null
    private var selectedKeys = emptySet<String>()
    private var query = ""
    private var loading = true
    private var failed = false

    private val repository
        get() = (requireContext().applicationContext as XtraApp).xtraModule.dropsRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        selectedKeys = savedInstanceState?.getStringArrayList(SELECTED_KEYS)?.toSet()
            ?: dropFilterKeys(initialFilters())
        query = savedInstanceState?.getString(QUERY).orEmpty()
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog =
        super.onCreateDialog(savedInstanceState).also { dialog ->
            dialog.setOnShowListener {
                dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.let { sheet ->
                    BottomSheetBehavior.from(sheet).apply {
                        skipCollapsed = true
                        state = BottomSheetBehavior.STATE_EXPANDED
                    }
                }
            }
        }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = DialogDropFiltersBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        adapter = DropFilterAdapter { key ->
            selectedKeys = if (key in selectedKeys) selectedKeys - key else selectedKeys + key
            render()
        }
        binding.list.adapter = adapter
        binding.list.layoutManager = LinearLayoutManager(requireContext())
        binding.searchView.setQuery(query, false)
        binding.searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(newQuery: String): Boolean = false

            override fun onQueryTextChange(newQuery: String): Boolean {
                query = newQuery.trim()
                render()
                return true
            }
        })
        binding.cancel.setOnClickListener { dismiss() }
        binding.retry.setOnClickListener { refresh(force = true) }
        binding.apply.setOnClickListener {
            val filters = selectedFilters()
            if (filters.isEmpty()) {
                render()
                return@setOnClickListener
            }
            parentFragmentManager.setFragmentResult(
                RESULT_KEY,
                Bundle().apply {
                    putParcelableArrayList(FILTERS_KEY, ArrayList(filters))
                },
            )
            dismiss()
        }
        render()

        viewLifecycleOwner.lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    repository.dashboard.collect { value ->
                        campaigns = value
                        cachedOptions = null
                        selectedKeys = expandCampaignKeys(selectedKeys, campaigns)
                        render()
                    }
                }
                launch {
                    repository.inventory.collect { state ->
                        inventory = state.drops
                        cachedOptions = null
                        render()
                    }
                }
            }
        }
        refresh(force = false)
    }

    private fun refresh(force: Boolean) {
        loading = true
        failed = false
        render()
        viewLifecycleOwner.lifecycleScope.launch {
            failed = try {
                withTimeoutOrNull(45_000L) { repository.refreshDashboard(force) } == null ||
                    repository.dashboardError.value != null
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                true
            }
            loading = false
            render()
        }
    }

    private fun render() {
        if (_binding == null) return
        val options = options()
        val empty = options.isEmpty()
        binding.loading.isVisible = loading && empty
        binding.empty.isVisible = !loading && empty
        binding.empty.setText(when {
            failed -> R.string.drops_load_failed
            !repository.inventory.value.authenticated -> R.string.drops_sign_in_required
            else -> R.string.search_drops_filter_empty
        })
        binding.retry.isVisible = failed && empty
        binding.list.isVisible = !empty
        // The text filter can hide a selection without clearing it.
        binding.apply.isEnabled = selectedKeys.isNotEmpty() &&
            (if (query.isBlank()) options else options(filterQuery = "")).any { it.key in selectedKeys }
        adapter.submitList(options, selectedKeys)
    }

    private fun options(filterQuery: String = query): List<DropFilterOption> {
        val options = cachedOptions ?: DropFilterOptions(campaigns, inventory, getString(R.string.drops))
            .also { cachedOptions = it }
        return options.matching(filterQuery)
    }

    private fun selectedFilters(): List<DropStreamFilter> =
        selectedDropFilters(options(filterQuery = ""), selectedKeys)

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putStringArrayList(SELECTED_KEYS, ArrayList(selectedKeys))
        outState.putString(QUERY, query)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroyView() {
        cachedOptions = null
        binding.list.adapter = null
        _binding = null
        super.onDestroyView()
    }

    private fun initialFilters(): List<DropStreamFilter> =
        arguments?.parcelableArrayList<DropStreamFilter>(INITIAL_FILTERS).orEmpty()

    companion object {
        const val TAG = "drop-filters"
        const val RESULT_KEY = "drop-filters-result"
        const val FILTERS_KEY = "drop-filters"
        private const val INITIAL_FILTERS = "initial-filters"
        private const val SELECTED_KEYS = "selected-keys"
        private const val QUERY = "query"

        fun newInstance(filters: List<DropStreamFilter>) = DropFiltersBottomSheet().apply {
            arguments = Bundle().apply {
                putParcelableArrayList(INITIAL_FILTERS, ArrayList(filters))
            }
        }
    }
}

private class DropFilterAdapter(
    private val onToggle: (String) -> Unit,
) : RecyclerView.Adapter<DropFilterAdapter.ViewHolder>() {
    private var options = emptyList<DropFilterOption>()
    private var selectedKeys = emptySet<String>()

    fun submitList(value: List<DropFilterOption>, selected: Set<String>) {
        val previous = selectedKeys
        selectedKeys = selected
        if (options != value) {
            options = value
            notifyDataSetChanged()
        } else if (previous != selected) {
            options.forEachIndexed { index, option ->
                if ((option.key in previous) != (option.key in selected)) notifyItemChanged(index, SELECTION_CHANGED)
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder = ViewHolder(
        ItemDropFilterBinding.inflate(LayoutInflater.from(parent.context), parent, false),
    )

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(options[position], options[position].key in selectedKeys, onToggle)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isNotEmpty() && payloads.all { it === SELECTION_CHANGED }) {
            val key = options[position].key
            holder.bindSelection(key, key in selectedKeys, onToggle)
        } else {
            onBindViewHolder(holder, position)
        }
    }

    override fun getItemCount(): Int = options.size

    private companion object {
        val SELECTION_CHANGED = Any()
    }

    class ViewHolder(private val binding: ItemDropFilterBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(option: DropFilterOption, selected: Boolean, onToggle: (String) -> Unit) {
            val context = binding.root.context
            binding.title.text = option.name ?: context.getString(R.string.drops)
            binding.subtitle.text = listOfNotNull(
                option.campaignName,
                option.gameName,
                option.requiredMinutesWatched.takeIf { it > 0 }?.let {
                    if (option.currentMinutesWatched > 0) {
                        context.getString(
                            R.string.stream_drops_progress_minutes,
                            option.currentMinutesWatched,
                            it,
                        )
                    } else {
                        context.getString(R.string.stream_drops_watch_requirement, it)
                    }
                },
            ).distinct().joinToString(" · ")
            binding.progress.isVisible = option.requiredMinutesWatched > 0 && option.currentMinutesWatched > 0
            binding.progress.progress = option.progressPercent
            bindSelection(option.key, selected, onToggle)
            binding.card.setOnClickListener { onToggle(option.key) }
            binding.image.contentDescription = option.name
            binding.image.loadDropImage(option.imageUrl, com.github.andreyasadchy.xtra.model.ui.TwitchDropImageSource.ORIGINAL)
        }

        fun bindSelection(key: String, selected: Boolean, onToggle: (String) -> Unit) {
            binding.selected.setOnCheckedChangeListener(null)
            binding.selected.isChecked = selected
            binding.selected.setOnCheckedChangeListener { _, _ -> onToggle(key) }
        }
    }
}

private inline fun <reified T : Parcelable> Bundle.parcelableArrayList(key: String): ArrayList<T>? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        getParcelableArrayList(key, T::class.java)
    } else {
        @Suppress("DEPRECATION")
        getParcelableArrayList(key)
    }
