package com.github.andreyasadchy.xtra.ui.saved

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.doOnLayout
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.FragmentMediaPagerBinding
import com.github.andreyasadchy.xtra.ui.common.FragmentHost
import com.github.andreyasadchy.xtra.ui.common.PlayerOverlayTabAvoidance
import com.github.andreyasadchy.xtra.ui.common.RecyclerViewLiftTargetConnector
import com.github.andreyasadchy.xtra.ui.common.Scrollable
import com.github.andreyasadchy.xtra.ui.common.installPagerSortBar
import com.github.andreyasadchy.xtra.ui.common.dispatchPagerScrollState
import com.github.andreyasadchy.xtra.ui.main.MainActivity
import com.github.andreyasadchy.xtra.ui.saved.downloads.DownloadsFragment
import com.github.andreyasadchy.xtra.ui.settings.setTabCustomizationLongPress
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.configureForSmoothPaging
import com.github.andreyasadchy.xtra.util.prefs
import com.google.android.material.tabs.TabLayout
import com.google.android.material.tabs.TabLayoutMediator

class SavedPagerFragment : Fragment(), Scrollable, FragmentHost, SavedSelectionHost {

    override var savedSelectionChrome: SavedSelectionChrome? = null
        private set

    private var _binding: FragmentMediaPagerBinding? = null
    private val binding get() = _binding!!
    private var firstLaunch = true
    private var liftTargetConnector: RecyclerViewLiftTargetConnector? = null
    private var selectedPageLifecycleCallbacks: FragmentManager.FragmentLifecycleCallbacks? = null
    private lateinit var imports: SavedImports
    private var playerOverlayTabAvoidance: PlayerOverlayTabAvoidance? = null

    override val currentFragment: Fragment?
        get() = _binding?.let { childFragmentManager.findFragmentByTag("f${it.viewPager.currentItem}") }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        firstLaunch = savedInstanceState == null
        imports = registerSavedImports()
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentMediaPagerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        liftTargetConnector = RecyclerViewLiftTargetConnector(binding.appBar)
        savedSelectionChrome = SavedSelectionChrome(this, binding.toolbar, binding.appBar)
        binding.toolbar.inflateMenu(R.menu.saved_select_menu)
        with(binding) {
            bindSavedMenu(toolbar, imports) {
                (currentFragment as? SavedSelectablePage)?.startSavedSelection()
            }
            val tabList = requireContext().prefs().getString(C.UI_SAVED_TABS, null).let { tabPref ->
                val defaultTabs = C.DEFAULT_SAVED_TABS.split(',')
                if (tabPref != null) {
                    val list = tabPref.split(',').filter { item ->
                        defaultTabs.find { it.first() == item.first() } != null
                    }.toMutableList()
                    defaultTabs.forEachIndexed { index, item ->
                        if (list.find { it.first() == item.first() } == null) {
                            list.add(index, item)
                        }
                    }
                    list
                } else defaultTabs
            }
            val tabs = tabList.mapNotNull {
                val split = it.split(':')
                val key = split[0]
                val enabled = split[2] != "0"
                if (enabled) {
                    key
                } else {
                    null
                }
            }
            if (tabs.size <= 1) {
                tabLayout.visibility = View.GONE
            } else {
                tabLayout.tabMode = TabLayout.MODE_AUTO
                tabLayout.isTabIndicatorFullWidth = false
                tabLayout.isInlineLabel = true
            }
            val adapter = SavedPagerAdapter(this@SavedPagerFragment, tabs)
            val fragmentLifecycleCallbacks = object : FragmentManager.FragmentLifecycleCallbacks() {
                override fun onFragmentViewCreated(
                    fragmentManager: FragmentManager,
                    fragment: Fragment,
                    view: View,
                    savedInstanceState: Bundle?,
                ) {
                    val position = viewPager.currentItem
                    if (fragment.tag == "f$position") {
                        updateSelectedPageChrome(position, tabs, fragment)
                    }
                }
            }
            childFragmentManager.registerFragmentLifecycleCallbacks(fragmentLifecycleCallbacks, false)
            selectedPageLifecycleCallbacks = fragmentLifecycleCallbacks
            viewPager.adapter = adapter
            viewPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                override fun onPageScrollStateChanged(state: Int) {
                    dispatchPagerScrollState(state != ViewPager2.SCROLL_STATE_IDLE)
                }

                override fun onPageSelected(position: Int) {
                    savedSelectionChrome?.finish()
                    liftTargetConnector?.disconnect()
                    setDownloadsActionsVisible(tabs.getOrNull(position) == "1")
                    viewPager.doOnLayout {
                        updateSelectedPageChrome(position, tabs)
                    }
                }
            })
            if (firstLaunch) {
                val defaultItem = tabList.find { it.split(':')[1] != "0" }?.split(':')[0] ?: "1"
                viewPager.setCurrentItem(
                    tabs.indexOf(defaultItem).takeIf { it != -1 } ?: tabs.indexOf("1").takeIf { it != -1 } ?: 0,
                    false
                )
                firstLaunch = false
            }
            viewPager.configureForSmoothPaging()
            TabLayoutMediator(tabLayout, viewPager) { tab, position ->
                val page = tabs.getOrNull(position)
                tab.setIcon(
                    when (page) {
                        "1" -> R.drawable.ic_pref_cloud_download
                        "2" -> R.drawable.ic_drop_filter
                        "3" -> R.drawable.ic_movie_clip_black_24
                        else -> R.drawable.ic_pref_bookmark
                    },
                )
                tab.text = when (page) {
                    "0" -> getString(R.string.bookmarks)
                    "1" -> getString(R.string.downloads)
                    "2" -> getString(R.string.filters)
                    "3" -> getString(R.string.clips)
                    else -> getString(R.string.bookmarks)
                }
            }.attach()
            tabLayout.setTabCustomizationLongPress(requireContext(), C.UI_SAVED_TABS)
            installPagerSortBar(viewPager, sortBar)
        }
        playerOverlayTabAvoidance?.close()
        playerOverlayTabAvoidance = requireActivity().findViewById<View>(R.id.playerContainer)?.let { playerContainer ->
            PlayerOverlayTabAvoidance(binding.appBar, binding.tabLayout, binding.viewPager, playerContainer)
        }
    }

    private fun updateSelectedPageChrome(position: Int, tabs: List<String>, selectedFragment: Fragment? = null) {
        val currentBinding = _binding ?: return
        if (currentBinding.viewPager.currentItem != position) return

        val fragment = selectedFragment ?: childFragmentManager.findFragmentByTag("f$position") ?: return
        if (fragment.tag != "f$position" || fragment.view == null) return

        fragment.view?.findViewById<RecyclerView>(R.id.recyclerView)?.let {
            liftTargetConnector?.connect(it)
        }
        setDownloadsActionsVisible(tabs.getOrNull(position) == "1" && fragment is DownloadsFragment)
        currentBinding.toolbar.menu.findItem(R.id.selectSavedItems).isVisible = fragment is SavedSelectablePage
    }

    private fun setDownloadsActionsVisible(isDownloads: Boolean) {
        val toolbar = _binding?.toolbar ?: return
        val showTopSearch = !(requireActivity() as MainActivity).hasBottomSearchShortcut()
        toolbar.menu.findItem(R.id.search).isVisible = showTopSearch && !isDownloads
        toolbar.menu.findItem(R.id.searchOverflow).isVisible = showTopSearch && isDownloads
        toolbar.menu.findItem(R.id.importFolders).isVisible = isDownloads
        toolbar.menu.findItem(R.id.importFiles).isVisible = isDownloads
    }

    override fun scrollToTop() {
        binding.appBar.setExpanded(true, true)
        (currentFragment as? Scrollable)?.scrollToTop()
    }

    override fun onDestroyView() {
        savedSelectionChrome?.close()
        savedSelectionChrome = null
        dispatchPagerScrollState(false)
        playerOverlayTabAvoidance?.close()
        playerOverlayTabAvoidance = null
        selectedPageLifecycleCallbacks?.let(childFragmentManager::unregisterFragmentLifecycleCallbacks)
        selectedPageLifecycleCallbacks = null
        liftTargetConnector?.disconnect()
        liftTargetConnector = null
        super.onDestroyView()
        _binding = null
    }
}
