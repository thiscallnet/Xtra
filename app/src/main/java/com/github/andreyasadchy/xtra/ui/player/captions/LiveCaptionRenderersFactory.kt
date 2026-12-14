package com.github.andreyasadchy.xtra.ui.player.captions

import android.content.Context
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import com.github.andreyasadchy.xtra.ui.player.PlaybackRenderersFactory
import androidx.media3.exoplayer.audio.AudioCapabilities
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor

@UnstableApi
class LiveCaptionRenderersFactory(
    context: Context,
    private val audioBufferSink: TeeAudioProcessor.AudioBufferSink,
    private val presentationDelayMs: () -> Int,
    private val captureAudio: () -> Boolean,
    videoMayBeAbsent: () -> Boolean = { false },
    onAudioDelayChanged: (Boolean) -> Unit = {},
) : PlaybackRenderersFactory(context, videoMayBeAbsent, onAudioDelayChanged) {

    // Captions require PCM. The context builder derives capabilities from the device
    // and ignores setAudioCapabilities. Capture before applying the user sync offset.
    override fun audioSinkBuilder(context: Context) = DefaultAudioSink.Builder()
        .setAudioCapabilities(AudioCapabilities.DEFAULT_AUDIO_CAPABILITIES)

    override fun audioProcessors(sync: AudioProcessor) = arrayOf(
        CaptionPresentationDelayAudioProcessor(audioBufferSink, presentationDelayMs, captureAudio),
        sync,
    )
}
