package com.github.andreyasadchy.xtra.ui.saved.bookmarks

import android.os.Bundle
import android.view.View
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import com.github.andreyasadchy.xtra.databinding.FragmentVideosListItemBinding
import com.github.andreyasadchy.xtra.model.VideoPosition
import com.github.andreyasadchy.xtra.model.ui.Bookmark
import com.github.andreyasadchy.xtra.ui.following.overview.StreamShelfLifecycleTestActivity
import com.github.andreyasadchy.xtra.ui.saved.SavedItemSelection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BookmarkResumeTest {
    @Test
    fun positionPayloadChangesTheNextClickWithoutRebinding() {
        ActivityScenario.launch(StreamShelfLifecycleTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val host = Fragment()
                activity.supportFragmentManager.beginTransaction().add(host, "host").commitNow()
                val selection = SavedItemSelection(Bundle().apply { putBoolean("saved_selection_active", true) })
                val calls = mutableListOf<Pair<Long?, Boolean>>()
                val adapter = BookmarksAdapter(host, { false }, {}, {}, {}, {}, selection) { _, offset, restart ->
                    calls.add(offset to restart)
                }
                val item = Bookmark(videoId = "17", duration = "3600").apply { id = 4 }
                adapter.submitList(listOf(item))
                adapter.setVideoPositions(listOf(VideoPosition(17, 3_600_000)))
                val holder = adapter.onCreateViewHolder(activity.root, adapter.getItemViewType(0))
                adapter.onBindViewHolder(holder, 0)
                val view = holder.itemView
                val bar = FragmentVideosListItemBinding.bind(view).progressBar
                view.performClick()
                assertTrue(calls.isEmpty())
                assertEquals(setOf("4"), selection.selectedIds)
                selection.finish()
                adapter.onBindViewHolder(holder, 0, mutableListOf(SavedItemSelection.PAYLOAD))
                view.performClick()
                adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
                    override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) {
                        adapter.onBindViewHolder(holder, positionStart, mutableListOf(requireNotNull(payload)))
                    }
                })
                fun click(position: Long?) {
                    adapter.setVideoPositions(listOfNotNull(position?.let { VideoPosition(17, it) }))
                    view.performClick()
                }
                click(900_000)
                assertEquals(25, bar.progress)
                click(120_000)
                click(3_600_001)
                click(null)
                assertEquals(View.GONE, bar.visibility)
                assertEquals(listOf(0L to true, 900_000L to false, 120_000L to false, 0L to true, null to false), calls)
                adapter.onViewRecycled(holder)
            }
        }
    }

    @Test
    fun metadataChangesRebindEvenWhenTheTitleAndDurationMatch() {
        val old = Bookmark()
        assertTrue(BookmarkDiff.areContentsTheSame(old, Bookmark()))
        for (next in listOf(
            Bookmark(thumbnail = "new"), Bookmark(userName = "new"), Bookmark(userLogo = "new"),
            Bookmark(userType = "staff"), Bookmark(userBroadcasterType = "partner"), Bookmark(type = "archive"),
            Bookmark(createdAt = "new"), Bookmark(gameName = "new"), Bookmark(animatedPreviewURL = "new"),
        )) {
            assertFalse(BookmarkDiff.areContentsTheSame(old, next))
        }
    }
}
