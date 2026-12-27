package com.github.andreyasadchy.xtra.ui.player

import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.descendants
import androidx.fragment.app.Fragment
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.databinding.DialogVodMomentsBinding
import com.github.andreyasadchy.xtra.ui.chat.ReplayMoments
import com.github.andreyasadchy.xtra.ui.following.overview.StreamShelfLifecycleTestActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VodMomentsTest {
    class Host : Fragment(), VodMomentsHost {
        var target = -1L
        var showChat = true
        private val key = "test:" + System.nanoTime()
        override fun momentKey() = key
        override fun momentDuration() = 3600000L
        override fun getCurrentPosition() = 1448000L
        override fun seek(position: Long) { target = position }
        override fun momentSnapshot() = if (!showChat) null else ReplayMoments().apply {
            repeat(2) {
                listOf(3, 10, 4, 25, 16, 5, 2).forEachIndexed { index, count ->
                    repeat(count) { i ->
                        add("$index-$i", ReplayMoments.Row(index * 480000L + i * 1000, "luna", "Luna", "Final round $i"))
                    }
                }
            }
        }.snapshot()
    }

    @Test fun searchSeekSaveAndDeleteWithChatHidden() {
        ActivityScenario.launch(StreamShelfLifecycleTestActivity::class.java).use { scenario ->
            val host = Host()
            lateinit var sheet: VodMomentsDialog
            fun open(): DialogVodMomentsBinding {
                host.childFragmentManager.executePendingTransactions()
                sheet = VodMomentsDialog()
                sheet.showNow(host.childFragmentManager, "moments")
                return DialogVodMomentsBinding.bind(sheet.requireView())
            }
            fun editor() = VodMomentsDialog::class.java.getDeclaredField("editor").apply {
                isAccessible = true
            }.get(sheet) as AlertDialog
            scenario.onActivity { activity ->
                activity.supportFragmentManager.beginTransaction().add(host, "host").commitNow()
                val ui = open()
                ui.saveMoment.performClick()
                val dialog = editor()
                (dialog.window!!.decorView as ViewGroup).descendants.filterIsInstance<EditText>().first().setText("Final: round")
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            }
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                val ui = DialogVodMomentsBinding.bind(sheet.requireView())
                assertEquals(1, ui.rows.childCount)
                ui.query.setText("LUNA")
            }
            val deadline = android.os.SystemClock.elapsedRealtime() + 5000
            var ready = false
            while (!ready && android.os.SystemClock.elapsedRealtime() < deadline) {
                android.os.SystemClock.sleep(50)
                scenario.onActivity {
                    ready = DialogVodMomentsBinding.bind(sheet.requireView()).rows.childCount == 20
                }
            }
            scenario.onActivity {
                val ui = DialogVodMomentsBinding.bind(sheet.requireView())
                assertEquals(20, ui.rows.childCount)
                ui.more.performClick()
                assertEquals(20, ui.rows.childCount)
                assertTrue(ui.previous.isShown)
                ui.previous.performClick()
                assertEquals(20, ui.rows.childCount)
                (ui.rows.getChildAt(1) as ViewGroup).getChildAt(0).performClick()
                assertEquals(1000L, host.target)
                host.showChat = false
                val saved = open()
                val row = saved.rows.getChildAt(0) as ViewGroup
                val label = row.getChildAt(0) as TextView
                assertTrue(label.text.endsWith("Final: round"))
                label.performClick()
                assertEquals(1448000L, host.target)
                val reopened = open()
                (reopened.rows.getChildAt(0) as ViewGroup).getChildAt(1).performClick()
                editor().getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                assertEquals(0, DialogVodMomentsBinding.bind(sheet.requireView()).rows.childCount)
                sheet.dismissNow()
                assertEquals(0, open().rows.childCount)
            }
        }
    }
}
