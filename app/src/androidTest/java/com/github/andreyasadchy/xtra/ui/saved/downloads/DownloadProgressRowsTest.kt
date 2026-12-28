package com.github.andreyasadchy.xtra.ui.saved.downloads

import android.view.ContextThemeWrapper
import android.view.View
import android.widget.FrameLayout
import androidx.fragment.app.Fragment
import androidx.paging.PagingData
import androidx.recyclerview.widget.RecyclerView
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.FragmentDownloadsListItemBinding
import com.github.andreyasadchy.xtra.model.ui.DownloadProgress
import com.github.andreyasadchy.xtra.model.ui.OfflineVideo
import com.github.andreyasadchy.xtra.ui.saved.SavedItemSelection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadProgressRowsTest {
    @Test
    fun progressFollowsLoadedIdsAcrossPlaceholdersMovesAndRemoval() = runBlocking {
        withContext(Dispatchers.Main) {
            val context = ContextThemeWrapper(InstrumentationRegistry.getInstrumentation().targetContext, R.style.ModernTheme)
            val adapter = DownloadsAdapter(Fragment(), { true }, {}, {}, {}, {}, {}, {}, {}, SavedItemSelection(null))
            val changes = mutableListOf<Pair<Int, Any>>()
            adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
                override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) {
                    if (payload != null) changes.add(positionStart to payload)
                }
            })
            val video = OfflineVideo(status = OfflineVideo.STATUS_DOWNLOADING, downloadChat = true).apply { id = 42 }
            val other = OfflineVideo().apply { id = 7 }
            adapter.submitData(PagingData.from(listOf(other, video), placeholdersBefore = 298, placeholdersAfter = 2))
            changes.clear()
            adapter.notifyProgressChanged(999)
            adapter.notifyProgressChanged(video.id)
            assertEquals(299, changes.single().first)

            val holder = adapter.onCreateViewHolder(FrameLayout(context), adapter.getItemViewType(299))
            val row = FragmentDownloadsListItemBinding.bind(holder.itemView)
            val progress = DownloadProgress(id = video.id, progress = 12, chatProgress = 34)
            adapter.activeVideoDownloads = listOf(progress)
            val payload = changes.single().second
            adapter.onBindViewHolder(holder, 299, mutableListOf(payload, SavedItemSelection.PAYLOAD))
            assertEquals(context.getString(R.string.downloading_progress, 12), row.downloadProgress.text.toString())
            assertEquals(context.getString(R.string.chat_downloading_progress, 34), row.chatDownloadProgress.text.toString())

            adapter.submitData(PagingData.from(listOf(video, other)))
            changes.clear()
            adapter.notifyProgressChanged(video.id)
            assertEquals(0, changes.single().first)
            video.status = OfflineVideo.STATUS_DOWNLOADED
            adapter.activeVideoDownloads = null
            adapter.onBindViewHolder(holder, 0, mutableListOf(changes.single().second))
            assertEquals(View.GONE, row.status.visibility)

            adapter.submitData(PagingData.from(listOf(other)))
            changes.clear()
            adapter.notifyProgressChanged(video.id)
            assertTrue(changes.isEmpty())
        }
    }
}
