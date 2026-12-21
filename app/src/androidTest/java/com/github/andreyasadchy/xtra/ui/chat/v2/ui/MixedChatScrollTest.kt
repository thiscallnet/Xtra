package com.github.andreyasadchy.xtra.ui.chat.v2.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.drawable.BitmapDrawable
import android.util.Base64
import android.util.Log
import android.view.Choreographer
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.*
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.*
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.*
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatPiece
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatRowCompiler
import com.github.andreyasadchy.xtra.ui.following.overview.StreamShelfLifecycleTestActivity
import com.github.andreyasadchy.xtra.util.ChatRenderDiagnostics
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.system.measureNanoTime

@SdkSuppress(minSdkVersion = 28)
class MixedChatScrollTest {
    private fun asset(name: String) = ChatAssetSpec(ChatAssetKey("https://fixture.invalid/$name"), 64, 64, 56)

    private fun catalog(provider: ChatAssetProvider, name: String, animated: Boolean) =
        ScopedEmoteCatalog(channel = mapOf(name to ChatCatalogEmote(name, asset(name), provider, animated)))

    private fun rows() = with(ChatRowCompiler(emoteHeightPx = 56, badgeHeightPx = 36)) {
        val catalog = ChatCatalogSnapshot(
            revision = 1,
            sevenTv = catalog(ChatAssetProvider.SEVEN_TV, "Dance", true),
            bttv = catalog(ChatAssetProvider.BTTV, "Wave", true),
            ffz = catalog(ChatAssetProvider.FFZ, "Smile", false),
            badges = listOf("subscriber", "moderator").associate {
                "$it:1" to ChatCatalogBadge(it, asset(it), ChatAssetProvider.TWITCH)
            },
        )
        List(600) { i ->
            val segments = buildList {
                add(ChatSegment.Text("That last round was so close! Dance Wave Smile "))
                add(ChatSegment.Emote(asset("Kappa"), "Kappa", false))
                add(ChatSegment.Emote(asset("channel-${i % 96}"), "channel$i", false))
                if (i % 3 == 0) add(ChatSegment.Cheermote(asset("Cheer"), "Cheer100", 100, null))
                if (i % 5 == 0) add(ChatSegment.Gif("dance", asset("gif").key.value, "Dance GIF"))
            }
            compile(ChatMessage(
                ChatMessageId("line-$i"), "room", i.toLong(), ChatUser("$i", "viewer$i", "Viewer$i", null),
                listOf(ChatBadgeRef("subscriber", "1"), ChatBadgeRef("moderator", "1")), segments,
                kind = if (i % 7 == 0) ChatMessageKind.ANNOUNCEMENT else ChatMessageKind.CHAT,
                reply = if (i % 4 == 0) ChatReply(ChatMessageId("parent"), "What happened?", "1", "Sam",
                    "sam", null, null, null, null) else null,
            ), catalog)
        }
    }

    @Test
    fun attachedMixedRowsScrollAndDraw() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val rows = rows()
        val pieces = rows.flatMap { it.pieces }
        assertTrue(pieces.any { it is ChatPiece.Gif })
        assertTrue(pieces.any { it is ChatPiece.Badge })
        assertTrue(pieces.any { it is ChatPiece.Reply })
        assertTrue(rows.any { it.eventPresentation != null })
        assertTrue(pieces.filterIsInstance<ChatPiece.Emote>().map { it.fallback }.containsAll(listOf("Kappa", "Dance", "Wave", "Smile")))
        // Two-frame local GIF. Exercise Android's animation lifecycle without a network dependency.
        val gif = Base64.decode("R0lGODlhAQABAIAAAP8AAAD/ACH/C05FVFNDQVBFMi4wAwEAAAAh+QQACgAAACwAAAAAAQABAAACAkQBACH5BAAKAAAALAAAAAABAAEAAAICTAEAOw==", Base64.DEFAULT)
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(0xff3f97ed.toInt()) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val assets = ChatAssetRepository(scope, ChatAssetLoader { key ->
            val animated = key.value.substringAfterLast('/') in setOf("gif", "Dance", "Wave", "Cheer")
            object : ChatImageHandle {
                override fun intrinsicDimensions() = ChatAssetDimensions(64, 64)
                override fun holdsDecodedImage() = true
                override fun evictWhenUnobserved() = animated
                override fun newDrawable() = if (animated) ImageDecoder.decodeDrawable(
                    ImageDecoder.createSource(ByteBuffer.wrap(gif))
                ) else BitmapDrawable(context.resources, bitmap)
            }
        })
        try {
            ActivityScenario.launch<StreamShelfLifecycleTestActivity>(
                Intent(context, StreamShelfLifecycleTestActivity::class.java),
            ).use { scenario ->
                lateinit var list: RecyclerView
                scenario.onActivity { activity ->
                    assets.prefetch(List(480) { asset("cached-$it").key })
                    list = RecyclerView(activity).apply {
                        layoutManager = LinearLayoutManager(activity)
                        itemAnimator = null
                        adapter = ChatTimelineAdapter(assets, 14f, true).also { it.replaceAll(rows) }
                    }
                    activity.root.addView(list)
                }
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                // Alternate cache sizes and let Android draw each frame, including GIF callbacks.
                for ((round, cache) in listOf(2, 28, 28, 2, 2, 28, 28, 28, 28).withIndex()) {
                    val forward = round >= 6
                    val done = CountDownLatch(1)
                    val times = LongArray(48)
                    val frames = LongArray(48)
                    scenario.onActivity {
                        assertTrue(list.isAttachedToWindow && list.childCount > 0)
                        list.setItemViewCacheSize(cache)
                        ChatRenderDiagnostics.snapshotAndReset()
                        val clock = Choreographer.getInstance()
                        clock.postFrameCallback(object : Choreographer.FrameCallback {
                            var step = 0
                            var last = 0L
                            override fun doFrame(time: Long) {
                                if (step > 0) frames[step - 1] = time - last
                                if (step == times.size) {
                                    done.countDown()
                                    return
                                }
                                last = time
                                times[step] = measureNanoTime { list.scrollBy(0, if (forward || step % 24 < 12) 100 else -100) }
                                step++
                                clock.postFrameCallback(this)
                            }
                        })
                    }
                    assertTrue(done.await(15, TimeUnit.SECONDS))
                    val stats = ChatRenderDiagnostics.snapshotAndReset()
                    Log.i("MixedScroll", "cache=$cache forward=$forward round=$round scrollUs=${times.sum() / 1000} " +
                        "frameP95Us=${frames.sorted()[45] / 1000} binds=${stats.binds} draws=${stats.draws} active=${stats.activeAnimations}")
                    assertTrue(stats.draws > 0 && stats.activeAnimations > 0)
                }
                scenario.onActivity {
                    list.adapter = null
                    val detached = ChatRenderDiagnostics.snapshotAndReset()
                    assertEquals(0, detached.activeAnimations)
                    assertEquals(0, detached.activeAssetObservers)
                    assertEquals(assets.cachedStateCount(), detached.retainedDecodedAssetHandles)
                }
            }
        } finally {
            scope.cancel()
        }
    }
}
