package com.github.andreyasadchy.xtra.ui.player

import android.net.Uri
import android.view.View
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.ui.chat.v2.ChatMessageTextViewTestActivity
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class VaftAdPreviewViewTest {
    @Test fun hiddenPreviewStaysEmptyUntilShownAndReusesItsViewAfterRelease() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val assets = instrumentation.context.assets
        val dir = createTempDirectory(instrumentation.targetContext.cacheDir.toPath(), "preview").toFile()
        try {
            for (file in checkNotNull(assets.list("live_clip/ts"))) {
                assets.open("live_clip/ts/$file").use { input ->
                    File(dir, file).outputStream().use { input.copyTo(it) }
                }
            }
            val uri = Uri.fromFile(File(dir, "clip.m3u8")).toString()
            val frame = CountDownLatch(1)
            ActivityScenario.launch(ChatMessageTextViewTestActivity::class.java).use { scenario ->
                lateinit var preview: VaftAdPreviewView
                lateinit var surface: PlayerView
                scenario.onActivity { activity ->
                    val runtime = (activity.application as XtraApp).xtraModule.streamMedia3Runtime
                    preview = VaftAdPreviewView(activity)
                    activity.setContentView(preview)
                    preview.releaseSoon()
                    preview.release()
                    assertEquals(View.GONE, preview.visibility)
                    assertEquals(0, preview.childCount)
                    preview.show(runtime, uri)
                    surface = preview.findViewById(R.id.vaftAdPreviewPlayer)
                    val player = checkNotNull(surface.player)
                    player.addListener(object : Player.Listener {
                        override fun onRenderedFirstFrame() = frame.countDown()
                    })
                    preview.show(runtime, uri)
                    assertSame(player, surface.player)
                    assertEquals(View.VISIBLE, preview.visibility)
                }
                assertTrue("Preview did not render", frame.await(15, TimeUnit.SECONDS))
                scenario.onActivity { activity ->
                    preview.release()
                    assertNull(surface.player)
                    assertEquals(View.GONE, preview.visibility)
                    preview.show((activity.application as XtraApp).xtraModule.streamMedia3Runtime, uri)
                    assertSame(surface, preview.findViewById<PlayerView>(R.id.vaftAdPreviewPlayer))
                    assertTrue(surface.player != null)
                    activity.setContentView(View(activity))
                    assertNull(surface.player)
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
