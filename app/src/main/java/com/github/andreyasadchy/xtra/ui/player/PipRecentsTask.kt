package com.github.andreyasadchy.xtra.ui.player

import android.app.Activity
import android.app.ActivityManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.io.File
import java.io.FileOutputStream
import java.util.IdentityHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** Adds a selectable, real-screen preview task alongside the PiP-owned player task. */
internal object PipRecentsTask {
    internal const val EXTRA_PREVIEW_PATH = "pip_recents_preview_path"
    internal const val EXTRA_SEND_TASK_TO_BACK_AFTER_DRAW = "pip_recents_send_task_to_back_after_draw"
    private const val TAG = "PipRecentsTask"
    private const val PREPARE_DELAY_MS = 200L
    private const val PREVIEW_WAIT_INTERVAL_MS = 50L
    private const val PREVIEW_WAIT_TIMEOUT_MS = 3_000L
    private const val PREVIEW_FILE_NAME = "pip-recents-preview.jpg"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val encoder = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "pip-recents-preview").apply { isDaemon = true }
    }
    private val captureGeneration = AtomicInteger()

    @Volatile
    private var previewReady = false
    private var prepared = false
    private var shouldPrepare = false
    private var prepareAfterPiPEntered: Runnable? = null
    private var retryPrepare: Runnable? = null
    private var removeIfPiPWasNotEntered: Runnable? = null
    private var previewWaitStartedAt = 0L

    /** Captures the screen before PiP resizes it, then fills in video from its separate surface. */
    fun capturePreview(
        activity: Activity,
        source: View,
        videoSurface: SurfaceView? = null,
        overlayViews: List<View> = emptyList(),
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || source.width <= 0 || source.height <= 0) return false

        val generation = captureGeneration.incrementAndGet()
        previewReady = false
        val insets = ViewCompat.getRootWindowInsets(source)?.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
        )
        val cropLeft = (insets?.left ?: 0).coerceIn(0, source.width - 1)
        val cropTop = (insets?.top ?: 0).coerceIn(0, source.height - 1)
        val cropRight = (source.width - (insets?.right ?: 0)).coerceIn(cropLeft + 1, source.width)
        val cropBottom = (source.height - (insets?.bottom ?: 0)).coerceIn(cropTop + 1, source.height)
        val bitmap = captureView(source, cropLeft, cropTop, cropRight, cropBottom)
        if (bitmap == null) {
            Log.w(TAG, "Could not capture the Xtra screen for Recents")
            finishPreviewCapture(activity, generation, false)
            return false
        }
        val surface = videoSurface?.takeIf {
            it.isAttachedToWindow && it.visibility == View.VISIBLE &&
                it.width > 0 && it.height > 0 && it.holder.surface.isValid
        }
        if (surface == null) {
            savePreview(activity, bitmap, generation)
            return true
        }

        val overlayBitmap = runCatching {
            Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
        }.getOrElse { error ->
            Log.w(TAG, "Could not allocate the player overlay preview", error)
            savePreview(activity, bitmap, generation)
            return true
        }
        val surfaceFrame = runCatching {
            Bitmap.createBitmap(surface.width, surface.height, Bitmap.Config.ARGB_8888)
        }.getOrElse { error ->
            overlayBitmap.recycle()
            Log.w(TAG, "Could not allocate the player surface preview", error)
            savePreview(activity, bitmap, generation)
            return true
        }
        val sourceLocation = IntArray(2)
        val surfaceLocation = IntArray(2)
        source.getLocationInWindow(sourceLocation)
        surface.getLocationInWindow(surfaceLocation)
        val surfaceLeft = surfaceLocation[0] - sourceLocation[0] - cropLeft
        val surfaceTop = surfaceLocation[1] - sourceLocation[1] - cropTop
        captureOverlayViews(
            overlayBitmap,
            surface,
            overlayViews,
            sourceLocation,
            surfaceLocation,
            cropLeft,
            cropTop,
        )
        try {
            PixelCopy.request(surface, surfaceFrame, { result ->
                if (result == PixelCopy.SUCCESS) {
                    savePreview(activity, bitmap, generation, surfaceFrame, overlayBitmap, surfaceLeft, surfaceTop)
                } else {
                    surfaceFrame.recycle()
                    overlayBitmap.recycle()
                    Log.w(TAG, "Video surface pixel copy failed for Recents preview: result=$result")
                    savePreview(activity, bitmap, generation)
                }
            }, mainHandler)
        } catch (error: RuntimeException) {
            surfaceFrame.recycle()
            overlayBitmap.recycle()
            Log.w(TAG, "Could not request the video surface pixel copy for Recents preview", error)
            savePreview(activity, bitmap, generation)
        }
        return true
    }

    private fun captureView(
        source: View,
        cropLeft: Int,
        cropTop: Int,
        cropRight: Int,
        cropBottom: Int,
    ): Bitmap? = runCatching {
        val image = Bitmap.createBitmap(cropRight - cropLeft, cropBottom - cropTop, Bitmap.Config.ARGB_8888)
        try {
            SnapshotCanvas(image).use { canvas ->
                canvas.translate(-cropLeft.toFloat(), -cropTop.toFloat())
                source.draw(canvas)
            }
            image
        } catch (error: Throwable) {
            image.recycle()
            throw error
        }
    }.getOrElse { error ->
        Log.w(TAG, "Could not capture the Xtra screen for Recents", error)
        null
    }

    private fun captureOverlayViews(
        bitmap: Bitmap,
        surface: SurfaceView,
        overlays: List<View>,
        sourceLocation: IntArray,
        surfaceLocation: IntArray,
        cropLeft: Int,
        cropTop: Int,
    ) {
        val left = surfaceLocation[0] - sourceLocation[0] - cropLeft
        val top = surfaceLocation[1] - sourceLocation[1] - cropTop
        val right = left + surface.width
        val bottom = top + surface.height
        SnapshotCanvas(bitmap).use { canvas ->
            canvas.clipRect(left, top, right, bottom)
            overlays.forEach { overlay ->
                if (overlay.visibility != View.VISIBLE || overlay.alpha <= 0f ||
                    overlay.width <= 0 || overlay.height <= 0
                ) return@forEach
                val location = IntArray(2)
                overlay.getLocationInWindow(location)
                val overlayLeft = location[0] - sourceLocation[0] - cropLeft
                val overlayTop = location[1] - sourceLocation[1] - cropTop
                if (overlayLeft >= right || overlayTop >= bottom ||
                    overlayLeft + overlay.width <= left || overlayTop + overlay.height <= top
                ) return@forEach

                val saveCount = canvas.save()
                try {
                    canvas.translate(overlayLeft.toFloat(), overlayTop.toFloat())
                    if (overlay.alpha < 1f) {
                        val layerSaveCount = canvas.saveLayerAlpha(
                            0f,
                            0f,
                            overlay.width.toFloat(),
                            overlay.height.toFloat(),
                            (overlay.alpha * 255).toInt(),
                        )
                        try {
                            overlay.draw(canvas)
                        } finally {
                            canvas.restoreToCount(layerSaveCount)
                        }
                    } else {
                        overlay.draw(canvas)
                    }
                } catch (error: RuntimeException) {
                    Log.w(TAG, "Could not capture a ${overlay.javaClass.simpleName} overlay for Recents", error)
                } finally {
                    canvas.restoreToCount(saveCount)
                }
            }
        }
    }

    private fun savePreview(
        activity: Activity,
        bitmap: Bitmap,
        generation: Int,
        surfaceFrame: Bitmap? = null,
        overlayBitmap: Bitmap? = null,
        surfaceLeft: Int = 0,
        surfaceTop: Int = 0,
    ) {
        if (generation != captureGeneration.get()) {
            bitmap.recycle()
            surfaceFrame?.recycle()
            overlayBitmap?.recycle()
            return
        }
        val preview = File(activity.cacheDir, PREVIEW_FILE_NAME)
        val temporary = File(activity.cacheDir, "$PREVIEW_FILE_NAME.$generation.tmp")
        encoder.execute {
            val saved = runCatching {
                surfaceFrame?.let { frame ->
                    Canvas(bitmap).drawBitmap(frame, surfaceLeft.toFloat(), surfaceTop.toFloat(), null)
                    overlayBitmap?.let { Canvas(bitmap).drawBitmap(it, 0f, 0f, null) }
                }
                FileOutputStream(temporary).use { output ->
                    check(bitmap.compress(Bitmap.CompressFormat.JPEG, 92, output)) {
                        "Could not encode the Xtra screen preview"
                    }
                }
                check(temporary.renameTo(preview)) { "Could not finalize the Xtra screen preview" }
                true
            }.getOrElse { error ->
                Log.w(TAG, "Could not save the Xtra screen preview", error)
                temporary.delete()
                false
            }
            bitmap.recycle()
            surfaceFrame?.recycle()
            overlayBitmap?.recycle()
            finishPreviewCapture(activity, generation, saved)
        }
    }

    private fun finishPreviewCapture(activity: Activity, generation: Int, saved: Boolean) {
        mainHandler.post {
            if (generation == captureGeneration.get()) {
                previewReady = saved
                if (saved) Log.i(TAG, "Saved the Xtra screen preview for Recents")
                retryPrepare?.let(mainHandler::removeCallbacks)
                retryPrepare = null
                if (shouldPrepare) tryPrepare(activity)
            }
        }
    }

    fun onPictureInPictureModeChanged(activity: Activity, inPictureInPicture: Boolean) {
        if (inPictureInPicture) {
            shouldPrepare = true
            previewWaitStartedAt = android.os.SystemClock.uptimeMillis()
            if (!prepared && prepareAfterPiPEntered == null) {
                prepareAfterPiPEntered = Runnable {
                    prepareAfterPiPEntered = null
                    if (activity.isInPictureInPictureMode) tryPrepare(activity)
                }.also { mainHandler.postDelayed(it, PREPARE_DELAY_MS) }
            }
            removeIfPiPWasNotEntered?.let(mainHandler::removeCallbacks)
            removeIfPiPWasNotEntered = null
            Log.i(TAG, "Player entered PiP; preparing its Recents screen")
        } else {
            shouldPrepare = false
            prepareAfterPiPEntered?.let(mainHandler::removeCallbacks)
            prepareAfterPiPEntered = null
            retryPrepare?.let(mainHandler::removeCallbacks)
            retryPrepare = null
            if (prepared) removeTask(activity) else reset()
        }
    }

    fun onMainTaskStarted(activity: Activity) {
        if (!activity.isInPictureInPictureMode) removeTask(activity)
    }

    private fun tryPrepare(activity: Activity) {
        if (!shouldPrepare || prepared || !activity.isInPictureInPictureMode) return
        if (previewReady) {
            prepare(activity)
            return
        }
        val waitedMs = android.os.SystemClock.uptimeMillis() - previewWaitStartedAt
        if (waitedMs >= PREVIEW_WAIT_TIMEOUT_MS) {
            Log.w(TAG, "Skipping the Recents screen because its preview was not ready")
            reset()
            return
        }
        if (retryPrepare == null) {
            retryPrepare = Runnable {
                retryPrepare = null
                tryPrepare(activity)
            }.also { mainHandler.postDelayed(it, PREVIEW_WAIT_INTERVAL_MS) }
        }
    }

    private fun prepare(activity: Activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || prepared) return

        val intent = Intent(activity, PipTaskActivity::class.java).apply {
            action = ACTION_SHOW_RECENTS_PREVIEW
            data = RECENTS_PREVIEW_URI
            putExtra(EXTRA_PREVIEW_PATH, File(activity.cacheDir, PREVIEW_FILE_NAME).absolutePath)
            putExtra(EXTRA_SEND_TASK_TO_BACK_AFTER_DRAW, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        try {
            // Launch visibly once so Android can snapshot the real preview for Recents.
            // PipTaskActivity backgrounds its own task after the first frame is drawn.
            activity.startActivity(intent)
            prepared = true
            removeIfPiPWasNotEntered = Runnable {
                removeIfPiPWasNotEntered = null
                if (!activity.isInPictureInPictureMode) {
                    Log.w(TAG, "PiP did not start; removing the temporary Recents task")
                    removeTask(activity)
                }
            }.also { mainHandler.postDelayed(it, PREVIEW_WAIT_TIMEOUT_MS) }
            Log.i(TAG, "Prepared the Xtra screen in a separate Recents task")
        } catch (error: RuntimeException) {
            Log.w(TAG, "Could not prepare the Recents task", error)
            reset()
        }
    }

    private fun removeTask(activity: Activity) {
        val activityManager = activity.getSystemService(ActivityManager::class.java)
        val recentsTasks = activityManager.appTasks
            .filter { it.taskInfo?.baseIntent?.component?.className == PipTaskActivity::class.java.name }
        if (recentsTasks.isNotEmpty()) Log.i(TAG, "Removing ${recentsTasks.size} stale Recents task(s)")
        recentsTasks.forEach { task ->
            runCatching { task.finishAndRemoveTask() }
                .onFailure { error -> Log.w(TAG, "Could not remove the Recents task", error) }
        }
        reset()
    }

    private fun reset() {
        shouldPrepare = false
        prepared = false
        prepareAfterPiPEntered?.let(mainHandler::removeCallbacks)
        prepareAfterPiPEntered = null
        retryPrepare?.let(mainHandler::removeCallbacks)
        retryPrepare = null
        removeIfPiPWasNotEntered?.let(mainHandler::removeCallbacks)
        removeIfPiPWasNotEntered = null
    }

    /** Software snapshots cannot draw hardware-backed chat emotes directly. */
    private class SnapshotCanvas(bitmap: Bitmap) : Canvas(bitmap), AutoCloseable {
        private val convertedBitmaps = IdentityHashMap<Bitmap, Bitmap>()

        private fun softwareBitmap(bitmap: Bitmap): Bitmap =
            if (bitmap.config == Bitmap.Config.HARDWARE) {
                convertedBitmaps.getOrPut(bitmap) {
                    checkNotNull(bitmap.copy(Bitmap.Config.ARGB_8888, false)) {
                        "Could not convert a hardware image for the Recents preview"
                    }
                }
            } else {
                bitmap
            }

        override fun drawBitmap(bitmap: Bitmap, left: Float, top: Float, paint: Paint?) {
            super.drawBitmap(softwareBitmap(bitmap), left, top, paint)
        }

        override fun drawBitmap(bitmap: Bitmap, src: Rect?, dst: Rect, paint: Paint?) {
            super.drawBitmap(softwareBitmap(bitmap), src, dst, paint)
        }

        override fun drawBitmap(bitmap: Bitmap, src: Rect?, dst: RectF, paint: Paint?) {
            super.drawBitmap(softwareBitmap(bitmap), src, dst, paint)
        }

        override fun close() {
            convertedBitmaps.values.forEach(Bitmap::recycle)
            convertedBitmaps.clear()
        }
    }

    private const val ACTION_SHOW_RECENTS_PREVIEW = "com.github.andreyasadchy.xtra.action.SHOW_PIP_RECENTS_PREVIEW"
    private val RECENTS_PREVIEW_URI: Uri = Uri.parse("xtra://pip/recents-preview")
}
