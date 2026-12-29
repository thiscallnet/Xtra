package com.github.andreyasadchy.xtra.ui.player

import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.PixelCopy
import android.view.SurfaceView
import androidx.annotation.OptIn
import androidx.media3.common.C as Media3C
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.hls.HlsManifest
import com.github.andreyasadchy.xtra.BuildConfig
import com.github.andreyasadchy.xtra.ui.common.diagnosticToken

@OptIn(UnstableApi::class)
internal class PlaybackFrameDiagnostics {
    private val surfacePixelSampledItemTokens = mutableSetOf<String>()

    fun logPlaybackTimeline(event: String, controller: Player, reason: Int = -1) {
        if (!BuildConfig.DEBUG) return
        val timeline = controller.currentTimeline
        val window = if (timeline.isEmpty) null else timeline.getWindow(0, Timeline.Window())
        val manifest = window?.manifest
        val hlsManifest = manifest as? HlsManifest
        Log.d(
            "PlaybackLifecycle",
            "event=$event reason=$reason itemToken=${diagnosticToken(controller.currentMediaItem?.mediaId)} " +
                "timelineEmpty=${timeline.isEmpty} timelineWindows=${timeline.windowCount} " +
                "currentItemLive=${controller.isCurrentMediaItemLive} " +
                "currentItemDynamic=${controller.isCurrentMediaItemDynamic} " +
                "currentItemSeekable=${controller.isCurrentMediaItemSeekable} " +
                "windowPlaceholder=${window?.isPlaceholder} manifest=${manifest?.javaClass?.simpleName ?: "none"} " +
                "hlsEndTag=${hlsManifest?.mediaPlaylist?.hasEndTag ?: "n/a"} " +
                "windowLive=${window?.isLive} windowDynamic=${window?.isDynamic} " +
                "windowSeekable=${window?.isSeekable} windowDurationMs=${window?.durationMs} " +
                "windowDefaultPositionMs=${window?.defaultPositionMs ?: Media3C.TIME_UNSET} " +
                "liveTargetMs=${window?.liveConfiguration?.targetOffsetMs ?: Media3C.TIME_UNSET} " +
                "playWhenReady=${controller.playWhenReady} state=${controller.playbackState}",
        )
    }

    fun sampleRenderedSurfaceFrame(controller: Player, surfaceView: SurfaceView) {
        if (!BuildConfig.DEBUG || Build.VERSION.SDK_INT < Build.VERSION_CODES.N ||
            !surfaceView.isAttachedToWindow || surfaceView.width <= 0 || surfaceView.height <= 0
        ) {
            return
        }
        val itemToken = diagnosticToken(controller.currentMediaItem?.mediaId)
        if (itemToken in surfacePixelSampledItemTokens) return

        val surface = surfaceView.holder.surface
        if (!surface.isValid) {
            Log.d("PlaybackLifecycle", "event=surface_pixel_sample itemToken=$itemToken result=surface_invalid")
            return
        }
        surfacePixelSampledItemTokens += itemToken

        val bitmap = Bitmap.createBitmap(32, 18, Bitmap.Config.ARGB_8888)
        try {
            PixelCopy.request(surfaceView, bitmap, { result ->
                if (result == PixelCopy.SUCCESS) {
                    var lumaSum = 0L
                    var nonBlackPixels = 0
                    for (y in 0 until bitmap.height) {
                        for (x in 0 until bitmap.width) {
                            val pixel = bitmap.getPixel(x, y)
                            val luma = (android.graphics.Color.red(pixel) * 2126 +
                                android.graphics.Color.green(pixel) * 7152 +
                                android.graphics.Color.blue(pixel) * 722) / 10_000
                            lumaSum += luma
                            if (luma > 8) nonBlackPixels++
                        }
                    }
                    Log.d(
                        "PlaybackLifecycle",
                        "event=surface_pixel_sample itemToken=$itemToken result=$result " +
                            "sourceWidth=${surfaceView.width} sourceHeight=${surfaceView.height} " +
                            "sampleWidth=${bitmap.width} sampleHeight=${bitmap.height} " +
                            "nonBlackPixels=$nonBlackPixels " +
                            "averageLuma=${lumaSum / (bitmap.width * bitmap.height)}",
                    )
                } else {
                    Log.d("PlaybackLifecycle", "event=surface_pixel_sample itemToken=$itemToken result=$result")
                }
                bitmap.recycle()
            }, Handler(Looper.getMainLooper()))
        } catch (_: RuntimeException) {
            bitmap.recycle()
            Log.d("PlaybackLifecycle", "event=surface_pixel_sample itemToken=$itemToken result=request_failed")
        }
    }
}
