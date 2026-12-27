package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatAssetProvider
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogEmote
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogSnapshot
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogState
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ScopedEmoteCatalog
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetKey
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetSpec
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ThirdPartyPickerUpdatesTest {
    private val wave = ChatCatalogEmote(
        "Wave", ChatAssetSpec(ChatAssetKey("original"), 28, 28, 28), ChatAssetProvider.SEVEN_TV, false,
    )
    private val catalog = ScopedEmoteCatalog(channel = mapOf("Wave" to wave))
    private val snapshot = ChatCatalogSnapshot(1, sevenTv = catalog)
    private val ready = ChatCatalogState(snapshot, hydrated = true)
    private val states = MutableSharedFlow<ChatCatalogState>()
    private val refreshes = MutableSharedFlow<Unit>()
    private var providers = PickerProviders(true, true, true)

    private fun TestScope.collectStates(): List<ChatCatalogState> {
        val results = mutableListOf<ChatCatalogState>()
        backgroundScope.launch {
            states.thirdPartyPickerUpdates(refreshes) { providers }.map { it.state }.toList(results)
        }
        runCurrent()
        return results
    }

    @Test
    fun unrelatedPersonalSetsDoNotRefreshTheGridAndNewCollectorsStillGetInitialState() = runTest {
        val results = collectStates()
        states.emit(ready)
        runCurrent()
        var current = snapshot
        repeat(19) { index ->
            current = current.copy(
                revision = current.revision + 1,
                sevenTv = current.sevenTv.copy(personal = current.sevenTv.personal + ("other$index" to catalog.channel)),
            )
            states.emit(ready.copy(snapshot = current))
            runCurrent()
        }
        val restarted = collectStates()
        val latest = ready.copy(snapshot = current)
        states.emit(latest)
        runCurrent()
        assertEquals(listOf(ready), results)
        assertEquals(listOf(latest), restarted)
    }

    @Test
    fun loadingFailuresRecoveryAndExplicitRetriesSurviveUnchangedSendables() = runTest {
        val results = collectStates()
        val failed = ready.copy(thirdPartyRefreshFailed = true)
        val forced = ready.copy(forceRefreshRevision = 1)
        val expected = listOf(ready.copy(hydrated = false), ready, failed, ready, forced)
        for (state in expected) {
            states.emit(state)
            runCurrent()
        }
        repeat(2) {
            refreshes.emit(Unit)
            runCurrent()
        }
        assertEquals(expected + forced + forced, results)
    }

    @Test
    fun sameNameArtworkViewerEntitlementsProviderPriorityAndSettingsInvalidate() = runTest {
        val results = collectStates()
        val replacement = wave.copy(asset = wave.asset.copy(key = ChatAssetKey("replacement")))
        val changed = catalog.copy(channel = mapOf("Wave" to replacement))
        val mine = changed.copy(personal = mapOf("mine" to catalog.channel), viewerPersonalSetIds = setOf("mine"))
        val twitch = mapOf("Wave" to wave.copy(provider = ChatAssetProvider.TWITCH))
        val bttv = ScopedEmoteCatalog(global = mapOf("Wave" to wave.copy(provider = ChatAssetProvider.BTTV)))
        val ffz = ScopedEmoteCatalog(global = mapOf("Wave" to wave.copy(provider = ChatAssetProvider.FFZ)))
        val snapshots = listOf(
            snapshot,
            snapshot.copy(sevenTv = changed),
            snapshot.copy(sevenTv = mine),
            snapshot.copy(sevenTv = mine, twitch = twitch),
            snapshot.copy(sevenTv = mine, twitch = twitch, bttv = bttv),
            snapshot.copy(sevenTv = mine, twitch = twitch, bttv = bttv, ffz = ffz),
        )
        for (item in snapshots) {
            states.emit(ready.copy(snapshot = item))
            runCurrent()
        }
        providers = providers.copy(sevenTv = false)
        states.emit(ready.copy(snapshot = snapshots.last().copy(revision = 2)))
        runCurrent()
        assertEquals(snapshots + snapshots.last().copy(revision = 2), results.map { it.snapshot })
    }
}
