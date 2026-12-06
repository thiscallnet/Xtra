package com.github.andreyasadchy.xtra.ui.drops

import com.github.andreyasadchy.xtra.model.ui.TwitchDrop
import com.github.andreyasadchy.xtra.model.ui.TwitchDropCampaign
import com.github.andreyasadchy.xtra.repository.DropsInventoryState
import com.github.andreyasadchy.xtra.repository.DropsPageRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DropsViewModelAutoClaimTest {

    @Test
    fun autoClaimsReadyRewardsAfterInventoryRefreshWhenEnabled() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val repository = FakeDropsPageRepository(
                inventory = inventoryWithReadyDrop(),
                autoClaimEnabled = true,
            )
            val viewModel = DropsViewModel(repository)

            advanceUntilIdle()

            assertEquals(1, repository.autoClaimCount)
            assertTrue(viewModel.uiState.value.inventory.drops.isEmpty())
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun turningAutoClaimOnProcessesAlreadyReadyRewards() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val repository = FakeDropsPageRepository(
                inventory = inventoryWithReadyDrop(),
                autoClaimEnabled = false,
            )
            val viewModel = DropsViewModel(repository)

            advanceUntilIdle()
            assertEquals(0, repository.autoClaimCount)
            assertEquals(1, viewModel.uiState.value.inventory.drops.size)

            repository.autoClaimEnabled = true
            viewModel.autoClaimReadyDrops()
            advanceUntilIdle()

            assertEquals(1, repository.autoClaimCount)
            assertTrue(viewModel.uiState.value.inventory.drops.isEmpty())
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun inventoryWithReadyDrop() = DropsInventoryState(
        drops = listOf(
            TwitchDrop(
                id = "drop-id",
                campaignId = null,
                campaignName = null,
                gameName = null,
                name = "Reward",
                rewardName = null,
                imageUrl = null,
                dropInstanceId = "claim-id",
                currentMinutesWatched = 30,
                requiredMinutesWatched = 30,
                isClaimed = false,
            ),
        ),
        loaded = true,
        authenticated = true,
    )

    private class FakeDropsPageRepository(
        inventory: DropsInventoryState,
        var autoClaimEnabled: Boolean,
    ) : DropsPageRepository {
        private val mutableInventory = MutableStateFlow(inventory)
        private val mutableDashboard = MutableStateFlow(emptyList<TwitchDropCampaign>())
        private val mutableDashboardError = MutableStateFlow<Throwable?>(null)

        override val inventory: StateFlow<DropsInventoryState> = mutableInventory.asStateFlow()
        override val dashboard: StateFlow<List<TwitchDropCampaign>> = mutableDashboard.asStateFlow()
        override val dashboardError: StateFlow<Throwable?> = mutableDashboardError.asStateFlow()

        var autoClaimCount = 0
            private set

        override suspend fun refreshInventory(force: Boolean): DropsInventoryState = mutableInventory.value

        override suspend fun refreshDashboard(force: Boolean): List<TwitchDropCampaign> = mutableDashboard.value

        override suspend fun autoClaimCompletedDropsIfEnabled(): Int {
            if (!autoClaimEnabled || mutableInventory.value.error != null) return 0
            val current = mutableInventory.value
            val claimable = current.drops.filter(TwitchDrop::isClaimable)
            if (claimable.isEmpty()) return 0
            autoClaimCount += claimable.size
            mutableInventory.value = current.copy(drops = current.drops - claimable.toSet())
            return claimable.size
        }

        override suspend fun claim(drop: TwitchDrop): Boolean = false

        override suspend fun loadCampaignDetails(campaignId: String): TwitchDropCampaign? = null
    }
}
