package com.github.andreyasadchy.xtra.ui.following.streams

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.core.content.edit
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.RecyclerView
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.databinding.CommonRecyclerViewLayoutBinding
import com.github.andreyasadchy.xtra.databinding.SortBarBinding
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.ui.common.PagedListFragment
import com.github.andreyasadchy.xtra.ui.view.GridPage
import com.github.andreyasadchy.xtra.ui.common.PagerScrollStateAware
import com.github.andreyasadchy.xtra.ui.common.Scrollable
import com.github.andreyasadchy.xtra.ui.common.Sortable
import com.github.andreyasadchy.xtra.ui.common.FragmentHost
import com.github.andreyasadchy.xtra.ui.common.collectSelectedSortBar
import com.github.andreyasadchy.xtra.ui.common.installVisibleViewportStatePositioning
import com.github.andreyasadchy.xtra.ui.common.isCurrentSortPage
import com.github.andreyasadchy.xtra.ui.common.StreamFeedScreenController
import com.github.andreyasadchy.xtra.ui.common.StreamPreloadViewportController
import com.github.andreyasadchy.xtra.ui.common.StreamsSortDialog
import com.github.andreyasadchy.xtra.ui.following.streams.FollowedStreamsViewModel.Companion.FollowedStreamsViewModelFactory
import com.github.andreyasadchy.xtra.ui.main.MainActivity
import com.github.andreyasadchy.xtra.ui.top.TopStreamsFragmentDirections
import com.github.andreyasadchy.xtra.repository.streamfeed.RefreshReason
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job

class FollowedStreamsFragment : PagedListFragment(), Scrollable, PagerScrollStateAware, Sortable, StreamsSortDialog.OnFilter {

    override val initializeWithoutNetwork = true

    private var staleNotice: Snackbar? = null
    private var _binding: CommonRecyclerViewLayoutBinding? = null
    private val binding get() = _binding!!
    private val viewModel: FollowedStreamsViewModel by viewModels { FollowedStreamsViewModelFactory }
    private lateinit var streamsAdapter: FollowingStreamsListAdapter
    private lateinit var streamFeedScreenController: StreamFeedScreenController
    private lateinit var streamPreloadViewportController: StreamPreloadViewportController

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = CommonRecyclerViewLayoutBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val content = binding.errorContent
        val normalPadding = content.paddingTop
        val density = resources.displayMetrics.density
        binding.installVisibleViewportStatePositioning(viewLifecycleOwner) { height ->
            val padding = if (height < 160 * density) (8 * density).toInt() else normalPadding
            if (content.paddingTop != padding) content.updatePadding(top = padding, bottom = padding)
        }
        val selectTag: (String) -> Unit = {
            findNavController().navigate(
                TopStreamsFragmentDirections.actionGlobalTopFragment(
                    tags = arrayOf(it),
                )
            )
        }
        streamsAdapter = FollowingStreamsListAdapter(
            fragment = this,
            selectTag = selectTag,
            compact = requireContext().prefs().getString(C.COMPACT_STREAMS, "disabled") != "disabled",
        )
        setAdapter(binding.recyclerView, streamsAdapter)
        binding.recyclerView.usePageGrid(GridPage.FOLLOWED_STREAMS)
        streamPreloadViewportController = StreamPreloadViewportController(
            fragment = this,
            coordinator = (requireActivity().application as XtraApp).xtraModule.streamPreloadCoordinatorLazy,
            viewportKey = "followed-streams",
            recyclerView = binding.recyclerView,
            streamAtPosition = streamsAdapter::itemAt,
        ).also { it.start() }
        streamFeedScreenController = StreamFeedScreenController(
            fragment = this,
            coordinator = viewModel.refreshCoordinator,
            specProvider = viewModel::currentFeedSpec,
        ).also { it.start() }
        ViewCompat.setOnApplyWindowInsetsListener(view) { _, windowInsets ->
            if (activity?.findViewById<LinearLayout>(R.id.navBarContainer)?.isVisible == false) {
                val insets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
                binding.recyclerView.updatePadding(bottom = insets.bottom)
            }
            WindowInsetsCompat.CONSUMED
        }
    }

    override fun initialize() {
        viewModel.syncCurrentAccount()
        streamFeedScreenController.onSpecChanged(force = false, reason = RefreshReason.SCREEN_VISIBLE)
        viewLifecycleOwner.lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                var lastRows: List<Stream>? = null
                viewModel.flow.combine(networkAvailable) { snapshot, online -> snapshot to (online == false) }
                    .collect { (snapshot, offline) ->
                        if (lastRows !== snapshot.streams) {
                            streamsAdapter.submitStreams(snapshot.streams)
                            lastRows = snapshot.streams
                        }
                        renderStatus(snapshot, offline)
                    }
            }
        }
        initializeListAdapter(
            binding = binding,
            onRefresh = ::refresh,
            enableScrollTopButton = false,
        )
        binding.recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dy <= 0 || streamsAdapter.itemCount == 0) return
                val layoutManager = recyclerView.layoutManager as? androidx.recyclerview.widget.LinearLayoutManager ?: return
                if (layoutManager.findLastVisibleItemPosition() >= streamsAdapter.itemCount - APPEND_THRESHOLD) {
                    viewModel.appendNextPage()
                }
            }
        })
    }

    private fun refresh() {
        binding.swipeRefresh.isRefreshing = true
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.refreshCurrent(RefreshReason.USER_PULL, force = true).join()
            binding.swipeRefresh.isRefreshing = false
        }
    }

    private fun renderStatus(snapshot: FollowedSnapshot, offline: Boolean) = with(binding) {
        val empty = snapshot.streams.isEmpty()
        val loading = !offline && snapshot.status == FollowedStatus.LOADING
        progressBar.isVisible = loading && !swipeRefresh.isRefreshing
        errorContainer.isVisible = empty && !loading
        if (errorContainer.isVisible) {
            val browse = !offline && snapshot.status != FollowedStatus.FAILED
            errorMessage.setText(when {
                offline -> R.string.no_connection
                snapshot.status == FollowedStatus.FAILED -> R.string.list_load_error
                snapshot.status == FollowedStatus.NO_FOLLOWS -> R.string.following_channels_empty
                else -> R.string.following_no_live_channels
            })
            retryButton.setText(if (browse) R.string.browse else R.string.retry)
            retryButton.setOnClickListener {
                if (browse) (requireActivity() as MainActivity).openBrowse()
                else refresh()
            }
        }
        if (snapshot.status == FollowedStatus.CACHED && !offline) {
            if (staleNotice == null) {
                staleNotice = Snackbar.make(recyclerView, R.string.list_refresh_error, Snackbar.LENGTH_LONG)
                    .setAction(R.string.retry) { refresh() }.also { it.show() }
            }
        } else {
            staleNotice?.dismiss()
            staleNotice = null
        }
    }

    private var sortBarJob: Job? = null

    override fun setupSortBar(sortBar: SortBarBinding) {
        if (view == null || (parentFragment as? FragmentHost)?.currentFragment !== this) return
        sortBar.root.visibility = View.VISIBLE
        sortBar.root.setOnClickListener {
            if (!isCurrentSortPage()) return@setOnClickListener
            StreamsSortDialog.newInstance(
                sort = viewModel.sort,
                tags = emptyArray(),
                languages = emptyArray(),
                showFilters = false,
            ).show(childFragmentManager, null)
        }
        sortBarJob?.cancel()
        sortBarJob = collectSelectedSortBar(sortBar, viewModel.sortText)
    }

    override fun onChange(
        sort: String,
        sortText: CharSequence,
        tags: Array<String>,
        languages: Array<String>,
        changed: Boolean,
        saveFilters: Boolean,
        saveSort: Boolean,
        saveDefault: Boolean,
    ) {
        if (!isAdded) return
        if (saveDefault) {
            requireContext().prefs().edit { putString(C.UI_STREAM_SORT, sort) }
        }
        if (changed || saveDefault) viewModel.setSort(sort)
        if (changed) streamFeedScreenController.onSpecChanged(force = true)
    }

    override fun deleteSavedSort() = Unit

    override fun scrollToTop() {
        binding.recyclerView.scrollToPosition(0)
    }

    override fun onNetworkRestored() {
        viewModel.refreshCurrent(RefreshReason.NETWORK_RESTORED, force = true)
    }

    override fun onPagerScrollStateChanged(scrolling: Boolean) {
        if (::streamPreloadViewportController.isInitialized) {
            streamPreloadViewportController.onParentScrollStateChanged(scrolling)
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.syncCurrentAccount()
        if (::streamFeedScreenController.isInitialized) {
            streamFeedScreenController.onResume()
        }
        if (::streamPreloadViewportController.isInitialized) {
            streamPreloadViewportController.onResume()
        }
    }

    override fun onPause() {
        if (::streamFeedScreenController.isInitialized) {
            streamFeedScreenController.onPause()
        }
        if (::streamPreloadViewportController.isInitialized) {
            streamPreloadViewportController.onPause()
        }
        staleNotice?.dismiss()
        staleNotice = null
        super.onPause()
    }

    override fun onDestroyView() {
        sortBarJob?.cancel()
        sortBarJob = null
        if (::streamFeedScreenController.isInitialized) {
            streamFeedScreenController.onDestroyView()
        }
        if (::streamPreloadViewportController.isInitialized) {
            streamPreloadViewportController.stop()
        }
        super.onDestroyView()
        _binding = null
    }

    private companion object {
        const val APPEND_THRESHOLD = 5
    }
}


