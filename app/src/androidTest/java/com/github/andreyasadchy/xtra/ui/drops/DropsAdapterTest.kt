package com.github.andreyasadchy.xtra.ui.drops

import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.model.ui.TwitchDropCampaign
import com.github.andreyasadchy.xtra.model.ui.TwitchDropCatalogItem
import com.google.android.material.bottomsheet.BottomSheetDialog
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DropsAdapterTest {
    @Test
    fun sheetHandlesInflateWithMaterialColorSelectors() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            for (theme in listOf(R.style.ExpressiveLightTheme, R.style.ExpressiveDarkTheme)) {
                val dialog = BottomSheetDialog(ContextThemeWrapper(instrumentation.targetContext, theme))
                val inflater = LayoutInflater.from(dialog.context)
                for (layout in listOf(R.layout.dialog_drop_filters, R.layout.dialog_stream_drops, R.layout.sheet_update_details)) {
                    val root = inflater.inflate(layout, FrameLayout(dialog.context), false) as ViewGroup
                    assertNotNull(root.getChildAt(0).background)
                }
            }
        }
    }

    @Test
    fun refreshingAnExpandedCampaignKeepsExistingRewardViews() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val parent = FrameLayout(ContextThemeWrapper(instrumentation.targetContext, R.style.DarkTheme))
            val adapter = DropsAdapter(mutableSetOf("campaign"), {}, {}, {}, {}, {}, { _, _, _ -> })
            val campaign = TwitchDropCampaign(
                id = "campaign", name = "Campaign", gameName = "Game", imageUrl = null,
                startTime = null, endTime = null, isUpcoming = false,
                drops = listOf(TwitchDropCatalogItem("one", "Reward", 30, emptyList())),
            )
            adapter.submitList(listOf(DropsRow.Campaign(campaign)))
            val holder = adapter.createViewHolder(parent, adapter.getItemViewType(0))
            adapter.onBindViewHolder(holder, 0)
            val strip = holder.itemView.findViewById<ViewGroup>(R.id.rewardStrip)
            assertEquals(1, strip.childCount)
            val reward = strip.getChildAt(0)
            adapter.setCampaignDetailsLoading(setOf(campaign.id))
            adapter.onBindViewHolder(holder, 0)
            assertSame(reward, strip.getChildAt(0))
        }
    }
}
