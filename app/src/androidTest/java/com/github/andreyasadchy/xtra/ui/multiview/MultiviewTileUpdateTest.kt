package com.github.andreyasadchy.xtra.ui.multiview

import android.view.View
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.core.widget.doAfterTextChanged
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.ui.chat.v2.ChatMessageTextViewTestActivity
import com.github.andreyasadchy.xtra.ui.multiview.playback.MultiviewPlaybackCoordinator
import com.github.andreyasadchy.xtra.ui.multiview.playback.MultiviewPlaybackSnapshot
import com.github.andreyasadchy.xtra.ui.multiview.playback.MultiviewQualityMode
import com.github.andreyasadchy.xtra.ui.multiview.playback.MultiviewSlotStatus
import com.github.andreyasadchy.xtra.ui.multiview.ui.MultiviewSlotView
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test

@OptIn(UnstableApi::class)
class MultiviewTileUpdateTest {
    @Test
    fun offlineRetrySurvivesAutomaticQualityResize() {
        // A custom proxy bypasses the suspended playlist loaders. Leave device settings untouched.
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        assumeFalse("Custom stream proxy enabled", context.prefs().getBoolean(C.PLAYER_STREAM_PROXY, false))
        ActivityScenario.launch(ChatMessageTextViewTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val id = "id:42"
                val tile = MultiviewSlotView(activity)
                activity.root.addView(tile)
                val coordinator = MultiviewPlaybackCoordinator(
                    activity,
                    loadPlaylist = { _, _ -> awaitCancellation() },
                    loadCleanPlaylist = { _, _, _, _ -> awaitCancellation() },
                    onSnapshot = { identity, snapshot -> if (identity == id) tile.bindPlayback(snapshot) },
                )
                try {
                    val streams = listOf("42", "43").map { Stream(channelId = it, channelLogin = "fixture$it") }
                    coordinator.sync(streams, id, null, MultiviewQualityMode.AUTO, emptyMap())
                    val player = requireNotNull(coordinator.player(id))
                    tile.onTileSizeChanged = { width, height -> coordinator.updateTileBounds(id, width, height) }
                    tile.layout(0, 0, 1280, 720)
                    assertEquals(720, player.trackSelectionParameters.maxVideoHeight)

                    // Inject the same offline status as a missing master playlist, without network traffic.
                    val type = MultiviewPlaybackCoordinator::class.java
                    val slots = type.getDeclaredField("slots").apply { isAccessible = true }.get(coordinator) as Map<*, *>
                    val slot = requireNotNull(slots[id])
                    type.getDeclaredMethod("publish", slot.javaClass, MultiviewSlotStatus::class.java, Boolean::class.javaPrimitiveType)
                        .apply { isAccessible = true }.invoke(coordinator, slot, MultiviewSlotStatus.OFFLINE, true)
                    val status = tile.findViewById<TextView>(R.id.statusMessage)
                    assertTrue(status.isClickable)
                    tile.layout(0, 0, 320, 180)
                    assertEquals(360, player.trackSelectionParameters.maxVideoHeight)
                    assertTrue(status.isClickable)
                    assertTrue(status.isFocusable)
                    tile.onRetry = { coordinator.retry(id) }
                    status.performClick()
                    assertEquals(activity.getString(R.string.multiview_loading), status.text.toString())
                    assertFalse(status.isClickable)
                } finally {
                    coordinator.releaseAll()
                }
            }
        }
    }

    @Test
    fun playbackChangesOnlyTouchAffectedTiles() {
        ActivityScenario.launch(ChatMessageTextViewTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val live = MultiviewPlaybackSnapshot(MultiviewSlotStatus.LIVE, "720p")
                val writes = IntArray(4)
                var nameWrites = 0
                val slots = (0..3).associate { index ->
                    val id = "id:$index"
                    val tile = MultiviewSlotView(activity)
                    activity.root.addView(tile)
                    tile.bind(id, Stream(channelName = id), live, if (index == 0) 1f else 0f, false, false)
                    tile.findViewById<TextView>(R.id.qualityBadge).doAfterTextChanged { writes[index]++ }
                    tile.findViewById<TextView>(R.id.channelName).doAfterTextChanged { nameWrites++ }
                    id to tile
                }
                val id = "id:0"
                val tile = slots.getValue(id)
                val status = tile.findViewById<TextView>(R.id.statusMessage)
                val quality = tile.findViewById<TextView>(R.id.qualityBadge)
                val sizes = mutableListOf<Pair<Int, Int>>()
                tile.onTileSizeChanged = { width, height -> sizes.add(width to height) }
                tile.layout(0, 0, 640, 360)
                tile.layout(0, 0, 640, 240)
                tile.layout(0, 20, 640, 260)
                assertEquals(listOf(640 to 360, 640 to 240), sizes)

                var retries = 0
                tile.onRetry = { retries++ }
                var previous = slots.mapValues { live }
                fun apply(next: Map<String, MultiviewPlaybackSnapshot>) {
                    updatePlaybackTiles(slots, previous, next)
                    previous = next
                }
                repeat(100) { index ->
                    apply(previous + (id to live.copy(qualityLabel = "${index}p")))
                }
                assertEquals(listOf(100, 0, 0, 0), writes.toList())
                assertEquals(0, nameWrites)
                assertEquals("99p", quality.text.toString())
                assertTrue(tile.isSelected)
                assertEquals(View.GONE, status.visibility)

                apply(previous + (id to live.copy(status = MultiviewSlotStatus.OFFLINE, retryAvailable = true)))
                assertTrue(status.isClickable)
                assertTrue(status.isFocusable)
                status.performClick()
                assertEquals(1, retries)
                apply(previous - id)
                assertEquals(activity.getString(R.string.multiview_loading), status.text.toString())
                assertFalse(status.isClickable)
                assertFalse(status.isFocusable)
                assertEquals("", quality.text.toString())
                apply(previous + (id to live))
                assertEquals(View.GONE, status.visibility)
                assertEquals("720p", quality.text.toString())
            }
        }
    }
}
