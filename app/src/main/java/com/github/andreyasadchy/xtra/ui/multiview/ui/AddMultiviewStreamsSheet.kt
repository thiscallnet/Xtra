package com.github.andreyasadchy.xtra.ui.multiview.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.paging.LoadState
import androidx.recyclerview.widget.LinearLayoutManager
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.FragmentAddMultiviewStreamsBinding
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.ui.following.streams.FollowedStreamsViewModel
import com.github.andreyasadchy.xtra.ui.multiview.MultiviewFragment
import com.google.android.material.chip.Chip
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.R as MaterialR
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class AddMultiviewStreamsSheet : BottomSheetDialogFragment() {
    private var _binding: FragmentAddMultiviewStreamsBinding? = null
    private val binding get() = _binding!!
    private val followedStreamsViewModel: FollowedStreamsViewModel by viewModels {
        FollowedStreamsViewModel.FollowedStreamsViewModelFactory
    }
    private lateinit var selection: MultiviewSelection
    private var lookup: Job? = null
    private var followsEmpty = false
    private lateinit var adapter: MultiviewPickerAdapter
    private var submitted = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val excluded = requireArguments().getStringArrayList(ARG_EXCLUDED).orEmpty().toSet()
        val maxSelection = requireArguments().getInt(ARG_MAX_SELECTION, 1).coerceAtLeast(1)
        selection = MultiviewSelection(excluded, maxSelection)
        @Suppress("DEPRECATION")
        savedInstanceState?.getParcelableArrayList<Stream>(KEY_SELECTED)?.forEach { stream ->
            selection.add(stream)
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View {
        _binding = FragmentAddMultiviewStreamsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        adapter = MultiviewPickerAdapter(
            isExcluded = selection::isExcluded,
            canAdd = { !selection.full },
            isSelected = selection::contains,
            onClick = ::toggleSelection,
        )
        binding.streamList.layoutManager = LinearLayoutManager(requireContext())
        binding.streamList.adapter = adapter
        binding.pickerLimit.text = getString(R.string.multiview_picker_limit, selection.limit)
        binding.cancelButton.setOnClickListener { dismiss() }
        binding.addButton.setOnClickListener { submitSelection() }
        binding.errorState.setOnClickListener { adapter.retry() }
        binding.searchInput.doAfterTextChanged {
            lookup?.cancel()
            lookup = null
            binding.searchInputLayout.error = null
            updateActions()
        }
        binding.searchButton.setOnClickListener { lookupChannel() }
        binding.searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                lookupChannel()
                true
            } else {
                false
            }
        }
        updateSelectionUi()

        viewLifecycleOwner.lifecycleScope.launch {
            followedStreamsViewModel.pagingFlow.collectLatest { adapter.submitData(it) }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            adapter.loadStateFlow.collectLatest { states ->
                val loading = states.refresh is LoadState.Loading
                val error = states.refresh is LoadState.Error
                binding.loading.isVisible = loading
                binding.errorState.isVisible = error && adapter.itemCount == 0
                followsEmpty = states.refresh is LoadState.NotLoading && adapter.itemCount == 0
                binding.emptyState.isVisible = followsEmpty && selection.streams.isEmpty()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // The status bar remains over the black Multiview surface behind this sheet.
        dialog?.window?.let { window ->
            WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = false
        }
        dialog?.findViewById<View>(MaterialR.id.design_bottom_sheet)?.let { sheet ->
            BottomSheetBehavior.from(sheet).state = BottomSheetBehavior.STATE_EXPANDED
        }
    }

    private fun toggleSelection(stream: Stream) {
        if (!selection.remove(stream)) selection.add(stream)
        // Removing a chip can make a duplicate or capacity error obsolete.
        binding.searchInputLayout.error = null
        updateSelectionUi()
    }

    private fun updateActions() {
        binding.searchButton.isEnabled = !selection.full && lookup == null
        binding.addButton.isEnabled = selection.streams.isNotEmpty() && lookup == null
    }

    private fun updateSelectionUi() = with(binding) {
        adapter.refreshSelection()
        val count = selection.streams.size
        selectedCount.text = getString(R.string.multiview_picker_selected, count)
        addButton.text = getString(R.string.multiview_picker_add, count)
        updateActions()
        emptyState.isVisible = followsEmpty && count == 0
        selectionScroll.isVisible = count > 0
        selectedChannels.removeAllViews()
        selection.streams.forEach { stream ->
            val label = stream.channelName?.takeIf { it.isNotBlank() } ?: stream.channelLogin ?: stream.channelId ?: stream.id
            selectedChannels.addView(Chip(root.context).apply {
                text = label
                isCheckable = false
                setCloseIconResource(R.drawable.ic_close)
                isCloseIconVisible = true
                closeIconContentDescription = "${getString(R.string.multiview_remove_stream)} · $label"
                setOnCloseIconClickListener { toggleSelection(stream) }
            })
        }
    }

    private fun lookupChannel() {
        if (lookup != null || selection.full) return
        val login = binding.searchInput.text?.toString()?.trim()?.removePrefix("@").orEmpty().lowercase()
        if (login.isBlank()) {
            binding.searchInputLayout.error = getString(R.string.multiview_picker_manual_error)
            return
        }
        val host = parentFragment as? MultiviewFragment ?: return
        binding.searchInputLayout.error = null
        lookup = viewLifecycleOwner.lifecycleScope.launch(start = CoroutineStart.LAZY) {
            val result = try {
                host.resolveManualStream(login)
            } finally {
                if (lookup === coroutineContext[Job]) {
                    lookup = null
                    _binding?.let { updateActions() }
                }
            }
            ensureActive()
            if (result.isFailure) {
                binding.searchInputLayout.error = getString(R.string.list_load_error)
                return@launch
            }
            val stream = result.getOrNull()
            when (stream?.let(selection::add) ?: MultiviewSelection.Result.UNAVAILABLE) {
                MultiviewSelection.Result.UNAVAILABLE ->
                    binding.searchInputLayout.error = getString(R.string.multiview_stream_not_found)
                MultiviewSelection.Result.DUPLICATE ->
                    binding.searchInputLayout.error = getString(R.string.multiview_picker_already_added)
                MultiviewSelection.Result.FULL ->
                    binding.searchInputLayout.error = binding.pickerLimit.text
                MultiviewSelection.Result.ADDED -> {
                    binding.searchInput.text?.clear()
                    dialog?.window?.let { window ->
                        WindowCompat.getInsetsController(window, binding.searchInput).hide(WindowInsetsCompat.Type.ime())
                    }
                    updateSelectionUi()
                    val scroll = binding.selectionScroll
                    scroll.post {
                        scroll.fullScroll(if (scroll.layoutDirection == View.LAYOUT_DIRECTION_RTL) View.FOCUS_LEFT else View.FOCUS_RIGHT)
                    }
                }
            }
        }
        updateActions()
        lookup?.start()
    }

    private fun submitSelection() {
        if (selection.streams.isEmpty() || lookup != null || submitted) return
        submitted = true
        parentFragmentManager.setFragmentResult(RESULT_KEY, Bundle().apply {
            putParcelableArrayList(RESULT_STREAMS, ArrayList(selection.streams))
        })
        dismiss()
    }

    override fun onDismiss(dialog: android.content.DialogInterface) {
        lookup?.cancel()
        if (!submitted) {
            parentFragmentManager.setFragmentResult(DISMISSED_KEY, Bundle())
        }
        super.onDismiss(dialog)
    }

    override fun onDestroyView() {
        lookup?.cancel()
        lookup = null
        binding.streamList.adapter = null
        _binding = null
        super.onDestroyView()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putParcelableArrayList(KEY_SELECTED, ArrayList(selection.streams))
        super.onSaveInstanceState(outState)
    }

    companion object {
        const val TAG = "multiview_add_streams"
        const val RESULT_KEY = "multiview_add_streams_result"
        const val RESULT_STREAMS = "multiview_added_streams"
        const val DISMISSED_KEY = "multiview_add_streams_dismissed"
        private const val ARG_EXCLUDED = "multiview_excluded_streams"
        private const val ARG_MAX_SELECTION = "multiview_max_selection"
        private const val KEY_SELECTED = "multiview_selected_streams"

        fun newInstance(excluded: List<String>, maxSelection: Int): AddMultiviewStreamsSheet {
            return AddMultiviewStreamsSheet().apply {
                arguments = Bundle().apply {
                    putStringArrayList(ARG_EXCLUDED, ArrayList(excluded))
                    putInt(ARG_MAX_SELECTION, maxSelection)
                }
            }
        }
    }
}
