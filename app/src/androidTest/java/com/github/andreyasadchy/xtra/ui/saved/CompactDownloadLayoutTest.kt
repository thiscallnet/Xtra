package com.github.andreyasadchy.xtra.ui.saved

import android.content.res.Configuration
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import androidx.fragment.app.Fragment
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.FragmentDownloadsListItemBinding
import com.github.andreyasadchy.xtra.model.ui.OfflineVideo
import com.github.andreyasadchy.xtra.ui.saved.downloads.DownloadsAdapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CompactDownloadLayoutTest {
    @Test
    fun failedVodRowsRetainProgressAndCanBeManaged() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val base = instrumentation.targetContext
            val config = Configuration(base.resources.configuration).apply { fontScale = 1.5f }
            val context = ContextThemeWrapper(base.createConfigurationContext(config), R.style.ModernTheme)
            val adapter = DownloadsAdapter(
                Fragment(), { true }, {}, {}, {}, {}, {}, {}, {}, SavedItemSelection(null),
            )
            val row = FragmentDownloadsListItemBinding.bind(
                LayoutInflater.from(context).inflate(R.layout.fragment_downloads_list_item_compact, null)
            )
            for ((status, message) in listOf(
                OfflineVideo.STATUS_VOD_RESTRICTED to R.string.vod_access_restricted,
                OfflineVideo.STATUS_VOD_UNAVAILABLE to R.string.vod_unavailable,
                OfflineVideo.STATUS_VOD_OFFLINE to R.string.vod_offline,
                OfflineVideo.STATUS_FAILED to R.string.vod_cannot_resume,
            )) {
                val video = OfflineVideo(status = status, progress = 42, maxProgress = 100,
                    sourceUrl = "https://example.invalid/index.m3u8", fromTime = 0, toTime = 100000,
                    vodManifestHash = if (status == OfflineVideo.STATUS_FAILED) null else "verified")
                adapter.updateStatus(row, context, video, null)
                assertEquals(context.getString(message), row.downloadProgress.text.toString())
                assertEquals(View.VISIBLE, row.status.visibility)
                assertTrue(adapter.canSelect(video))
                assertEquals(42, video.progress)
                val width = (320 * context.resources.displayMetrics.density).toInt()
                row.root.measure(
                    View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                )
                row.root.layout(0, 0, width, row.root.measuredHeight)
                assertTrue(row.status.bottom <= row.root.height)
                val layout = row.downloadProgress.layout
                assertTrue((0 until layout.lineCount).all { layout.getEllipsisCount(it) == 0 })
            }
        }
    }

    @Test
    fun activeStatusClearsMetadataAndCollapsesOnCompletion() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val base = instrumentation.targetContext
            val config = Configuration(base.resources.configuration).apply { fontScale = 1.5f }
            val context = ContextThemeWrapper(base.createConfigurationContext(config), R.style.ModernTheme)
            val view = LayoutInflater.from(context).inflate(R.layout.fragment_downloads_list_item_compact, null)
            val row = FragmentDownloadsListItemBinding.bind(view)
            row.title.text = "A long stream title with multiple lines"
            row.title.visibility = View.VISIBLE
            row.username.text = "A channel name"
            row.username.visibility = View.VISIBLE
            row.userImage.visibility = View.VISIBLE
            row.downloadProgress.text = context.getString(R.string.downloading_progress, 42)
            row.chatDownloadProgress.text = context.getString(R.string.download_blocked_wifi)
            row.chatDownloadProgress.visibility = View.VISIBLE
            val width = (320 * context.resources.displayMetrics.density).toInt()
            fun layout(status: Int) {
                row.status.visibility = status
                view.measure(
                    View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                )
                view.layout(0, 0, width, view.measuredHeight)
            }
            layout(View.VISIBLE)
            val activeHeight = view.height
            assertTrue(row.status.top >= view.findViewById<View>(R.id.mediaInfo).bottom)
            assertTrue(row.status.top >= row.userImage.bottom)
            assertTrue(row.status.height > 0 && row.status.bottom <= view.height)
            layout(View.GONE)
            assertTrue(view.height < activeHeight)
            assertTrue(row.title.width > 0 && row.username.height > 0)
        }
    }
}
