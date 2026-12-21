package com.github.andreyasadchy.xtra.ui.saved

import android.content.res.Configuration
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.FragmentDownloadsListItemBinding
import org.junit.Assert.assertTrue
import org.junit.Test

class CompactDownloadLayoutTest {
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
