package com.github.andreyasadchy.xtra.ui.multiview.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ActivityScenario
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.ui.chat.v2.ChatMessageTextViewTestActivity
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

@OptIn(UnstableApi::class)
class MultiviewVideoSuppressionTest {
    @Test
    fun videoWaitsForBothReasonsWhileAudioAndSurfacesFollowTheirOwnState() {
        ActivityScenario.launch(ChatMessageTextViewTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val coordinator = MultiviewPlaybackCoordinator(
                    activity,
                    loadPlaylist = { _, _ -> awaitCancellation() },
                    loadCleanPlaylist = { _, _, _, _ -> awaitCancellation() },
                    onSnapshot = { _, _ -> },
                )
                try {
                    val id = "id:42"
                    val view = PlayerView(activity)
                    activity.root.addView(view)
                    val streams = listOf(Stream(channelId = "42", channelLogin = "fixture"))
                    fun sync(mode: MultiviewQualityMode) {
                        coordinator.sync(streams, id, id, mode, emptyMap(), mapOf(id to 0.6f))
                    }
                    sync(MultiviewQualityMode.AUTO)
                    coordinator.attach(id, view)
                    val player = requireNotNull(coordinator.player(id))
                    // Inject playlist transitions without contacting a provider or playing a stream.
                    val type = MultiviewPlaybackCoordinator::class.java
                    val slots = type.getDeclaredField("slots").apply { isAccessible = true }.get(coordinator) as Map<*, *>
                    val slot = requireNotNull(slots[id])
                    fun hideForVaft(hidden: Boolean) {
                        val method = if (hidden) "suppressVaftPlayback" else "restoreVaftPlayback"
                        type.getDeclaredMethod(method, slot.javaClass).apply { isAccessible = true }.invoke(coordinator, slot)
                    }
                    fun checkTracks(disabled: Boolean, volume: Float) {
                        assertEquals(disabled, C.TRACK_TYPE_VIDEO in player.trackSelectionParameters.disabledTrackTypes)
                        assertEquals(volume, player.volume, 0.001f)
                    }

                    checkTracks(false, 0.6f)
                    hideForVaft(true)
                    coordinator.onStop(allowBackground = false)
                    assertNull(view.player)
                    sync(MultiviewQualityMode.QUALITY_360P)
                    assertEquals(360, player.trackSelectionParameters.maxVideoHeight)
                    checkTracks(true, 0f)
                    coordinator.onStart()
                    assertSame(player, view.player)
                    checkTracks(true, 0f)
                    hideForVaft(false)
                    checkTracks(false, 0.6f)

                    coordinator.onStop(allowBackground = false)
                    coordinator.onStop(allowBackground = false)
                    hideForVaft(true)
                    checkTracks(true, 0f)
                    hideForVaft(false)
                    checkTracks(true, 0.6f)
                    assertNull(view.player)
                    coordinator.onStart()
                    checkTracks(false, 0.6f)
                    coordinator.onStop(inPictureInPicture = true)
                    assertSame(player, view.player)
                    checkTracks(false, 0.6f)
                } finally {
                    coordinator.releaseAll()
                }
            }
        }
    }
}
