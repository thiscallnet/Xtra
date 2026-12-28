package com.github.andreyasadchy.xtra.ui.chat

import android.os.Build
import android.widget.ImageView
import androidx.test.core.app.ActivityScenario
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.model.ui.UserCardBadge
import com.github.andreyasadchy.xtra.ui.chat.v2.ChatMessageTextViewTestActivity
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UserCardBadgeAdapterTest {
    @Test
    fun collapsedCountAndBindingReadOnlyRequestedBadges() {
        ActivityScenario.launch(ChatMessageTextViewTestActivity::class.java).use { scenario ->
            val loaded = CountDownLatch(1)
            scenario.onActivity { activity ->
                val url = "android.resource://${activity.packageName}/${R.drawable.baseline_alarm_black_24}"
                val limit = UserCardBadgeAdapter.COLLAPSED_COUNT
                val badges = List(limit + 2) { UserCardBadge("$it", "set", "1", "Badge $it", "", url) }
                val reads = mutableListOf<Int>()
                val counting = object : AbstractList<UserCardBadge>() {
                    override val size get() = badges.size
                    override fun get(index: Int): UserCardBadge {
                        reads.add(index)
                        return badges[index]
                    }
                }
                val adapter = UserCardBadgeAdapter()
                assertEquals(0, adapter.itemCount)
                adapter.submitBadges(counting)
                repeat(1000) { assertEquals(limit, adapter.itemCount) }
                assertTrue(reads.isEmpty())

                val holder = adapter.onCreateViewHolder(activity.root, 0)
                activity.root.addView(holder.itemView)
                val image = holder.itemView.findViewById<ImageView>(R.id.badgeImage)
                image.viewTreeObserver.addOnPreDrawListener {
                    if (image.drawable != null) loaded.countDown()
                    true
                }
                fun checkBadge(position: Int) {
                    adapter.onBindViewHolder(holder, position)
                    assertEquals(badges[position].title, image.contentDescription)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        assertEquals(badges[position].title, holder.itemView.tooltipText)
                    }
                }
                checkBadge(limit - 1)
                assertEquals(listOf(limit - 1), reads)
                adapter.toggleExpanded()
                assertEquals(badges.size, adapter.itemCount)
                checkBadge(badges.lastIndex)
                adapter.toggleExpanded()
                assertEquals(limit, adapter.itemCount)
                adapter.toggleExpanded()
                adapter.submitBadges(badges.take(limit))
                assertFalse(adapter.expanded)
                adapter.submitBadges(counting)
                assertEquals(limit, adapter.itemCount)
                checkBadge(0)
                assertEquals(listOf(limit - 1, badges.lastIndex, 0), reads)
            }
            assertTrue("Local badge artwork did not load", loaded.await(10, TimeUnit.SECONDS))
        }
    }
}
