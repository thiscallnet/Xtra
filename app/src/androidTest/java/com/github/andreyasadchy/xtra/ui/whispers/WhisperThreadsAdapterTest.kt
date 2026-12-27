package com.github.andreyasadchy.xtra.ui.whispers

import android.view.ContextThemeWrapper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.model.twitchinbox.TwitchUserSummary
import com.github.andreyasadchy.xtra.model.twitchinbox.WhisperThread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WhisperThreadsAdapterTest {
    @Test
    fun bothListsUseTheLatestRowsWhileSearchDiffsArePending() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val context = ContextThemeWrapper(instrumentation.targetContext, R.style.DarkTheme)
            val clicks = mutableListOf<WhisperThread>()
            val avatars = mutableListOf<TwitchUserSummary>()
            val normal = WhisperThreadsAdapter({ clicks.add(it) }, { avatars.add(it) })
            val search = WhisperThreadsAdapter({ clicks.add(it) }, { avatars.add(it) })
            val first = WhisperThread("a", TwitchUserSummary("1", "one", "One", null), null, 0, false, null)
            val second = first.copy(id = "b", peer = TwitchUserSummary("2", "two", "Two", null))
            var snapshot = WhisperRows.Empty
            fun submit(items: List<WhisperThread>, selected: String?) {
                snapshot = snapshot.updated(items, selected)
                normal.submitList(snapshot)
                search.submitList(snapshot)
            }

            submit(listOf(first, second), "1")
            val holders = listOf(normal, search).map { adapter ->
                val list = RecyclerView(context).also {
                    it.layoutManager = LinearLayoutManager(context)
                    it.adapter = adapter
                }
                adapter.createViewHolder(list, 0).also { adapter.bindViewHolder(it, 0) }
            }
            assertTrue(holders.all { it.itemView.isSelected })

            // Diff completions cannot run until this main-thread block returns.
            val updated = first.copy(peer = first.peer.copy(displayName = "Changed"), isUnread = true)
            submit(listOf(second), "2")
            submit(listOf(updated), null)
            fun clickBoth() {
                holders.forEach {
                    it.itemView.performClick()
                    it.itemView.findViewById<android.view.View>(R.id.avatar).performClick()
                }
            }
            clickBoth()
            submit(emptyList(), null)
            clickBoth()
            assertEquals(listOf(updated, updated), clicks)
            assertEquals(listOf(updated.peer, updated.peer), avatars)
        }
    }
}
