package com.github.andreyasadchy.xtra.ui.player

import android.app.Dialog
import android.content.ComponentName
import android.os.SystemClock
import androidx.lifecycle.Lifecycle
import androidx.media3.common.PlaybackException
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.ui.main.MainActivity
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamProxyRecoveryTest {
    @Test fun brokenPlaylistAdvancesToPlayableBackup() = exerciseBackup(200)

    @Test fun unavailablePlaylistAdvancesToPlayableBackup() = exerciseBackup(503)

    @Test fun forbiddenPlaylistStopsAndLeavesNextSessionOrderIntact() = exerciseBackup(403)

    @Test fun recoveredBackupDismissesVisibleTroubleshooter() = exerciseBackup(200, slowBackup = true)

    @Test fun backgroundDenialStopsEvenAfterProxySettingsChange() = exerciseBackup(403, background = true)

    private enum class Stall { STARTUP, SEGMENT, REPEATED }

    @Test fun hangingPlaylistSwitchesBeforeNormalRetryTimeout() = exerciseBackup(200, stall = Stall.STARTUP)

    @Test fun stalledSegmentSwitchesAfterPlaybackStarts() = exerciseBackup(200, stall = Stall.SEGMENT)

    @Test fun repeatedShortStallsSwitchEvenWhenEachDownloadResumes() = exerciseBackup(200, stall = Stall.REPEATED)

    private fun exerciseBackup(status: Int, slowBackup: Boolean = false, stall: Stall? = null, background: Boolean = false) {
        val releaseDenial = CountDownLatch(1)
        val promptShown = CountDownLatch(1)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val prefs = instrumentation.targetContext.prefs()
        val saved = prefs.all
        val paths = CopyOnWriteArrayList<String>()
        val assets = instrumentation.context.assets
        val clip = assets.open("live_clip/ts/clip.m3u8").bufferedReader().use { it.readText() }
        val segments = clip.substringAfter("#EXT-X-INDEPENDENT-SEGMENTS").substringBefore("#EXT-X-ENDLIST")
        // Each copy restarts the MPEG-TS timestamps. Tell Media3 to reset its adjuster.
        val loops = List(4) { segments }.joinToString("#EXT-X-DISCONTINUITY")
        val primary = clip.replace(segments, loops).replace("segment_", "primary/segment_")
        val finished = CountDownLatch(1)
        val workers = CopyOnWriteArrayList<Thread>()
        ServerSocket(0, 10, InetAddress.getByName("127.0.0.1")).use { server ->
            val base = "http://127.0.0.1:${server.localPort}"
            val worker = thread(isDaemon = true) {
                while (!server.isClosed) {
                    try {
                        val client = server.accept()
                        workers += thread(isDaemon = true) {
                            try {
                                client.use connection@{ socket ->
                                    socket.soTimeout = 3000
                                    val input = socket.getInputStream().bufferedReader()
                                    val path = input.readLine()?.split(' ')?.getOrNull(1) ?: return@connection
                                    while (!input.readLine().isNullOrEmpty()) Unit
                                    paths.add(path)
                                    if (background && path == "/broken.m3u8") {
                                        if (!releaseDenial.await(15, TimeUnit.SECONDS)) return@connection
                                    }
                                    val bytes = when (path) {
                                        "/broken.m3u8" -> if (stall == null) "invalid playlist".toByteArray() else primary.toByteArray()
                                        "/backup.m3u8" -> assets.open("live_clip/ts/clip.m3u8").use { it.readBytes() }
                                        else -> assets.open("live_clip/ts/${path.substringAfterLast('/')}").use { it.readBytes() }
                                    }
                                    val result = if (path == "/broken.m3u8") status else 200
                                    val headers = "HTTP/1.1 $result Test\r\nConnection: close\r\nContent-Length: ${bytes.size}\r\n\r\n"
                                    socket.getOutputStream().apply {
                                        write(headers.toByteArray())
                                        var offset = 0
                                        val throttle = when {
                                            stall == Stall.STARTUP && path == "/broken.m3u8" -> 25
                                            path == "/primary/segment_003.ts" -> if (stall == Stall.REPEATED) 12 else 25
                                            else -> 0
                                        }
                                        repeat(throttle) {
                                            if (finished.await(1, TimeUnit.SECONDS)) return@connection
                                            write(bytes[offset++].toInt())
                                            flush()
                                        }
                                        if (slowBackup && path == "/backup.m3u8") {
                                            // Keep the connection alive until the real buffering prompt appears.
                                            while (offset < 25 && !promptShown.await(1, TimeUnit.SECONDS)) {
                                                write(bytes[offset++].toInt())
                                                flush()
                                            }
                                        }
                                        write(bytes, offset, bytes.size - offset)
                                    }
                                }
                            } catch (_: IOException) {
                                // A source switch cancels in-flight requests.
                            }
                        }
                    } catch (_: SocketException) {
                        // Closing the server or cancelling a loader interrupts the socket.
                    }
                }
            }
            try {
                if (background) prefs.edit().putBoolean(C.SETTINGS_BACKGROUND_PLAYBACK, true)
                    .putBoolean(C.PLAYER_HEADPHONE_BACKGROUND_PLAYBACK, true)
                    .putBoolean(C.PLAYER_PICTURE_IN_PICTURE, false).commit()
                prefs.edit().putBoolean(C.PLAYER_STREAM_PROXY, true)
                    // A second configured route also launches a parallel playlist inspection.
                    .putString(C.PLAYER_PROXY_URL, if (background) "$base/broken.m3u8" else "$base/broken.m3u8\n$base/backup.m3u8")
                    .putBoolean(C.PLAYER_VAFT_ENABLED, status == 403)
                    .putBoolean(C.PLAYER_BUFFERING_POPUP, true)
                    .putBoolean(C.SETTINGS_CHAT_ENABLED, false)
                    .putString(C.PLAYER_QUALITY, "auto").commit()
                ActivityScenario.launch(MainActivity::class.java).use playback@{ scenario ->
                    scenario.onActivity { it.startStream(Stream(channelLogin = "xtrafixture", channelName = "Fixture")) }
                    if (background) {
                        val context = instrumentation.targetContext
                        val observer = MediaController.Builder(
                            context, SessionToken(context, ComponentName(context, PlaybackService::class.java)),
                        ).setApplicationLooper(android.os.Looper.getMainLooper()).buildAsync().get(10, TimeUnit.SECONDS)
                        try {
                            val deadline = SystemClock.elapsedRealtime() + 10_000
                            while (paths.isEmpty() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(50)
                            assertTrue("No pending request", "/broken.m3u8" in paths)
                            scenario.moveToState(Lifecycle.State.CREATED)
                            prefs.edit().putString(C.PLAYER_PROXY_URL, "$base/backup.m3u8").commit()
                            instrumentation.runOnMainSync { assertTrue(observer.playWhenReady) }
                            releaseDenial.countDown()
                            var stopped = false
                            val timeout = SystemClock.elapsedRealtime() + 8_000
                            while (!stopped && SystemClock.elapsedRealtime() < timeout) {
                                instrumentation.runOnMainSync {
                                    stopped = !observer.playWhenReady &&
                                        observer.playerError?.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
                                }
                                SystemClock.sleep(50)
                            }
                            assertTrue("Background service did not stop on denial", stopped)
                            SystemClock.sleep(2_000)
                            assertTrue("Retried denied request: $paths", paths == listOf("/broken.m3u8"))
                        } finally {
                            instrumentation.runOnMainSync { observer.release() }
                            scenario.moveToState(Lifecycle.State.RESUMED)
                            scenario.onActivity { it.closePlayer() }
                        }
                        return@playback
                    }
                    val deadline = SystemClock.elapsedRealtime() + when (stall) {
                        Stall.STARTUP -> 15_000
                        Stall.SEGMENT -> 25_000
                        Stall.REPEATED -> 45_000
                        null -> if (slowBackup) 55_000 else 35_000
                    }
                    var denied = false
                    var primaryPosition = 0L
                    val dialogField = Media3Fragment::class.java.getDeclaredField("playbackTroubleshooterDialog")
                        .apply { isAccessible = true }
                    var played = false
                    var prompt: Dialog? = null
                    while (!played && !denied && SystemClock.elapsedRealtime() < deadline) {
                        SystemClock.sleep(150)
                        scenario.onActivity { activity ->
                            val fragment = activity.supportFragmentManager.findFragmentById(R.id.playerContainer)
                                as? Media3Fragment ?: return@onActivity
                            val model = ViewModelProvider(fragment)[Media3PlayerViewModel::class.java]
                            if (slowBackup && prompt == null && "/backup.m3u8" in paths) {
                                prompt = (dialogField.get(fragment) as? Dialog)?.takeIf { it.isShowing }
                                if (prompt != null) promptShown.countDown()
                            }
                            if (status == 403) {
                                denied = fragment.view?.findViewById<android.view.View>(R.id.playerErrorContainer)?.isShown == true
                            }
                            val position = fragment.getCurrentPosition() ?: 0L
                            if (model.customStreamProxyIndex == 0) primaryPosition = maxOf(primaryPosition, position)
                            played = "/segment_000.ts" in paths && model.customStreamProxyIndex == 1 &&
                                model.liveFirstFrameRendered && position in 501L..4_999L
                        }
                    }
                    if (status == 403) {
                        assertTrue("No terminal error: $paths", denied)
                        SystemClock.sleep(2_000)
                        assertTrue("Rerouted a denial: $paths", paths.all { it == "/broken.m3u8" })
                        scenario.onActivity { it.closePlayer() }
                        return@playback
                    }
                    scenario.onActivity {
                        if (slowBackup) {
                            assertTrue("The buffering prompt never appeared. Requests: $paths", prompt != null)
                            assertFalse("Backup resumed with stale recovery actions", prompt?.isShowing == true)
                        }
                        it.closePlayer()
                    }
                    if (stall == Stall.SEGMENT || stall == Stall.REPEATED) {
                        assertTrue("Primary never played", primaryPosition > 500)
                        if (stall == Stall.REPEATED) {
                            assertTrue("Did not play through the first pause: $primaryPosition", primaryPosition > 12_000)
                            assertTrue("Switched on a single pause: $paths", paths.count { it == "/primary/segment_003.ts" } >= 2)
                        }
                    }
                    assertTrue("No backup playback. Requests: $paths", played)
                    assertTrue("Unexpected order: $paths", paths.first() == "/broken.m3u8" && "/backup.m3u8" in paths)
                    assertTrue("Backup segments missing: $paths", paths.any { it.endsWith(".ts") })
                }
                if (stall == Stall.STARTUP || (status == 403 && !background)) {
                    paths.clear()
                    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                        scenario.onActivity { it.startStream(Stream(channelLogin = "xtrafixture", channelName = "Fixture")) }
                        val deadline = SystemClock.elapsedRealtime() + 10_000
                        while (paths.isEmpty() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(100)
                        scenario.onActivity { it.closePlayer() }
                        val expected = if (status == 403) "/broken.m3u8" else "/backup.m3u8"
                        assertTrue("Wrong proxy after reopen: $paths", paths.firstOrNull() == expected)
                    }
                }
            } finally {
                promptShown.countDown()
                releaseDenial.countDown()
                finished.countDown()
                server.close()
                worker.join(4000)
                workers.forEach { it.join(4000) }
                val editor = prefs.edit()
                for (key in listOf(C.PLAYER_STREAM_PROXY, C.PLAYER_PROXY_URL, C.PLAYER_VAFT_ENABLED,
                    C.PLAYER_BUFFERING_POPUP, C.SETTINGS_CHAT_ENABLED, C.PLAYER_QUALITY,
                    C.SETTINGS_BACKGROUND_PLAYBACK, C.PLAYER_HEADPHONE_BACKGROUND_PLAYBACK, C.PLAYER_PICTURE_IN_PICTURE)) {
                    when (val value = saved[key]) {
                        is Boolean -> editor.putBoolean(key, value)
                        is String -> editor.putString(key, value)
                        else -> editor.remove(key)
                    }
                }
                editor.commit()
            }
        }
    }
}
