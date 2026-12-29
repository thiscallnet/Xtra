package com.github.andreyasadchy.xtra.ui.chat.v2.ui

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import android.view.PixelCopy
import android.view.Window
import android.widget.LinearLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.ui.chat.v2.ChatMessageTextViewTestActivity
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.ChatAssetLoader
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.ChatAssetRepository
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.ChatImageHandle
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.NativeEmoteAtlas
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetKey
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetSpec
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessageId
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatPiece
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatRowUiModel
import com.github.andreyasadchy.xtra.util.ChatRenderDiagnostics
import java.nio.ByteBuffer
import java.util.BitSet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test

class ChatAnimationBenchmark {
    /** Pass -e animatedChatBenchmark true. Optionally add -e chatAtlas true to force the native decoder. */
    @Test
    fun replayAnimatedTimeline() {
        assumeTrue(Build.VERSION.SDK_INT >= 31)
        assumeTrue(InstrumentationRegistry.getArguments().getString("animatedChatBenchmark") == "true")
        val workload = AnimatedChatWorkload(InstrumentationRegistry.getArguments().getString("chatAtlas") == "true")
        ActivityScenario.launch(ChatMessageTextViewTestActivity::class.java).use { scenario ->
            val compareGroups = InstrumentationRegistry.getArguments().getString("compareTextureGroups") == "true"
            val paired = compareGroups || InstrumentationRegistry.getArguments().getString("compareSpriteReuse") == "true"
            for (run in -1..(if (paired) 7 else 2)) {
                val enabled = !paired || run % 4 == 1 || run % 4 == 2
                val reuse = compareGroups || enabled
                val group = !compareGroups || enabled
                val start = SystemClock.elapsedRealtime()
                val cpu = Process.getElapsedCpuTime()
                scenario.onActivity { workload.start(it, reuse, group) }
                try {
                    Thread.sleep(8000)
                } finally {
                    val elapsed = SystemClock.elapsedRealtime() - start
                    val used = Process.getElapsedCpuTime() - cpu
                    scenario.onActivity {
                        Log.i("ChatBench", "run=$run cpuMs=$used wallMs=$elapsed ${workload.stop()} reuse=$reuse group=$group")
                    }
                }
            }
        }
    }

    /** Paired two-frame, 10 fps GIF. Pass -e distinctAtlases true for five clocks per row. */
    @Test
    fun compareAnimatedRows() {
        assumeTrue(Build.VERSION.SDK_INT >= 31)
        assumeTrue(InstrumentationRegistry.getArguments().getString("atlasBenchmark") == "true")
        val bytes = Base64.decode("R0lGODlhAQABAIAAAP8AAAD/ACH/C05FVFNDQVBFMi4wAwEAAAAh+QQACgAAACwAAAAAAQABAAACAkQBACH5BAAKAAAALAAAAAABAAEAAAICTAEAOw==", Base64.DEFAULT)
        val distinct = InstrumentationRegistry.getArguments().getString("distinctAtlases") == "true"
        val specs = List(if (distinct) 5 else 1) {
            ChatAssetSpec(ChatAssetKey("https://example.invalid/emote$it.gif"), 1, 1, 46)
        }
        val atlases = specs.associate { spec ->
            spec.key to requireNotNull(runBlocking { NativeEmoteAtlas.decode(bytes) }).getConstantState()
        }
        val rows = List(20) { index ->
            ChatRowUiModel(
                id = ChatMessageId("line-$index"), channelId = "test", timestampText = null,
                pieces = buildList {
                    add(ChatPiece.Username("Viewer $index", Color.CYAN))
                    add(ChatPiece.Text(" Nice play "))
                    repeat(5) {
                        add(ChatPiece.Emote(specs[it % specs.size], "Dance"))
                        add(ChatPiece.Text(" "))
                    }
                },
                background = Color.TRANSPARENT, accessibilityText = "Animation test row",
                reply = null, source = null, isAction = false,
            )
        }
        ActivityScenario.launch(ChatMessageTextViewTestActivity::class.java).use { scenario ->
            var reference: BitSet? = null
            // Warm both implementations before timing the two ABBA blocks.
            val order = listOf(false, true) + listOf(false, true, true, false, false, true, true, false)
            for ((index, native) in order.withIndex()) {
                val i = index - 2
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
                val assets = ChatAssetRepository(scope, ChatAssetLoader { key ->
                    ChatImageHandle {
                        if (native) atlases.getValue(key).newDrawable()
                        else ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(bytes)))
                    }
                })
                try {
                    scenario.onActivity { activity ->
                        activity.root.removeAllViews()
                        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
                        activity.root.addView(list)
                        for (row in rows) {
                            val view = ChatMessageTextView(activity, assets)
                            view.setEdgePaddingDp(0)
                            view.setMessageTextSizeSp(14f)
                            view.bind(row)
                            list.addView(view)
                        }
                    }
                    Thread.sleep(1500)
                    lateinit var window: Window
                    scenario.onActivity { window = it.window }
                    val coverage = verifyAnimation(window)
                    if (reference == null) reference = coverage else {
                        coverage.xor(reference)
                        check(coverage.cardinality() < reference.cardinality() / 100) {
                            "Emote pixel coverage moved by ${coverage.cardinality()} pixels"
                        }
                    }
                    if (i < 0) continue
                    ChatRenderDiagnostics.snapshotAndReset()
                    val start = SystemClock.elapsedRealtime()
                    val cpu = Process.getElapsedCpuTime()
                    Thread.sleep(5000)
                    val used = Process.getElapsedCpuTime() - cpu
                    val stats = ChatRenderDiagnostics.snapshotAndReset()
                    Log.i("AtlasBench", "run=$i distinct=$distinct native=$native cpuMs=$used wallMs=${SystemClock.elapsedRealtime() - start} draws=${stats.draws} invalidations=${stats.animationInvalidations} active=${stats.activeAnimations}")
                } finally {
                    scenario.onActivity { it.root.removeAllViews() }
                    scope.cancel()
                }
            }
        }
    }

    private fun verifyAnimation(window: Window): BitSet {
        val width = window.decorView.width
        val bitmap = Bitmap.createBitmap(width, window.decorView.height, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(width * bitmap.height)
        var red = false
        var green = false
        try {
            repeat(32) {
                val latch = CountDownLatch(1)
                var status = -1
                PixelCopy.request(window, bitmap, { status = it; latch.countDown() }, Handler(Looper.getMainLooper()))
                check(latch.await(3, TimeUnit.SECONDS) && status == PixelCopy.SUCCESS)
                bitmap.getPixels(pixels, 0, width, 0, 0, width, bitmap.height)
                red = red || pixels.count { it == Color.RED } > 1000
                green = green || pixels.count { it == Color.GREEN } > 1000
                if (red && green) {
                    val coverage = BitSet(pixels.size)
                    for (i in pixels.indices) {
                        if (pixels[i] == Color.RED || pixels[i] == Color.GREEN) coverage.set(i)
                    }
                    return coverage
                }
                Thread.sleep(47)
            }
            error("Expected both animation frames, red=$red green=$green")
        } finally {
            bitmap.recycle()
        }
    }
}
