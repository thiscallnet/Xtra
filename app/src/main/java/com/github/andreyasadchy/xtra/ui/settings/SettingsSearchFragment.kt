package com.github.andreyasadchy.xtra.ui.settings

import android.content.SharedPreferences
import android.content.res.Configuration
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.widget.SearchView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.andreyasadchy.xtra.R
import com.google.android.material.color.MaterialColors
import com.github.andreyasadchy.xtra.util.prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SettingsSearchFragment : Fragment() {
    private var preferences: SettingsSearchIndex? = null
    private var indexing: Job? = null
    private var adapter: SettingsSearchAdapter? = null
    private var savedQuery: String? = null
    private var searchList: RecyclerView? = null
    private var emptyState: TextView? = null
    private var indexedConfiguration: Configuration? = null
    private var preferenceVersion = 0L
    private var indexedVersion = -1L
    private val changes = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> preferenceVersion++ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requireContext().prefs().registerOnSharedPreferenceChangeListener(changes)
    }

    override fun onDestroy() {
        requireContext().prefs().unregisterOnSharedPreferenceChangeListener(changes)
        super.onDestroy()
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val context = requireContext()
        val list = RecyclerView(context).apply {
            clipToPadding = false
            layoutManager = LinearLayoutManager(context)
        }
        val empty = TextView(context).apply {
            gravity = android.view.Gravity.CENTER
            val horizontalPadding = (32 * resources.displayMetrics.density).toInt()
            val verticalPadding = (16 * resources.displayMetrics.density).toInt()
            setPadding(horizontalPadding, verticalPadding, horizontalPadding, verticalPadding)
            textSize = 16f
            setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant))
        }
        searchList = list
        emptyState = empty
        return FrameLayout(context).apply {
            setBackgroundColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurface))
            addView(list, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(empty, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        ViewCompat.setOnApplyWindowInsetsListener(view) { _, windowInsets ->
            val insets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.updatePadding(bottom = insets.bottom)
            WindowInsetsCompat.CONSUMED
        }
        (requireActivity() as? SettingsActivity)?.showSearchView(true)
        adapter = SettingsSearchAdapter(this).also {
            it.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {

                override fun onItemRangeInserted(positionStart: Int, itemCount: Int) {
                    it.unregisterAdapterDataObserver(this)
                    it.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
                        override fun onItemRangeInserted(positionStart: Int, itemCount: Int) {
                            try {
                                if (positionStart == 0) {
                                    searchList?.scrollToPosition(0)
                                }
                            } catch (e: Exception) {

                            }
                        }
                    })
                }
            })
        }
        searchList?.adapter = adapter
        search(savedQuery.orEmpty())
        requireActivity().findViewById<SearchView>(R.id.searchView)?.let {
            savedQuery?.let { query -> it.setQuery(query, true) }
            it.requestFocus()
            WindowCompat.getInsetsController(requireActivity().window, it).show(WindowInsetsCompat.Type.ime())
        }
    }

    override fun onResume() {
        super.onResume()
        val context = requireContext()
        if (indexedVersion == preferenceVersion && indexedConfiguration == resources.configuration) return
        val configuration = Configuration(resources.configuration)
        val version = preferenceVersion
        indexing?.cancel()
        indexing = viewLifecycleOwner.lifecycleScope.launch {
            preferences = withContext(Dispatchers.IO) { SettingsSearchIndex(context.settingsSearchItems()) }
            indexedConfiguration = configuration
            indexedVersion = version
            search(savedQuery.orEmpty())
        }
    }

    fun search(query: String) {
        savedQuery = query
        val matches = preferences?.search(query).orEmpty()
        adapter?.submitList(matches)
        emptyState?.apply {
            text = if (query.isBlank()) {
                getString(R.string.settings_search_empty)
            } else {
                getString(R.string.settings_search_no_results)
            }
            isVisible = matches.isEmpty() && (query.isBlank() || preferences != null)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        indexing = null
        searchList?.adapter = null
        adapter = null
        searchList = null
        emptyState = null
        (requireActivity() as? SettingsActivity)?.showSearchView(false)
    }
}
