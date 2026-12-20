package com.github.andreyasadchy.xtra.ui.drops

import com.github.andreyasadchy.xtra.repository.claimReadyDrops
import com.github.andreyasadchy.xtra.ui.chat.DropsUiState
import com.github.andreyasadchy.xtra.ui.chat.publishInventoryProgress
import com.github.andreyasadchy.xtra.util.chat.GqlDropsParser
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import kotlin.time.Instant

class DropsInventoryTest {
    private val response = """
        {"data":{"currentUser":{"inventory":{
          "dropCampaignsInProgress":[{
            "id":"camp","name":"Week one","endAt":"2030-01-01T00:00:00Z",
            "game":{"name":"Game","boxArtURL":"cover"},
            "timeBasedDrops":[{
              "id":"step","requiredMinutesWatched":20,
              "benefitEdges":[{"benefit":{"id":"a","name":"Hat","imageAssetURL":"hat"}}],
              "self":{"currentMinutesWatched":20,"isClaimed":false,"dropInstanceID":"instance"}
            }]
          }],
          "gameEventDropsConnection":{"edges":[
            {"node":{"id":"award","benefit":{"id":"a"},"name":"Hat","imageURL":"hat"}},
            {"node":{"id":"old","benefit":{"id":"b"},"name":"Boat","imageURL":"boat"}}
          ]}
        }}}}
    """.trimIndent()
    private val ready get() = GqlDropsParser.parseInventory(response)!!.first()

    @Test fun overlappingDashboardPagesUseTheFirstCampaignAndKeepInventoryOrder() {
        val campaign = com.github.andreyasadchy.xtra.model.ui.TwitchDropCampaign(
            "camp", "First", null, null, null, null, false, emptyList(),
        )
        val inventory = listOf(ready.copy(campaignName = null), ready.copy(campaignId = "missing"))
        val merged = com.github.andreyasadchy.xtra.repository.mergeDropsWithDashboard(
            inventory, listOf(campaign, campaign.copy(name = "Later")),
        )
        assertEquals("First", merged.first().campaignName)
        assertEquals(inventory.last(), merged.last())
    }

    @Test fun historyKeepsItsOwnArtworkAndNeverGrantsClaimRights() {
        val drops = GqlDropsParser.parseInventory(response.replace("false", "true"))!!
        assertEquals(listOf("hat", "boat"), drops.map { it.imageUrl })
        assertTrue(drops.all { it.isClaimed && !it.isClaimable })
        assertEquals("2030-01-01T00:00:00Z", drops.first().campaignEndTime)
    }

    @Test fun onlyConfirmedEligibleRewardsCanBeClaimed() {
        val now = Instant.parse("2026-01-01T00:00:00Z")
        assertEquals(RewardStatus.READY, ready.rewardStatus(now))
        assertTrue(ready.canClaimAt(Instant.parse("2030-01-08T00:00:00Z")))
        assertFalse(ready.canClaimAt(Instant.parse("2030-01-08T00:00:01Z")))
        val cases = listOf(
            ready.copy(prerequisitesMet = false) to RewardStatus.LOCKED,
            ready.copy(requiredSubs = 1) to RewardStatus.SUBSCRIPTION,
            ready.copy(dropInstanceId = null) to RewardStatus.WAITING,
            ready.copy(sessionOnly = true) to RewardStatus.WAITING,
            ready.copy(currentMinutesWatched = 0) to RewardStatus.NOT_STARTED,
            ready.copy(currentMinutesWatched = 5) to RewardStatus.WATCHING,
            ready.copy(currentMinutesWatched = 5, endsAt = now.toString()) to RewardStatus.ENDED,
        )
        cases.forEach { (drop, status) ->
            assertFalse(drop.canClaimAt(now))
            assertEquals(status, drop.rewardStatus(now))
        }
    }

    @Test fun failedAutoClaimLeavesCompletedProgressAndManualRetryInChat() = runTest {
        val complete = ready.copy(campaignEndTime = null)
        val chat = MutableStateFlow(DropsUiState(listOf(complete.copy(currentMinutesWatched = 19))))
        val attempted = chat.publishInventoryProgress(complete, null, showDrops = true, autoClaim = true) {
            assertEquals(complete, chat.value.claimableDrops.single())
            assertEquals(0, claimReadyDrops(listOf(complete), { true }) { false })
        }
        assertTrue(attempted)
        assertEquals(complete, chat.value.claimableDrops.single())
        chat.publishInventoryProgress(complete, Exception("offline"), showDrops = true, autoClaim = true) {
            fail("Stale inventory must never be claimed")
        }
        assertEquals(100, chat.value.mostRelevantDrop?.progressPercent)
        assertNull(chat.value.mostRelevantDrop?.dropInstanceId)
    }

    @Test fun batchContinuesAfterErrorsAndChecksSettingBetweenRewards() = runTest {
        val rewards = List(15) { ready.copy(id = it.toString()) }
        var attempts = 0
        val count = claimReadyDrops(rewards, { attempts < 13 }) {
            attempts++
            if (attempts == 1) error("network")
            attempts != 2
        }
        assertEquals(13, attempts)
        assertEquals(11, count)
        try {
            claimReadyDrops(rewards, { true }) { throw CancellationException() }
            fail("Cancellation must escape the batch")
        } catch (_: CancellationException) {
        }
    }

    @Test fun failuresAreDistinctFromAnEmptyInventoryAndSuccessfulClaims() {
        assertNull(GqlDropsParser.parseInventory(response.replace("dropCampaignsInProgress", "missing")))
        assertEquals(emptyList<Any>(), GqlDropsParser.parseInventory(
            """{"data":{"currentUser":{"inventory":{"dropCampaignsInProgress":[]}}}}""",
        ))
        val success = """{"data":{"claimDropRewards":{"status":"ELIGIBLE_FOR_ALL","error":null}}}"""
        assertTrue(GqlDropsParser.claimSucceeded(success))
        assertTrue(GqlDropsParser.claimSucceeded(success.replace("ELIGIBLE_FOR_ALL", "LIMITED")))
        assertFalse(GqlDropsParser.claimSucceeded(success.replace("null", "{}")))
    }
}
