package com.github.andreyasadchy.xtra.ui.player

import android.app.Dialog
import android.os.SystemClock
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.ui.main.MainActivity
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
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

    @Test fun rejectedPlaylistAdvancesToPlayableBackup() = exerciseBackup(403)

    @Test fun recoveredBackupDismissesVisibleTroubleshooter() = exerciseBackup(200, slowBackup = true)

    private fun exerciseBackup(status: Int, slowBackup: Boolean = false) {
        val promptShown = CountDownLatch(1)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val prefs = instrumentation.targetContext.prefs()
        val saved = prefs.all
        val paths = CopyOnWriteArrayList<String>()
        val assets = instrumentation.context.assets
        ServerSocket(0, 10, InetAddress.getByName("127.0.0.1")).use { server ->
            val base = "http://127.0.0.1:${server.localPort}"
            val worker = thread(isDaemon = true) {
                while (!server.isClosed) {
                    try {
                        server.accept().use connection@{ socket ->
                            socket.soTimeout = 3000
                            val input = socket.getInputStream().bufferedReader()
                            val path = input.readLine()?.split(' ')?.getOrNull(1) ?: return@connection
                            while (!input.readLine().isNullOrEmpty()) Unit
                            paths.add(path)
                            val bytes = when (path) {
                                "/broken.m3u8" -> "invalid playlist".toByteArray()
                                "/backup.m3u8" -> assets.open("live_clip/ts/clip.m3u8").use { it.readBytes() }
                                else -> assets.open("live_clip/ts/${path.substringAfterLast('/')}").use { it.readBytes() }
                            }
                            val result = if (path == "/broken.m3u8") status else 200
                            val headers = "HTTP/1.1 $result Test\r\nConnection: close\r\nContent-Length: ${bytes.size}\r\n\r\n"
                            socket.getOutputStream().apply {
                                write(headers.toByteArray())
                                var offset = 0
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
                    } catch (_: SocketException) {
                        // Closing the server or cancelling a loader interrupts the socket.
                    }
                }
            }
            try {
                prefs.edit().putBoolean(C.PLAYER_STREAM_PROXY, true)
                    .putString(C.PLAYER_PROXY_URL, "$base/broken.m3u8\n$base/backup.m3u8")
                    .putBoolean(C.PLAYER_VAFT_ENABLED, status == 403)
                    .putBoolean(C.PLAYER_BUFFERING_POPUP, true)
                    .putBoolean(C.SETTINGS_CHAT_ENABLED, false)
                    .putString(C.PLAYER_QUALITY, "auto").commit()
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    scenario.onActivity { it.startStream(Stream(channelLogin = "xtrafixture", channelName = "Fixture")) }
                    val deadline = SystemClock.elapsedRealtime() + if (slowBackup) 55_000 else 35_000
                    val dialogField = Media3Fragment::class.java.getDeclaredField("playbackTroubleshooterDialog")
                        .apply { isAccessible = true }
                    var played = false
                    var prompt: Dialog? = null
                    while (!played && SystemClock.elapsedRealtime() < deadline) {
                        SystemClock.sleep(150)
                        scenario.onActivity { activity ->
                            val fragment = activity.supportFragmentManager.findFragmentById(R.id.playerContainer)
                                as? Media3Fragment ?: return@onActivity
                            val model = ViewModelProvider(fragment)[Media3PlayerViewModel::class.java]
                            if (slowBackup && prompt == null && "/backup.m3u8" in paths) {
                                prompt = (dialogField.get(fragment) as? Dialog)?.takeIf { it.isShowing }
                                if (prompt != null) promptShown.countDown()
                            }
                            played = model.customStreamProxyIndex == 1 && model.liveFirstFrameRendered &&
                                (fragment.getCurrentPosition() ?: 0) > 500
                        }
                    }
                    scenario.onActivity {
                        if (slowBackup) {
                            assertTrue("The buffering prompt never appeared. Requests: $paths", prompt != null)
                            assertFalse("Backup resumed with stale recovery actions", prompt?.isShowing == true)
                        }
                        it.closePlayer()
                    }
                    assertTrue("No backup playback. Requests: $paths", played)
                    assertTrue("Unexpected order: $paths", paths.first() == "/broken.m3u8" && "/backup.m3u8" in paths)
                    assertTrue("Backup segments missing: $paths", paths.any { it.endsWith(".ts") })
                }
            } finally {
                promptShown.countDown()
                server.close()
                worker.join(4000)
                val editor = prefs.edit()
                for (key in listOf(C.PLAYER_STREAM_PROXY, C.PLAYER_PROXY_URL, C.PLAYER_VAFT_ENABLED,
                    C.PLAYER_BUFFERING_POPUP, C.SETTINGS_CHAT_ENABLED, C.PLAYER_QUALITY)) {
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
