package com.github.andreyasadchy.xtra.ui.chat.v2.assets

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.util.LruCache
import android.view.Choreographer
import androidx.annotation.Keep
import coil3.DrawableImage
import coil3.asImage
import coil3.decode.DecodeResult
import coil3.decode.Decoder
import com.github.andreyasadchy.xtra.BuildConfig
import java.lang.ref.WeakReference
import java.security.MessageDigest
import java.util.PriorityQueue
import java.util.WeakHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.ByteString
import okio.ByteString.Companion.encodeUtf8
import okio.ByteString.Companion.toByteString

/** The normal Coil request remains responsible for fetch, cancellation, disk cache and fallback. */
@Keep
internal object NativeEmoteAtlas {
    private const val MAX_ENCODED = 512 * 1024
    private const val MAX_RESIDENT = 16 * 1024 * 1024
    private val worker = Dispatchers.Default.limitedParallelism(1)
    private val resident = ArrayList<WeakReference<Bitmap>>()
    // A row can lose its final observer and immediately bind the same animation again.
    // Index decoded pixels without keeping them alive or sharing mutable playback state.
    // Access to the digest and index stays on the serialized decoder worker.
    private class Sheet(bitmap: Bitmap, val meta: IntArray) : WeakReference<Bitmap>(bitmap)
    private val sheets = LruCache<ByteString, Sheet>(128)
    private val digest by lazy { MessageDigest.getInstance("SHA-256") }
    private val available by lazy {
        Build.VERSION.SDK_INT >= 31 && try {
            System.loadLibrary("xtra_atlas")
            true
        } catch (_: LinkageError) {
            false
        }
    }

    private external fun unpack(encoded: ByteArray, bitmap: Bitmap?): IntArray?

    private val gif = "GIF8".encodeUtf8()
    private val webp = "WEBPVP8X".encodeUtf8()
    val factory = Decoder.Factory { result, _, _ ->
        val source = result.source.source()
        if (!source.rangeEquals(0, gif) && !(source.rangeEquals(8, webp) &&
                source.request(21) && (source.buffer[20L].toInt() and 2) != 0)
        ) return@Factory null
        Decoder {
            val peek = source.peek()
            if (peek.request(MAX_ENCODED + 1L)) return@Decoder null
            val sprite = decode(peek.readByteArray()) ?: return@Decoder null
            DecodeResult(sprite.asImage(shareable = false), isSampled = false)
        }
    }

    internal suspend fun decode(bytes: ByteArray): AtlasSprite? = withContext(worker) {
        if (!available || bytes.size > MAX_ENCODED) return@withContext null
        try {
            val key = digest.digest(bytes).toByteString()
            val cached = sheets.get(key)
            val sheet = cached?.get()
            if (sheet != null && !sheet.isRecycled) {
                if (BuildConfig.PERF_DIAGNOSTICS) Log.d("XtraAtlas", "Reused decoded sheet")
                return@withContext FrameAtlas(sheet, cached.meta).newDrawable()
            }
            val meta = unpack(bytes, null) ?: return@withContext null
            val columns = meta[2]
            val rows = (meta.size - 3 + columns - 1) / columns
            val width = columns * (meta[0] + 2)
            val height = rows * (meta[1] + 2)
            // Detached rows and display lists may still own textures after cache eviction.
            resident.removeAll { it.get() == null }
            val used = resident.sumOf { it.get()?.allocationByteCount ?: 0 }
            if (used + width * height * 4 > MAX_RESIDENT) return@withContext null
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            if (!meta.contentEquals(unpack(bytes, bitmap))) {
                bitmap.recycle()
                return@withContext null
            }
            resident += WeakReference(bitmap)
            sheets.put(key, Sheet(bitmap, meta))
            bitmap.prepareToDraw()
            if (BuildConfig.PERF_DIAGNOSTICS) {
                Log.d("XtraAtlas", "frames=${meta.size - 3} bytes=${bitmap.allocationByteCount}")
            }
            FrameAtlas(bitmap, meta).newDrawable()
        } catch (_: LinkageError) {
            null
        }
    }
}

/** All occurrences in a chat share pixel storage, phase and one clock entry. */
internal class FrameAtlas(val sheet: Bitmap, meta: IntArray) : Drawable.ConstantState() {
    val width = meta[0]
    val height = meta[1]
    private val columns = meta[2]
    private val ends = LongArray(meta.size - 3)
    private var frame = 0
    internal var deadline = Long.MAX_VALUE
    internal var startedAt = 0L
        private set
    val source = Rect(1, 1, 1 + width, 1 + height)
    private val subscribers = WeakHashMap<AtlasSprite, Unit>()

    init {
        var time = 0L
        for (i in ends.indices) {
            time += meta[3 + i]
            ends[i] = time
        }
    }

    override fun newDrawable() = AtlasSprite(this)
    override fun getChangingConfigurations() = 0

    fun subscribe(sprite: AtlasSprite) {
        if (subscribers.isEmpty()) {
            startedAt = SystemClock.uptimeMillis()
            select(0)
            AtlasClock.schedule(this, startedAt + ends[0])
        }
        subscribers[sprite] = Unit
    }

    fun unsubscribe(sprite: AtlasSprite) {
        subscribers.remove(sprite)
        if (subscribers.isEmpty()) AtlasClock.remove(this)
    }

    private fun select(index: Int) {
        frame = index
        source.offsetTo(1 + index % columns * (width + 2), 1 + index / columns * (height + 2))
    }

    fun tick(now: Long, changed: MutableList<AtlasSprite>? = null): Long {
        if (subscribers.isEmpty()) return Long.MAX_VALUE
        val phase = (now - startedAt).coerceAtLeast(0) % ends.last()
        val next = ends.indexOfFirst { it > phase }
        if (frame != next) {
            select(next)
            for (sprite in subscribers.keys) {
                if (changed == null) sprite.invalidateSelf() else changed.add(sprite)
            }
        }
        return now + ends[next] - phase
    }
}

/** One main-thread callback for the next due sprite, even across many rows.
 * Absolute deadlines avoid slowing animations when the display misses a vsync.
 */
private object AtlasClock : Choreographer.FrameCallback {
    private val choreographer = Choreographer.getInstance()
    // One entry per active sheet. Only inspect the sheets due this vsync.
    private val deadlines = PriorityQueue<FrameAtlas>(compareBy { it.deadline })
    private var pending = Long.MAX_VALUE
    private val changed = ArrayList<AtlasSprite>()
    private var batch = 0L

    fun schedule(atlas: FrameAtlas, due: Long) {
        if (atlas.deadline != Long.MAX_VALUE) deadlines.remove(atlas)
        atlas.deadline = due
        deadlines.add(atlas)
        if (due < pending) post(due)
    }

    fun remove(atlas: FrameAtlas) {
        if (!deadlines.remove(atlas)) return
        atlas.deadline = Long.MAX_VALUE
        val next = deadlines.peek()?.deadline ?: Long.MAX_VALUE
        if (pending != next) post(next)
    }

    private fun post(due: Long) {
        if (pending != Long.MAX_VALUE) choreographer.removeFrameCallback(this)
        pending = due
        if (due != Long.MAX_VALUE) {
            choreographer.postFrameCallbackDelayed(this, (due - SystemClock.uptimeMillis() - 8L).coerceAtLeast(0L))
        }
    }

    override fun doFrame(frameTimeNanos: Long) {
        pending = Long.MAX_VALUE
        val now = SystemClock.uptimeMillis()
        while (true) {
            val atlas = deadlines.peek() ?: break
            if (atlas.deadline > now) break
            deadlines.poll()
            atlas.deadline = atlas.tick(now, changed)
            if (atlas.deadline != Long.MAX_VALUE) deadlines.add(atlas)
        }
        post(deadlines.peek()?.deadline ?: Long.MAX_VALUE)
        // Select every due source rectangle before any row records its display list.
        // Drawable callbacks may also stop animations and mutate the deadline map.
        if (changed.isEmpty()) return
        batch++
        try {
            for (i in changed.indices) changed[i].publishFrame(batch)
        } finally {
            changed.clear()
        }
    }
}

internal class AtlasSprite(private val atlas: FrameAtlas) : Drawable(), Animatable, DrawableImage.SizeProvider {
    var layerOnly = true
    var publishingBatch = 0L
        private set

    fun publishFrame(batch: Long) {
        if (!running) return
        publishingBatch = batch
        try {
            invalidateSelf()
        } finally {
            publishingBatch = 0L
        }
    }

    private var running = false
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    override val size get() = atlas.sheet.allocationByteCount.toLong()
    override fun getConstantState() = atlas
    override fun getIntrinsicWidth() = atlas.width
    override fun getIntrinsicHeight() = atlas.height
    private val firstFrame = Rect(1, 1, atlas.width + 1, atlas.height + 1)
    internal val frameRect get() = if (running) atlas.source else firstFrame
    private var texture: BitmapShader? = null

    internal fun drawBatch(canvas: Canvas, vertices: FloatArray, uv: FloatArray, size: Int) {
        paint.shader = texture ?: BitmapShader(atlas.sheet, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            .also { texture = it }
        try {
            canvas.drawVertices(Canvas.VertexMode.TRIANGLES, size, vertices, 0, uv, 0, null, 0, null, 0, 0, paint)
        } finally {
            paint.shader = null
        }
    }
    override fun draw(canvas: Canvas) = drawAt(canvas, bounds)
    fun drawAt(canvas: Canvas, destination: Rect) =
        canvas.drawBitmap(atlas.sheet, frameRect, destination, paint)
    internal var paintRevision = 0L
        private set
    override fun setAlpha(alpha: Int) {
        if (paint.alpha == alpha) return
        paint.alpha = alpha
        paintRevision++
    }
    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        paintRevision++
    }
    @Deprecated("Drawable opacity")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
    override fun isRunning() = running

    override fun start() {
        if (running) return
        running = true
        atlas.subscribe(this)
    }

    override fun stop() {
        if (!running) return
        running = false
        atlas.unsubscribe(this)
    }
}
