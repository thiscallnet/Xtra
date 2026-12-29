package com.github.andreyasadchy.xtra.ui.chat.v2.assets

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.Animatable
import android.graphics.RenderNode
import android.graphics.Rect
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import androidx.test.core.app.ActivityScenario
import com.github.andreyasadchy.xtra.ui.chat.v2.ChatMessageTextViewTestActivity
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.View
import android.util.Base64
import androidx.test.platform.app.InstrumentationRegistry
import coil3.asDrawable
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.github.andreyasadchy.xtra.ui.chat.v2.ui.ChatSpriteLayer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class NativeEmoteAtlasTest {
    // Looping 1x1 GIF with a red frame for 40 ms and a blue frame for 120 ms.
    private val gif = (
        "47494638396101000100800000ff00000000ff" +
            "21ff0b4e45545343415045322e300301000000" +
            "21f90400040000002c0000000001000100000202440100" +
            "21f904000c0000002c00000000010001000002024c01003b"
        ).chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun interleavedSpritesMatchPainterOrderAcrossClipsAndReuse() = runBlocking {
        assumeTrue(Build.VERSION.SDK_INT >= 31)
        val a = requireNotNull(NativeEmoteAtlas.decode(gif))
        val b = a.getConstantState().newDrawable()
        ActivityScenario.launch(ChatMessageTextViewTestActivity::class.java).use { scenario ->
            lateinit var target: View
            var x = 56
            var clip = 80
            var groups = 0
            scenario.onActivity { activity ->
                a.setBounds(0, 0, 20, 20)
                b.setBounds(0, 0, 20, 20)
                a.alpha = 128
                b.colorFilter = PorterDuffColorFilter(Color.GREEN, PorterDuff.Mode.SRC_IN)
                target = object : View(activity) {
                    private val layer = ChatSpriteLayer()
                    override fun onDraw(canvas: Canvas) {
                        canvas.drawColor(Color.BLACK)
                        layer.begin()
                        layer.add(a, 0, 0)
                        layer.add(b, 28, 0)
                        layer.add(a, x, 0)
                        groups = layer.finish(canvas, clip, 20)
                        canvas.save()
                        canvas.translate(0f, 20f)
                        canvas.clipRect(0, 0, clip, 20)
                        a.drawAt(canvas, Rect(0, 0, 20, 20))
                        b.drawAt(canvas, Rect(28, 0, 48, 20))
                        a.drawAt(canvas, Rect(x, 0, x + 20, 20))
                        canvas.restore()
                    }
                }
                activity.root.addView(target, 80, 40)
            }
            fun frame(change: () -> Unit = {}) {
                val done = CountDownLatch(1)
                val pixels = Bitmap.createBitmap(80, 40, Bitmap.Config.ARGB_8888)
                var result = -1
                scenario.onActivity { activity ->
                    change()
                    target.viewTreeObserver.registerFrameCommitCallback {
                        val xy = IntArray(2)
                        target.getLocationInWindow(xy)
                        val rect = Rect(0, 0, 80, 40).apply { offset(xy[0], xy[1]) }
                        PixelCopy.request(activity.window, rect, pixels, { status ->
                            result = status
                            done.countDown()
                        }, Handler(Looper.getMainLooper()))
                    }
                    target.invalidate()
                }
                assertTrue(done.await(10, TimeUnit.SECONDS))
                assertEquals(PixelCopy.SUCCESS, result)
                for (i in 0 until 80) assertEquals("pixel $i", pixels.getPixel(i, 30), pixels.getPixel(i, 10))
            }
            frame()
            frame()
            assertEquals(2, groups)
            frame { x = 38 }
            frame()
            assertEquals(3, groups)
            frame { clip = 0 }
            frame { clip = 80; x = 56; a.alpha = 255 }
            frame { a.colorFilter = PorterDuffColorFilter(Color.BLUE, PorterDuff.Mode.SRC_IN) }
        }
    }

    @Test
    fun reuseRequiresTheSameClipGeometryPaintAndFrame() = runBlocking {
        assumeTrue(Build.VERSION.SDK_INT >= 31)
        val sprite = requireNotNull(NativeEmoteAtlas.decode(gif))
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val layer = ChatSpriteLayer()
            val root = RenderNode("test").apply { setPosition(0, 0, 40, 20) }
            fun render(x: Int = 16, width: Int = 40): Int {
                layer.begin()
                layer.add(sprite, 2, 1)
                layer.add(sprite, x, 1)
                return try {
                    layer.finish(root.beginRecording(), width, 20)
                } finally {
                    root.endRecording()
                }
            }
            sprite.setBounds(0, 0, 10, 10)
            sprite.start()
            try {
                assertEquals(0, render())
                assertEquals(1, render())
                sprite.alpha = 128
                assertEquals(0, render())
                assertEquals(0, render(width = 20))
                assertEquals(1, render(width = 20))
                assertEquals(0, render(x = 14, width = 20))
                assertEquals(0, render())
                sprite.getConstantState().apply { tick(startedAt + 40) }
                assertEquals(0, render())
                assertEquals(1, render())
            } finally {
                sprite.stop()
            }
        }
    }

    @Test
    fun twoAtlasesPublishOneRowAfterBothFramesAdvance() = runBlocking {
        assumeTrue(Build.VERSION.SDK_INT >= 31)
        val first = requireNotNull(NativeEmoteAtlas.decode(gif))
        val second = requireNotNull(NativeEmoteAtlas.decode(gif.copyOf()))
        assertTrue(first.getConstantState().sheet === second.getConstantState().sheet)
        assertTrue(first.getConstantState() !== second.getConstantState())
        val changedPalette = gif.copyOf().apply { this[13] = 0 }
        val third = requireNotNull(NativeEmoteAtlas.decode(changedPalette))
        assertTrue(first.getConstantState().sheet !== third.getConstantState().sheet)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val layer = ChatSpriteLayer()
            val host = object : android.widget.FrameLayout(instrumentation.targetContext) {
                var changes = 0
                override fun onDescendantInvalidated(child: View, target: View) { changes++ }
            }
            val row = View(host.context)
            host.addView(row)
            val callback = object : Drawable.Callback {
                override fun invalidateDrawable(who: Drawable) {
                    check(layer.update(who as AtlasSprite, row))
                }
                override fun scheduleDrawable(who: Drawable, what: Runnable, `when`: Long) = Unit
                override fun unscheduleDrawable(who: Drawable, what: Runnable) = Unit
            }
            val sprites = listOf(first, second)
            try {
                layer.begin()
                sprites.forEachIndexed { index, sprite ->
                    sprite.callback = callback
                    sprite.setBounds(0, 0, 10, 10)
                    sprite.start()
                    layer.add(sprite, index * 10, 0)
                    if (index == 0) layer.add(sprite, 0, 10)
                }
                val root = RenderNode("test").apply { setPosition(0, 0, 20, 20) }
                layer.finish(root.beginRecording(), 20, 20)
                root.endRecording()
                host.changes = 0
                val changed = mutableListOf<AtlasSprite>()
                for (sprite in sprites) {
                    val atlas = sprite.getConstantState()
                    atlas.tick(atlas.startedAt + 40, changed)
                }
                assertEquals(0, host.changes)
                assertEquals(sprites, changed)
                changed.forEach { it.publishFrame(1) }
                assertEquals(1, host.changes)
                second.publishFrame(2)
                assertEquals(2, host.changes)
                first.invalidateSelf()
                assertEquals(3, host.changes)
                layer.begin()
                layer.add(second, 0, 0)
                layer.finish(root.beginRecording(), 20, 20)
                root.endRecording()
                assertFalse(layer.update(first, row))
                assertTrue(layer.update(second, row))
                first.stop()
                assertEquals(Long.MAX_VALUE, first.getConstantState().deadline)
                assertTrue(second.getConstantState().deadline != Long.MAX_VALUE)
            } finally {
                sprites.forEach { it.stop() }
            }
        }
    }

    @Test
    fun decoderRejectsMalformedAndOversizedData() = runBlocking {
        assertNull(NativeEmoteAtlas.decode(ByteArray(0)))
        assertNull(NativeEmoteAtlas.decode(gif.copyOf(20)))
        assertNull(NativeEmoteAtlas.decode(ByteArray(524289)))
        assertNull(NativeEmoteAtlas.decode(gif.clone().also { it[6] = 0xff.toByte() }))
    }

    @Test
    fun coilStillAnimatesRejectedSources() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        suspend fun request(bytes: ByteArray) = context.imageLoader.execute(
            ImageRequest.Builder(context).data(bytes).decoderFactory(NativeEmoteAtlas.factory).build()
        ).let { result ->
            require(result is SuccessResult) { result.toString() }
            result.image.asDrawable(context.resources)
        }
        val looping = request(gif)
        assertTrue(looping is Animatable)
        assertEquals(Build.VERSION.SDK_INT >= 31, looping is AtlasSprite)
        // The NETSCAPE repeat count is little-endian. Trailing padding takes
        // the second valid GIF past the encoded size limit before unpacking.
        val finite = gif.clone().also { it[35] = 2 }
        for (bytes in listOf(finite, gif.copyOf(512 * 1024 + 1))) {
            assertNull(NativeEmoteAtlas.decode(bytes))
            val fallback = request(bytes)
            assertTrue(fallback is Animatable)
            assertFalse(fallback is AtlasSprite)
            assertEquals(1, fallback.intrinsicWidth)
        }
    }

    @Test
    fun gifRestoresPreviousCanvasBeforeDrawingPartialFrame() = runBlocking {
        assumeTrue(Build.VERSION.SDK_INT >= 31)
        // Three 1x1 updates on a transparent 3x1 canvas. The middle update uses disposal 3.
        checkFrames(
            "R0lGODlhAwABAIAAAP8AAAAA/yH/C05FVFNDQVBFMi4wAwEAAAAh+QQFBAABACwAAAAAAQABAAACAkQB" +
                "ACH5BA0GAAAALAEAAAABAAEAAAICTAEAIfkEBQgAAAAsAgAAAAEAAQAAAgJMAQA7",
            40 to listOf(Color.RED, Color.TRANSPARENT, Color.TRANSPARENT),
            60 to listOf(Color.RED, Color.BLUE, Color.TRANSPARENT),
            80 to listOf(Color.RED, Color.TRANSPARENT, Color.BLUE),
        )
    }

    @Test
    fun webpReplacesTransparentPixelsAtUnequalDeadlines() = runBlocking {
        assumeTrue(Build.VERSION.SDK_INT >= 31)
        checkFrames(
            "UklGRoYAAABXRUJQVlA4WAoAAAASAAAAAQAAAAAAQU5JTQYAAAAAAAAAAABBTk1GKAAAAAAAAAAAAAAAAAAAAEYA" +
                "AAJWUDhMDwAAAC8AAAAABxD9j/4HIqL/AQBBTk1GKgAAAAAAAAAAAAEAAAAAAIIAAAJWUDhMEQAAAC8BAAAQDxAx//MfjApE9D8AAA==",
            70 to listOf(Color.RED, Color.TRANSPARENT),
            130 to listOf(Color.TRANSPARENT, Color.BLUE),
        )
    }

    private suspend fun checkFrames(encoded: String, vararg frames: Pair<Int, List<Int>>) {
        val sprite = requireNotNull(NativeEmoteAtlas.decode(Base64.decode(encoded, Base64.DEFAULT)))
        val atlas = sprite.getConstantState()
        val bitmap = Bitmap.createBitmap(sprite.intrinsicWidth, 1, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        sprite.setBounds(0, 0, bitmap.width, 1)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            sprite.start()
            try {
                var now = atlas.startedAt
                repeat(2) {
                    for ((duration, expected) in frames) {
                        assertEquals(now + duration, atlas.tick(now))
                        bitmap.eraseColor(Color.TRANSPARENT)
                        sprite.draw(canvas)
                        assertEquals(expected, List(bitmap.width) { x -> bitmap.getPixel(x, 0) })
                        now += duration
                    }
                }
            } finally {
                sprite.stop()
            }
        }
    }

    @Test
    fun sharedFramesRespectSourceDelaysAndIndependentVisibility() = runBlocking {
        assumeTrue(Build.VERSION.SDK_INT >= 31)
        val a = requireNotNull(NativeEmoteAtlas.decode(gif))
        val atlas = a.getConstantState()
        val b = atlas.newDrawable()
        assertTrue(a !== b)
        assertTrue(a.constantState === b.constantState)
        val output = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        a.setBounds(0, 0, 1, 1)
        b.setBounds(0, 0, 1, 1)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            a.start()
            b.start()
            val epoch = atlas.startedAt
            a.draw(canvas)
            assertEquals(Color.RED, output.getPixel(0, 0))
            assertEquals(epoch + 40, atlas.tick(epoch + 39))
            assertEquals(epoch + 160, atlas.tick(epoch + 40))
            b.draw(canvas)
            assertEquals(Color.BLUE, output.getPixel(0, 0))
            a.stop()
            assertFalse(a.isRunning)
            assertTrue(b.isRunning)
            a.draw(canvas)
            assertEquals(Color.RED, output.getPixel(0, 0))
            assertEquals(epoch + 360, atlas.tick(epoch + 321))
            b.draw(canvas)
            assertEquals(Color.RED, output.getPixel(0, 0))
            b.stop()
            assertEquals(Long.MAX_VALUE, atlas.tick(epoch + 400))
        }
    }
}
