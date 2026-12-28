package com.github.andreyasadchy.xtra.ui.player

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.metadata.MetadataOutput
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import com.github.andreyasadchy.xtra.BuildConfig
import com.github.andreyasadchy.xtra.util.prefs
import com.github.andreyasadchy.xtra.ui.player.captions.CaptionPresentationDelayAudioProcessor
import java.nio.ByteBuffer

@UnstableApi
open class PlaybackRenderersFactory(
    context: Context,
    private val videoMayBeAbsent: () -> Boolean = { false },
    private val onAudioDelayChanged: (Boolean) -> Unit = {},
) : DefaultRenderersFactory(context) {

    private val preferences = context.applicationContext.prefs()
    private lateinit var delay: PlaybackDelay

    // Keep the replacement Goldfish renderer in sync with the regular renderer in A/B tests.
    internal var videoDeadlines = VideoDeadlinePolicy.DEFAULT
        @OptIn(ExperimentalApi::class)
        set(value) {
            field = value
            setEnableMediaCodecVideoRendererDurationToProgressUs(value != VideoDeadlinePolicy.DEFAULT)
        }

    @androidx.annotation.VisibleForTesting
    internal var videoEarlySchedulingThresholdUs = MediaCodecVideoRenderer.DEFAULT_EARLY_SCHEDULING_THRESHOLD_US
        @OptIn(ExperimentalApi::class)
        set(value) {
            field = value
            setVideoRendererEarlySchedulingThresholdUs(value)
        }

    @androidx.annotation.VisibleForTesting
    internal var traceVideoPacing = BuildConfig.PERF_DIAGNOSTICS && Log.isLoggable("PlaybackPerf", Log.VERBOSE)

    // createRenderers is synchronized. Only the stock video builder should see this override.
    private var videoCodecFactory: MediaCodecAdapter.Factory? = null

    override fun getCodecAdapterFactory(): MediaCodecAdapter.Factory {
        if (BuildConfig.PERF_DIAGNOSTICS) videoCodecFactory?.let { return it }
        return super.getCodecAdapterFactory()
    }

    internal fun enableNativePlayback() {
        if (BuildConfig.DEBUG && Log.isLoggable("XtraVideoDeadlines", Log.VERBOSE)) {
            videoDeadlines = VideoDeadlinePolicy.BOUNDED
        }
        // Keep platform codec quirks and format checks. Prefer hardware without
        // removing software candidates when a device rejects initialization.
        setMediaCodecSelector { mime, secure, tunneling ->
            val candidates = MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling)
            if (mime == MimeTypes.VIDEO_H264 && !secure && !tunneling) {
                candidates.sortedByDescending { it.hardwareAccelerated }
            } else candidates
        }
        setEnableDecoderFallback(true)
    }

    // A preload factory can serve several players. Each renderer pair needs its own route.
    @Synchronized
    override fun createRenderers(
        eventHandler: Handler,
        videoRendererEventListener: VideoRendererEventListener,
        audioRendererEventListener: AudioRendererEventListener,
        textRendererOutput: TextOutput,
        metadataRendererOutput: MetadataOutput,
    ): Array<Renderer> {
        delay = PlaybackDelay(preferences)
        return super.createRenderers(
            eventHandler, videoRendererEventListener, audioRendererEventListener, textRendererOutput, metadataRendererOutput,
        )
    }

    internal open fun audioSinkBuilder(context: Context) = DefaultAudioSink.Builder(context)
    internal open fun audioProcessors(sync: AudioProcessor) = arrayOf(sync)

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioOutputPlaybackParams: Boolean,
    ): AudioSink {
        val playbackDelay = delay
        val audioDelay = AudioDelayProcessor(playbackDelay::audioFrames)
        val processors = audioProcessors(audioDelay)
        val captions = processors.firstOrNull { it is CaptionPresentationDelayAudioProcessor } as? CaptionPresentationDelayAudioProcessor
        val sink = audioSinkBuilder(context)
            .setAudioTrackProvider(delay.trackProvider)
            .setEnableFloatOutput(false)
            .setEnableAudioOutputPlaybackParameters(false)
            .setAudioProcessors(processors)
            .build()
        return object : ForwardingAudioSink(sink) {
            override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
                val enabled = playbackDelay.audioEnabled()
                val captionsChanged = captions?.updateEnabled() == true
                val delayChanged = enabled != audioDelay.enabled
                if (delayChanged) {
                    audioDelay.enabled = enabled
                    onAudioDelayChanged(enabled)
                }
                if (delayChanged || captionsChanged) {
                    // Reapply the current parameters so Media3 drains the old chain and
                    // rebuilds its active processor list at the next buffer boundary.
                    setPlaybackParameters(getPlaybackParameters())
                }
                return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
            }

            override fun reset() {
                super.reset()
                if (audioDelay.enabled) {
                    audioDelay.enabled = false
                    onAudioDelayChanged(false)
                }
            }

            override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
                super.setPlaybackParameters(playbackParameters)
                audioDelay.speed = getPlaybackParameters().speed
            }
        }
    }

    @OptIn(ExperimentalApi::class)
    override fun buildVideoRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long,
        out: ArrayList<Renderer>,
    ) {
        val playbackDelay = delay
        val firstRenderer = out.size
        val timing = if (BuildConfig.PERF_DIAGNOSTICS && traceVideoPacing) VideoCodecTiming() else null
        val timedFactory = timing?.wrap(codecAdapterFactory)
        if (BuildConfig.PERF_DIAGNOSTICS) videoCodecFactory = timedFactory
        try {
            super.buildVideoRenderers(
                context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback,
                eventHandler, eventListener, allowedVideoJoiningTimeMs, out,
            )
        } finally {
            if (BuildConfig.PERF_DIAGNOSTICS) videoCodecFactory = null
        }
        if (Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish") {
            // Keep extension renderers and their ordering from the default factory.
            val videoRendererIndex = (firstRenderer until out.size).firstOrNull {
                out[it].javaClass == MediaCodecVideoRenderer::class.java
            } ?: return
            out[videoRendererIndex] = GoldfishVideoRenderer(
                MediaCodecVideoRenderer.Builder(context)
                    .setCodecAdapterFactory(timedFactory ?: codecAdapterFactory)
                    .setEnableDurationToProgressUs(videoDeadlines != VideoDeadlinePolicy.DEFAULT)
                    .setEarlySchedulingThresholdUs(videoEarlySchedulingThresholdUs)
                    .setMediaCodecSelector(mediaCodecSelector)
                    .setEnableDecoderFallback(enableDecoderFallback)
                    .setAllowedJoiningTimeMs(allowedVideoJoiningTimeMs)
                    .setEventHandler(eventHandler)
                    .setEventListener(eventListener)
                    .setMaxDroppedFramesToNotify(MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY),
            )
        }
        for (index in firstRenderer until out.size) {
            // Observe the corrected media position, inside the delay wrapper.
            if (BuildConfig.PERF_DIAGNOSTICS && traceVideoPacing) {
                val renderer = out[index]
                out[index] = VideoPacingRenderer(renderer, eventHandler, timing.takeIf { renderer is MediaCodecVideoRenderer })
            }
            val policy = videoDeadlines
            out[index] = object : ForwardingRenderer(out[index]) {
                private var speed = 1f
                private var offsetUs = 0L

                override fun setPlaybackSpeed(currentPlaybackSpeed: Float, targetPlaybackSpeed: Float) {
                    super.setPlaybackSpeed(currentPlaybackSpeed, targetPlaybackSpeed)
                    speed = currentPlaybackSpeed
                }

                override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
                    offsetUs = playbackDelay.videoUs(elapsedRealtimeUs, speed)
                    super.render(positionUs - offsetUs, elapsedRealtimeUs)
                }

                override fun getDurationToProgressUs(positionUs: Long, elapsedRealtimeUs: Long): Long {
                    val requested = super.getDurationToProgressUs(positionUs - offsetUs, elapsedRealtimeUs)
                    if (policy != VideoDeadlinePolicy.BOUNDED) return requested
                    return policy.intervalUs(requested, state == Renderer.STATE_STARTED)
                }

                override fun isReady(): Boolean = super.isReady() || videoMayBeAbsent()
            }
        }
    }

    private class VideoPacingRenderer(
        renderer: Renderer,
        eventHandler: Handler,
        private val timing: VideoCodecTiming?,
    ) : ForwardingRenderer(renderer) {
        private val id = System.identityHashCode(renderer)
        private val pacing = VideoPacing { window ->
            val codec = timing?.drain()
            eventHandler.post { Log.i("PlaybackPerf", "pacing renderer=$id $window${codec.orEmpty()}") }
        }

        override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
            if (state != Renderer.STATE_STARTED) return super.render(positionUs, elapsedRealtimeUs)
            timing?.beginRender()
            val startUs = SystemClock.elapsedRealtimeNanos() / 1000
            super.render(positionUs, elapsedRealtimeUs)
            val endUs = SystemClock.elapsedRealtimeNanos() / 1000
            timing?.endRender(endUs - startUs)
            pacing.record(startUs, endUs, positionUs, readingPositionUs)
        }

        override fun stop() {
            super.stop()
            pacing.finish()
        }
    }

    private class GoldfishVideoRenderer(builder: MediaCodecVideoRenderer.Builder) : MediaCodecVideoRenderer(builder) {
        override fun canReuseCodec(
            codecInfo: MediaCodecInfo,
            oldFormat: Format,
            newFormat: Format,
            isAdaptiveFormatChange: Boolean,
        ): DecoderReuseEvaluation {
            val evaluation = super.canReuseCodec(codecInfo, oldFormat, newFormat, isAdaptiveFormatChange)
            if (codecInfo.name == "c2.goldfish.h264.decoder" &&
                (oldFormat.width != newFormat.width || oldFormat.height != newFormat.height)
            ) {
                // Goldfish retains the previous output buffer dimensions when reused
                // across resolutions, rendering a smaller frame over stale pixels.
                // Keep adaptive track support, but recreate this decoder at the switch.
                return DecoderReuseEvaluation(
                    codecInfo.name, oldFormat, newFormat,
                    DecoderReuseEvaluation.REUSE_RESULT_NO,
                    evaluation.discardReasons or DecoderReuseEvaluation.DISCARD_REASON_WORKAROUND,
                )
            }
            return evaluation
        }
    }
}
