package com.github.andreyasadchy.xtra.ui.player

import android.os.SystemClock
import android.view.View
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ActivityScenario
import com.github.andreyasadchy.xtra.databinding.PlayerLayoutBinding
import com.github.andreyasadchy.xtra.ui.chat.v2.ChatMessageTextViewTestActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LiveBufferHealthDisplayTest {
    @Test
    fun endingPausedStreamHidesStatsImmediatelyWithOrWithoutRecording() {
        ActivityScenario.launch(ChatMessageTextViewTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val controls = PlayerLayoutBinding.inflate(activity.layoutInflater, activity.root, false)
                controls.root.setLiveHud(true)
                controls.liveTimeGroup.visibility = View.GONE
                val display = LiveBufferHealthDisplay { false }
                val player = object : ForwardingPlayer(ExoPlayer.Builder(activity).build()) {
                    override fun getPlaybackState() = Player.STATE_READY
                    override fun getPlayWhenReady() = false
                    override fun getVideoSize() = VideoSize(1280, 720)
                    override fun getCurrentPosition() = 80_000L
                    override fun getBufferedPosition() = 85_000L
                    override fun getCurrentLiveOffset() = 20_000L
                }
                try {
                    val vod = LiveRewindVod("id", 100_000, SystemClock.elapsedRealtime(), "", null)
                    for (recording in listOf(vod, null)) {
                        display.update(player, controls, live = true, recording = recording)
                        assertEquals(View.VISIBLE, controls.bufferHealthGroup.visibility)

                        // The offline event stops the ticker. No further player event is required.
                        display.reset(controls)
                        assertEquals(View.GONE, controls.bufferHealthGroup.visibility)
                        assertFalse(controls.root.refreshAvailabilityIfChanged())

                        display.update(player, controls, live = false, recording = recording)
                        assertEquals(View.GONE, controls.bufferHealthGroup.visibility)
                    }
                } finally {
                    player.release()
                }
            }
        }
    }
}
