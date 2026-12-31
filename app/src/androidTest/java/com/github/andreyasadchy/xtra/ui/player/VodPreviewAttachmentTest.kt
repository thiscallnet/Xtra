package com.github.andreyasadchy.xtra.ui.player

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.ViewGroup
import android.widget.RadioButton
import androidx.core.view.descendants
import androidx.lifecycle.ViewModelProvider
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.ui.main.MainActivity
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

// Opt in with -e previewVodId <public archive with a master and preview>
// on a test profile configured for a fixed rendition.
class VodPreviewAttachmentTest {
    @Test fun freshPlayerAttachesToRunningPreviewAndSwitchesToAuto() {
        val id = InstrumentationRegistry.getArguments().getString("previewVodId")
        assumeTrue(id?.toLongOrNull() != null)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = Uri.parse("https://www.twitch.tv/videos/$id?t=1m")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val saved = context.prefs().getString(C.PLAYER_QUALITY, null)
        val connection = MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java)))
            .setApplicationLooper(android.os.Looper.getMainLooper()).buildAsync()
        try {
            val controller = connection.get(15, TimeUnit.SECONDS)
            ActivityScenario.launch<MainActivity>(intent).use { scenario ->
                fun awaitPlayer(step: String, ready: (Media3Fragment) -> Boolean) {
                    val deadline = SystemClock.elapsedRealtime() + 45_000
                    while (SystemClock.elapsedRealtime() < deadline) {
                        var done = false
                        scenario.onActivity { activity ->
                            val player = activity.supportFragmentManager.findFragmentById(R.id.playerContainer)
                            if (player is Media3Fragment && player.isResumed) done = ready(player)
                        }
                        if (done) return
                        SystemClock.sleep(200)
                    }
                    error("Timed out waiting for $step")
                }
                fun model(player: Media3Fragment) = ViewModelProvider(player)[Media3PlayerViewModel::class.java]
                lateinit var original: Media3PlayerViewModel
                var sourceId: String? = null
                var before = 0L
                awaitPlayer("direct playback") { player ->
                    before = player.getCurrentPosition() ?: 0L
                    original = model(player)
                    sourceId = controller.currentMediaItem?.mediaId
                    before > 5_000 && original.vodRequests.usingPreview && controller.isPlaying && sourceId != null
                }
                scenario.onActivity {
                    assertTrue(original.qualities?.singleOrNull()?.url == requireNotNull(original.quality?.url))
                }
                val state = runBlocking {
                    (context.applicationContext as XtraApp).xtraModule.playbackPersistence
                        .getPlaybackStatesAndWait().first { it.videoId == id }
                }
                scenario.onActivity { activity ->
                    val fresh = requireNotNull(Media3Fragment.newInstance(state.copy(position = 0L)))
                    activity.supportFragmentManager.beginTransaction().replace(R.id.playerContainer, fresh).commitNow()
                }
                awaitPlayer("existing session") { player ->
                    assertNotSame(original, model(player))
                    model(player).vodRequests.usingPreview && model(player).qualities?.size == 1 &&
                        controller.currentMediaItem?.mediaId == sourceId &&
                        (player.getCurrentPosition() ?: 0) >= before - 1_000
                }
                scenario.onActivity {
                    (it.supportFragmentManager.findFragmentById(R.id.playerContainer) as Media3Fragment).showQualityDialog()
                }
                awaitPlayer("adaptive picker") { player ->
                    val sheet = player.childFragmentManager.findFragmentByTag("closeOnPip")
                    val root = sheet?.view as? ViewGroup ?: return@awaitPlayer false
                    val auto = root.descendants.filterIsInstance<RadioButton>().firstOrNull { it.tag == "auto" }
                        ?: return@awaitPlayer false
                    assertTrue(auto.performClick())
                    true
                }
                awaitPlayer("adaptive playback beyond the original position") { player ->
                    model(player).quality?.name == "auto" && controller.isPlaying &&
                        controller.currentMediaItem?.localConfiguration?.uri == model(player).playlistUrl &&
                        (player.getCurrentPosition() ?: 0L) > before + 3_000
                }
            }
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync { MediaController.releaseFuture(connection) }
            context.prefs().edit().putString(C.PLAYER_QUALITY, saved).commit()
        }
    }
}
