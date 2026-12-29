package com.github.andreyasadchy.xtra.ui.main

import android.app.ActivityManager
import android.content.Intent
import android.os.Bundle
import android.os.Process
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.navigation.NavHostController
import androidx.navigation.createGraph
import androidx.navigation.fragment.fragment
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.ui.following.overview.StreamShelfLifecycleTestActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.system.measureNanoTime

class RootSwitchWorkloadTest {
    class Tab : Fragment() {
        var views = 0
        var resumes = 0

        override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View {
            views++
            return inflater.inflate(R.layout.fragment_streams_list_item, container, false)
        }

        override fun onResume() {
            super.onResume()
            resumes++
        }
    }

    @Test
    fun switchBetweenTwoNonDefaultTabs() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        ActivityScenario.launch<StreamShelfLifecycleTestActivity>(
            Intent(context, StreamShelfLifecycleTestActivity::class.java),
        ).use { scenario ->
            scenario.onActivity { activity ->
                val manager = activity.supportFragmentManager
                val navigator = KeepStateFragmentNavigator(activity, manager, activity.root.id)
                val controller = NavHostController(activity)
                controller.setLifecycleOwner(activity)
                controller.setViewModelStore(activity.viewModelStore)
                controller.navigatorProvider.addNavigator(navigator)
                val home = R.id.rootTopFragment
                val browse = R.id.rootGamesFragment
                val saved = R.id.savedPagerFragment
                controller.graph = controller.createGraph(startDestination = home) {
                    fragment<Tab>(home)
                    fragment<Tab>(browse)
                    fragment<Tab>(saved)
                    fragment<Tab>(R.id.searchPagerFragment)
                    fragment<Tab>(R.id.channelPagerFragment)
                    fragment<Tab>(R.id.teamFragment)
                }
                manager.executePendingTransactions()
                fun switch(id: Int): Tab {
                    assertTrue(navigator.beginBottomRootSelection(id))
                    navigator.navigateToBottomRoot(controller, id)
                    assertTrue(navigator.endBottomRootSelection(controller.currentDestination?.id))
                    assertEquals(id, controller.currentDestination?.id)
                    return manager.primaryNavigationFragment as Tab
                }
                // Search is opened as a global action. It must not be restored on top of
                // the tab that launched it when returning through the bottom bar.
                controller.navigate(R.id.searchPagerFragment)
                manager.executePendingTransactions()
                val search = manager.primaryNavigationFragment as Tab
                controller.navigate(R.id.channelPagerFragment)
                manager.executePendingTransactions()
                assertEquals(null, search.view)
                controller.navigate(R.id.teamFragment)
                manager.executePendingTransactions()
                repeat(2) {
                    assertTrue(controller.popBackStack())
                    manager.executePendingTransactions()
                }
                assertSame(search, manager.primaryNavigationFragment)
                assertTrue(search.isResumed)
                assertEquals(2, search.views)
                switch(saved)
                switch(home)
                controller.navigate(R.id.searchPagerFragment)
                manager.executePendingTransactions()
                assertTrue(manager.primaryNavigationFragment !== search)
                switch(home)
                assertEquals(1, manager.fragments.count { it.isAdded && !it.isHidden })

                val start = manager.primaryNavigationFragment as Tab
                val a = switch(browse)
                val b = switch(saved)
                val startResumes = start.resumes
                val views = a.views + b.views
                val elapsed = measureNanoTime {
                    repeat(10) {
                        assertSame(a, switch(browse))
                        assertSame(b, switch(saved))
                    }
                }
                Log.i("RootWorkload", "pid=${Process.myPid()} switches=20 views=${a.views + b.views - views} " +
                    "homeResumes=${start.resumes - startResumes} timeUs=${elapsed / 1000}")
                assertEquals(startResumes, start.resumes)
                if (activity.getSystemService(ActivityManager::class.java)?.isLowRamDevice != true) {
                    assertEquals(views, a.views + b.views)
                }
                navigator.trimHiddenTabs()
                manager.executePendingTransactions()
                assertEquals(null, a.view)
                assertSame(b, manager.primaryNavigationFragment)
                switch(home)
                switch(browse)
                assertTrue(controller.popBackStack())
                manager.executePendingTransactions()
                assertEquals(home, controller.currentDestination?.id)
                assertEquals(1, manager.fragments.count { it.isAdded && !it.isHidden })
            }
        }
    }
}
