package com.github.andreyasadchy.xtra.ui.drops

import com.github.andreyasadchy.xtra.model.ui.DropStreamFilter
import com.github.andreyasadchy.xtra.model.ui.TwitchDrop
import com.github.andreyasadchy.xtra.model.ui.TwitchDropCampaign
import com.github.andreyasadchy.xtra.model.ui.TwitchDropCatalogItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Instant

class DropFilterOptionsTest {
    private val now = Instant.parse("2026-01-01T00:00:00Z")
    private val campaign = TwitchDropCampaign(
        id = "c", name = "Winter", gameName = "Racing", imageUrl = null, startTime = null,
        endTime = "2026-01-02T00:00:00Z", isUpcoming = false,
        drops = listOf(
            TwitchDropCatalogItem("1", "Hat", 60, emptyList()),
            TwitchDropCatalogItem("2", null, 30, emptyList()),
        ),
    )

    @Test
    fun reopeningKeepsExplicitRewardsAndExpandsOnlyWholeCampaigns() {
        val options = DropFilterOptions(listOf(campaign), emptyList(), "Fallback")
        for (ids in listOf(setOf("1"), setOf("2"), emptySet())) {
            val initial = dropFilterKeys(listOf(DropStreamFilter("c", "Winter", "1", "Racing", ids)))
            assertEquals(initial, expandCampaignKeys(initial, emptyList()))
            val keys = expandCampaignKeys(initial, listOf(campaign))
            val selected = selectedDropFilters(options.matching("", now), keys).single()
            assertEquals(ids.ifEmpty { setOf("1", "2") }, selected.dropIds)
            val remaining = keys - "c:1"
            assertEquals(remaining, expandCampaignKeys(remaining, listOf(campaign)))
        }
    }

    @Test
    fun matchingReusesRowsAndStillHonorsExpiry() {
        val options = DropFilterOptions(listOf(campaign), emptyList(), "Fallback")
        val rows = options.matching("", now)
        assertEquals(listOf("c:1", "c:2"), rows.map { it.key })
        assertEquals(rows, options.matching("WINter", now))
        assertEquals(rows, options.matching("rac", now))
        assertSame(rows.first(), options.matching("hat", now).single())
        assertSame(rows.last(), options.matching("fall", now).single())
        assertTrue(options.matching("", Instant.parse(campaign.endTime!!)).isEmpty())
    }

    @Test
    fun firstInventoryEntryWinsAndNewSnapshotUpdatesProgress() {
        val drop = TwitchDrop(
            id = "1", campaignId = "c", campaignName = null, gameName = null, name = null,
            rewardName = null, imageUrl = null, currentMinutesWatched = 15, requiredMinutesWatched = 60,
            isClaimed = false,
        )
        val updated = drop.copy(currentMinutesWatched = 30)
        fun progress(vararg items: TwitchDrop) = DropFilterOptions(listOf(campaign), items.toList(), "Drops")
            .matching("Hat", now).single().progressPercent
        assertEquals(25, progress(drop, updated))
        assertEquals(50, progress(updated))
        assertEquals(0, progress())
    }

    @Test
    fun campaignWithoutDropsUsesCampaignKeyAndExcludesUnavailableGames() {
        val campaigns = listOf(
            campaign.copy(isUpcoming = true),
            campaign.copy(gameName = " "),
            campaign.copy(drops = emptyList(), name = null, endTime = "invalid"),
        )
        val row = DropFilterOptions(campaigns, emptyList(), "Drops").matching("racing", now).single()
        assertEquals("c", row.key)
        assertEquals("Racing", row.name)
    }
}
