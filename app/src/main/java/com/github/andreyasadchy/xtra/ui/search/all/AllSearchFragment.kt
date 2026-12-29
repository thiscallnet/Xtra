package com.github.andreyasadchy.xtra.ui.search.all

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.RecyclerView
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.CommonRecyclerViewLayoutBinding
import com.github.andreyasadchy.xtra.model.ui.SearchHistoryItem
import com.github.andreyasadchy.xtra.model.ui.ranked
import com.github.andreyasadchy.xtra.ui.common.BaseNetworkFragment
import com.github.andreyasadchy.xtra.ui.common.SectionLoadState
import com.github.andreyasadchy.xtra.ui.common.SectionStatus
import com.github.andreyasadchy.xtra.ui.search.SearchHistoryRecorder
import com.github.andreyasadchy.xtra.ui.search.SearchPagerFragment
import com.github.andreyasadchy.xtra.ui.search.SearchPagerViewModel
import com.github.andreyasadchy.xtra.ui.search.SearchPagerViewModel.Companion.SearchPagerViewModelFactory
import com.github.andreyasadchy.xtra.ui.search.SearchRow
import com.github.andreyasadchy.xtra.ui.search.SearchRowAdapter
import com.github.andreyasadchy.xtra.ui.search.SearchSection
import com.github.andreyasadchy.xtra.ui.search.Searchable
import com.github.andreyasadchy.xtra.ui.search.all.AllSearchViewModel.Companion.AllSearchViewModelFactory
import com.github.andreyasadchy.xtra.ui.search.sameAs
import com.github.andreyasadchy.xtra.ui.search.searchEntry
import com.github.andreyasadchy.xtra.ui.search.sectionOrder
import com.github.andreyasadchy.xtra.ui.search.streamEntry
import com.github.andreyasadchy.xtra.ui.search.topFollowedMatches
import com.github.andreyasadchy.xtra.ui.search.videoEntry
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch

/**
 * One search for everything: your own channels first, then the groups from Twitch ordered by what
 * the query most likely is (a channel, a category, or the title of a stream or video).
 */
class AllSearchFragment : BaseNetworkFragment(), Searchable {

    override val initializeWithoutNetwork = true

    private var _binding: CommonRecyclerViewLayoutBinding? = null
    private val binding get() = _binding!!
    private val viewModel: AllSearchViewModel by viewModels { AllSearchViewModelFactory }
    private val pagerViewModel: SearchPagerViewModel by viewModels({ requireParentFragment() }) { SearchPagerViewModelFactory }
    private val rowAdapter = SearchRowAdapter(
        onOpen = { SearchHistoryRecorder.open(this, it) },
        onAction = ::onRowAction,
    )

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = CommonRecyclerViewLayoutBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        with(binding) {
            recyclerView.itemAnimator = null
            recyclerView.setTemporarilySingleColumn(true)
            rowAdapter.stateRestorationPolicy = RecyclerView.Adapter.StateRestorationPolicy.PREVENT_WHEN_EMPTY
            recyclerView.adapter = ConcatAdapter(rowAdapter)
            swipeRefresh.isEnabled = false
            retryButton.setOnClickListener { viewModel.retry() }
        }
        ViewCompat.setOnApplyWindowInsetsListener(view) { _, windowInsets ->
            if (activity?.findViewById<LinearLayout>(R.id.navBarContainer)?.isVisible == false) {
                val insets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
                binding.recyclerView.updatePadding(bottom = insets.bottom)
            }
            WindowInsetsCompat.CONSUMED
        }
    }

    override fun initialize() {
        viewLifecycleOwner.lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // Rank once per input change, independently of the four remote responses.
                val preferences = requireContext().prefs()
                val local = combine(pagerViewModel.history, pagerViewModel.followed, viewModel.query) { history, followed, query ->
                    val recent = if (query.isNotBlank() && preferences.getBoolean(C.UI_STORE_RECENT_SEARCHES, true)) {
                        history.ranked(query).sortedBy { it.isVideo }.take(MAX_LOCAL)
                    } else emptyList()
                    val following = followed.topFollowedMatches(query, recent, MAX_LOCAL)
                    LocalMatches(query, recent, following)
                }.flowOn(Dispatchers.Default).conflate()
                combine(local, pagerViewModel.live, viewModel.remote, ::Snapshot).collectLatest(::render)
            }
        }
    }

    override fun previewQuery(query: String) = viewModel.previewQuery(query)

    override fun search(query: String) {
        if (query.isNotBlank()) pagerViewModel.ensureFollowedLoaded()
        viewModel.setQuery(query)
    }

    override fun onNetworkRestored() {
        if (viewModel.remote.value.failed) viewModel.retry()
    }

    private class LocalMatches(
        val query: String,
        val recent: List<SearchHistoryItem>,
        val following: List<SearchHistoryItem>,
    )

    private class Snapshot(
        val local: LocalMatches,
        val live: Map<String, Int>,
        val remote: AllSearchViewModel.Remote,
    )

    private fun render(state: Snapshot) {
        if (_binding == null || state.local.query != viewModel.query.value) return
        val context = requireContext()
        val query = state.local.query
        binding.progressBar.isVisible = false
        binding.errorContainer.isVisible = false
        binding.retryButton.isVisible = false

        // Things you already know come first, whatever Twitch ranks them.
        val recent = state.local.recent
        val following = state.local.following
        val rows = mutableListOf<SearchRow>()
        if (recent.isNotEmpty()) {
            rows += SearchRow.Header(getString(R.string.search_section_recent))
            rows += recent.map { searchEntry(context, it, state.live, section = "recent") }
        }
        if (following.isNotEmpty()) {
            rows += SearchRow.Header(getString(R.string.search_section_following))
            rows += following.map { searchEntry(context, it, state.live, section = "following") }
        }

        // While the user types, show local matches without spinners for unsent requests.
        val remote = state.remote
        if (query.isBlank() || remote.query != query) {
            rowAdapter.submitList(rows)
            binding.nothingHere.isVisible = false
            return
        }
        val compact = context.prefs().getBoolean(C.UI_TRUNCATE_VIEW_COUNT, true)
        val known = recent + following

        val channelRows = remote.channels.mapNotNull { user ->
            val item = SearchHistoryItem.channel(user.id, user.login, user.name, user.profileImage) ?: return@mapNotNull null
            if (known.any { it.sameAs(item) }) return@mapNotNull null
            val detail = user.followerCount?.let {
                context.resources.getQuantityString(R.plurals.followers, it, TwitchApiHelper.formatCount(it, compact))
            }
            searchEntry(context, item, state.live, section = "channels", detail = detail, forceLive = user.isLive == true)
        }.take(MAX_CHANNELS)
        val gameRows = remote.games.mapNotNull { game ->
            val item = SearchHistoryItem.game(game.id, game.slug, game.name, game.boxArt) ?: return@mapNotNull null
            if (known.any { it.sameAs(item) }) return@mapNotNull null
            val detail = game.viewerCount?.takeIf { it > 0 }?.let {
                context.resources.getQuantityString(R.plurals.viewers, it, TwitchApiHelper.formatCount(it, compact))
            }
            searchEntry(context, item, section = "games", detail = detail)
        }.take(MAX_GAMES)
        val streamRows = remote.streams.asSequence().mapNotNull { streamEntry(context, it, "streams") }.take(MAX_MEDIA).toList()
        val videoRows = remote.videos.asSequence().mapNotNull { videoEntry(it, "videos") }.take(MAX_MEDIA).toList()

        // The rest of the groups, most likely intent first.
        val order = sectionOrder(
            query,
            remote.channels.mapNotNull { SearchHistoryItem.channel(it.id, it.login, it.name, it.profileImage) },
            remote.games.mapNotNull { SearchHistoryItem.game(it.id, it.slug, it.name, it.boxArt) },
        )
        var waitingForResults = false
        order.forEach { section ->
            val (title, tab, entries) = when (section) {
                SearchSection.CHANNELS -> Triple(getString(R.string.channels), "2", channelRows)
                SearchSection.CATEGORIES -> Triple(getString(R.string.search_section_categories), "3", gameRows)
                SearchSection.STREAMS -> Triple(getString(R.string.search_section_streams), "1", streamRows)
                SearchSection.VIDEOS -> Triple(getString(R.string.search_section_videos), "0", videoRows)
            }
            val stage = remote.stage(section)
            if (stage == SectionLoadState.LOADING && entries.isEmpty()) {
                waitingForResults = true
                return@forEach
            }
            if (entries.isEmpty() && stage == SectionLoadState.READY) return@forEach
            rows += SearchRow.Header(
                title,
                getString(R.string.search_see_all).takeIf { entries.isNotEmpty() && pager()?.isTabEnabled(tab) == true },
                "tab:$tab",
            )
            if (stage == SectionLoadState.STALE || stage == SectionLoadState.FAILED) rows += SearchRow.Status(
                section.name, title, SectionStatus(loading = false, hasCachedData = entries.isNotEmpty()),
            )
            rows += entries
        }
        if (waitingForResults) {
            if (rows.isEmpty()) binding.progressBar.isVisible = true
            else rows += SearchRow.Status("loading", getString(R.string.section_loading), SectionStatus(loading = true))
        }
        val hasEntries = rows.any { it is SearchRow.Entry }
        rowAdapter.submitList(rows)

        binding.nothingHere.isVisible = !remote.loading && !remote.failed && !hasEntries
        binding.nothingHere.setText(R.string.search_all_empty)
    }

    private fun onRowAction(key: String) {
        if (key.startsWith("tab:")) pager()?.openTab(key.removePrefix("tab:"))
        if (key.startsWith("retry:")) SearchSection.entries.firstOrNull { it.name == key.removePrefix("retry:") }?.let(viewModel::retry)
    }

    private fun pager() = parentFragment as? SearchPagerFragment

    override fun onDestroyView() {
        binding.recyclerView.adapter = null
        super.onDestroyView()
        _binding = null
    }

    private companion object {
        const val MAX_LOCAL = 3
        const val MAX_CHANNELS = 5
        const val MAX_GAMES = 4
        const val MAX_MEDIA = 4
    }
}
