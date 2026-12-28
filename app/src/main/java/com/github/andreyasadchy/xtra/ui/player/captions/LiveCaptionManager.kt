package com.github.andreyasadchy.xtra.ui.player.captions

import android.content.Context
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import com.github.andreyasadchy.xtra.BuildConfig
import com.github.andreyasadchy.xtra.ui.player.captions.engine.CaptionRecognitionEvent
import com.github.andreyasadchy.xtra.ui.player.captions.engine.LiveCaptionEngine
import com.github.andreyasadchy.xtra.ui.player.captions.engine.LiveCaptionEngineFactory
import com.github.andreyasadchy.xtra.ui.player.captions.engine.MOONSHINE_ENGINE_ID
import com.github.andreyasadchy.xtra.ui.player.captions.engine.SYSTEM_SPEECH_ENGINE_ID
import com.github.andreyasadchy.xtra.util.C as PreferenceKeys
import com.github.andreyasadchy.xtra.util.prefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

internal sealed interface AudioEvent {
    data class Pcm(
        val bytes: ByteArray,
        val sampleRateHz: Int,
        val channelCount: Int,
        val encoding: Int,
        val generation: Long,
    ) : AudioEvent

    data class Flush(
        val sampleRateHz: Int,
        val channelCount: Int,
        val encoding: Int,
        val generation: Long,
    ) : AudioEvent

    data class Reset(val generation: Long) : AudioEvent

    data class Reconfigure(val generation: Long) : AudioEvent

    data object Stop : AudioEvent
}

/** A deliberately non-blocking, bounded handoff between the audio sink and ASR. */
internal class CaptionAudioQueue(capacity: Int = 128) {
    private val queue = ArrayBlockingQueue<AudioEvent>(capacity)

    fun offer(event: AudioEvent): Boolean = queue.offer(event)

    fun take(): AudioEvent = queue.take()

    fun poll(timeoutMs: Long): AudioEvent? = queue.poll(timeoutMs, TimeUnit.MILLISECONDS)

    fun clear() = queue.clear()

    fun isFull(): Boolean = queue.remainingCapacity() == 0

    val size: Int get() = queue.size
}

private data class AudioFormatState(
    val sampleRateHz: Int,
    val channelCount: Int,
    val encoding: Int,
)

@OptIn(UnstableApi::class)
class LiveCaptionManager(
    private val context: Context,
    private val engineFactory: (Context) -> LiveCaptionEngine =
        LiveCaptionEngineFactory::create,
    private val modelManager: MoonshineModelManager? = null,
) {
    private var runtimeSettingsLoader: (() -> Unit)? = null

    internal constructor(
        context: Context,
        engineFactory: (Context) -> LiveCaptionEngine,
        modelManager: MoonshineModelManager?,
        runtimeSettingsLoader: () -> Unit,
    ) : this(context, engineFactory, modelManager) {
        this.runtimeSettingsLoader = runtimeSettingsLoader
    }

    private val enabled = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val audioGeneration = AtomicLong(0L)
    private val nextAudioSinkId = AtomicLong(1L)
    private val activeAudioSinkId = AtomicLong(NO_AUDIO_SINK)
    private val droppedAudioBuffers = AtomicInteger(0)
    private val pcmBuffersReceived = AtomicLong(0L)
    private val presentationDelayMs = AtomicInteger(0)
    private val captionTextOffsetMs = AtomicInteger(DEFAULT_CAPTION_TEXT_OFFSET_MS)
    private val captionSettingsGeneration = AtomicLong(0L)
    private val captionHoldMs = AtomicInteger(DEFAULT_CAPTION_HOLD_SECONDS * 1_000)
    private val systemEngineSelected = AtomicBoolean(false)
    private val audioQueue = CaptionAudioQueue()
    private val stateMutable = MutableStateFlow(LiveCaptionState())
    private val metricsMutable = MutableStateFlow(
        LiveCaptionMetrics(MOONSHINE_ENGINE_ID),
    )
    private val workerLock = Any()
    private val captionTextLock = Any()
    private val captionText = CaptionTextStateMachine()

    @Volatile
    private var audioFormat: AudioFormatState? = null

    @Volatile
    private var worker: Thread? = null

    val state: StateFlow<LiveCaptionState> = stateMutable.asStateFlow()
    val metrics: StateFlow<LiveCaptionMetrics> = metricsMutable.asStateFlow()

    /** Read from the audio render thread; this is deliberately only an atomic load. */
    fun presentationDelayMs(): Int {
        // Settings reloads and recognition failures can leave configured offsets behind.
        // Caption presentation delay has no purpose while recognition is disabled.
        if (!enabled.get()) return 0
        val baseDelayMs = presentationDelayMs.get()
        val textOffsetMs = captionTextOffsetMs.get()
        // Positive offsets are applied to caption events by the worker. A
        // negative offset is represented by holding playback back slightly,
        // which is the only safe way to make already-produced text appear
        // earlier relative to the audible content.
        return if (textOffsetMs < 0) {
            (baseDelayMs - textOffsetMs).coerceAtMost(MAX_CAPTION_PRESENTATION_DELAY_MS)
        } else {
            baseDelayMs
        }
    }

    fun reloadCaptionSettings() {
        if (closed.get()) return
        loadRuntimeSettings()
        captionSettingsGeneration.incrementAndGet()
    }

    /**
     * A renderer-owned sink. Only the sink claimed by the current playback
     * player may affect the shared caption worker. This prevents a renderer
     * from an old playback generation from flushing the active stream.
     */
    class AudioBufferSinkSession internal constructor(
        internal val id: Long,
        internal val sink: TeeAudioProcessor.AudioBufferSink,
    )

    private val defaultAudioBufferSinkSession = createAudioBufferSinkSessionInternal(alwaysActive = true)
    val audioBufferSink: TeeAudioProcessor.AudioBufferSink = defaultAudioBufferSinkSession.sink

    fun createAudioBufferSinkSession(): AudioBufferSinkSession =
        createAudioBufferSinkSessionInternal()

    fun activateAudioBufferSink(session: AudioBufferSinkSession) {
        if (!closed.get()) activeAudioSinkId.set(session.id)
    }

    /** Avoid allocating a PCM view when this renderer cannot feed recognition. */
    fun isAudioBufferSinkCapturing(session: AudioBufferSinkSession): Boolean =
        enabled.get() && !closed.get() && activeAudioSinkId.get() == session.id

    fun deactivateAudioBufferSink(session: AudioBufferSinkSession) {
        if (!activeAudioSinkId.compareAndSet(session.id, NO_AUDIO_SINK)) return
        audioGeneration.incrementAndGet()
        audioFormat = null
        audioQueue.clear()
        audioQueue.offer(AudioEvent.Stop)
    }

    private fun createAudioBufferSinkSessionInternal(
        alwaysActive: Boolean = false,
    ): AudioBufferSinkSession {
        val id = nextAudioSinkId.getAndIncrement()
        return AudioBufferSinkSession(
            id = id,
            sink = object : TeeAudioProcessor.AudioBufferSink {
                override fun flush(
                    sampleRateHz: Int,
                    channelCount: Int,
                    encoding: Int,
                ) {
                    if (BuildConfig.DEBUG) Log.d(TAG, "audio_sink_flush mime=PCM ${sampleRateHz}Hz ${channelCount}ch encoding=$encoding")
                    if (!alwaysActive && activeAudioSinkId.get() != id) return
                    val generation = audioGeneration.incrementAndGet()
                    audioFormat = AudioFormatState(sampleRateHz, channelCount, encoding)
                    audioQueue.clear()
                    if (enabled.get()) {
                        audioQueue.offer(
                            AudioEvent.Flush(sampleRateHz, channelCount, encoding, generation),
                        )
                    } else {
                        audioQueue.offer(AudioEvent.Stop)
                    }
                }

                override fun handleBuffer(buffer: ByteBuffer) {
                    if ((!alwaysActive && activeAudioSinkId.get() != id) || !enabled.get()) return

                    val format = audioFormat ?: return
                    if (format.encoding != C.ENCODING_PCM_16BIT &&
                        format.encoding != C.ENCODING_PCM_FLOAT
                    ) return

                    // Admission must happen before copying PCM. The queue is intentionally
                    // lossy under ASR overload, so a full queue has no use for another buffer.
                    if (audioQueue.isFull()) {
                        droppedAudioBuffers.incrementAndGet()
                        return
                    }

                    val event = AudioEvent.Pcm(
                        bytes = buffer.copyCaptionPcm(),
                        sampleRateHz = format.sampleRateHz,
                        channelCount = format.channelCount,
                        encoding = format.encoding,
                        generation = audioGeneration.get(),
                    )
                    val bufferNumber = pcmBuffersReceived.incrementAndGet()
                    if (BuildConfig.DEBUG && bufferNumber == 1L) Log.d(TAG, "pcm_buffer_received")

                    // Audio is not normally disposable. Drop only as a last resort during
                    // sustained overload, and never block the playback thread.
                    if (!audioQueue.offer(event)) {
                        droppedAudioBuffers.incrementAndGet()
                    }
                }
            },
        )
    }

    fun setEnabled(value: Boolean) {
        if (closed.get()) return

        if (!value) {
            enabled.set(false)
            presentationDelayMs.set(0)
            captionTextOffsetMs.set(DEFAULT_CAPTION_TEXT_OFFSET_MS)
            audioGeneration.incrementAndGet()
            audioQueue.clear()
            audioQueue.offer(AudioEvent.Stop)
            resetCaptionText()
            stateMutable.value = LiveCaptionState()
            return
        }

        loadRuntimeSettings()
        enabled.set(true)
        resetCaptionText()
        stateMutable.value = LiveCaptionState(
            enabled = true,
            status = LiveCaptionState.Status.STARTING,
        )
        startWorker()
    }

    fun reloadConfiguration() {
        if (closed.get()) return

        loadRuntimeSettings()
        val generation = audioGeneration.incrementAndGet()
        audioQueue.clear()
        resetCaptionText()
        if (enabled.get()) {
            stateMutable.value = LiveCaptionState(
                enabled = true,
                status = LiveCaptionState.Status.STARTING,
            )
            audioQueue.offer(AudioEvent.Reconfigure(generation))
            startWorker()
        } else {
            audioQueue.offer(AudioEvent.Stop)
            stateMutable.value = LiveCaptionState()
        }
    }

    fun clearVisibleCaption() {
        val lineShiftToken = resetCaptionText()
        if (enabled.get()) {
            stateMutable.value = stateMutable.value.copy(
                text = "",
                lineShiftToken = lineShiftToken,
            )
        }
    }

    /** Invalidates queued audio when the player view changes ownership. */
    fun resetForPlaybackTransition() {
        if (closed.get()) return
        val generation = audioGeneration.incrementAndGet()
        audioQueue.clear()
        val lineShiftToken = resetCaptionText()
        if (enabled.get()) {
            audioQueue.offer(AudioEvent.Reset(generation))
            stateMutable.value = stateMutable.value.copy(
                text = "",
                lineShiftToken = lineShiftToken,
            )
        } else if (worker != null) {
            // The clear above may have removed a pending stop while the worker was asleep.
            audioQueue.offer(AudioEvent.Stop)
        }
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        enabled.set(false)
        presentationDelayMs.set(0)
        captionTextOffsetMs.set(DEFAULT_CAPTION_TEXT_OFFSET_MS)
        audioQueue.clear()
        audioQueue.offer(AudioEvent.Stop)
        resetCaptionText()
        stateMutable.value = LiveCaptionState()
    }

    private fun startWorker() {
        synchronized(workerLock) {
            if (worker?.isAlive == true) return
            val thread = Thread(::runRecognitionLoop, "xtra-live-caption-asr")
            worker = thread
            thread.start()
        }
    }

    private fun runRecognitionLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT)

        var engine: LiveCaptionEngine? = null
        var engineGeneration = -1L
        var modelBlocked = false
        var metricsEngineId = MOONSHINE_ENGINE_ID
        var metricsStartedAtMs = 0L
        var engineInitMs = 0L
        var firstOutputAfterStartMs: Long? = null
        var lastInferenceMs = 0L
        var maxInferenceMs = 0L
        var inferenceCalls = 0L
        var totalInferenceMs = 0L
        var acceptedAudioMs = 0L
        var nextMetricsLogMs = SystemClock.elapsedRealtime() + METRICS_LOG_INTERVAL_MS
        var visibleCaptionExpiresAtMs = 0L
        val pendingCaptionEvents = CaptionEventDelayQueue()
        var appliedCaptionSettingsGeneration = captionSettingsGeneration.get()
        val droppedBuffersBaseline = EngineDropBaseline(droppedAudioBuffers.get())

        fun markFirstOutput(text: String) {
            if (firstOutputAfterStartMs == null && text.isNotBlank()) {
                firstOutputAfterStartMs = SystemClock.elapsedRealtime() - metricsStartedAtMs
            }
        }

        fun applyCaptionEvent(event: CaptionRecognitionEvent) {
            val text = when (event) {
                is CaptionRecognitionEvent.Partial -> event.text
                is CaptionRecognitionEvent.Final -> event.text
            }
            markFirstOutput(text)
            if (BuildConfig.DEBUG) {
                Log.d(TAG, when (event) {
                    is CaptionRecognitionEvent.Partial -> "partial_result nonEmpty=${text.isNotBlank()}"
                    is CaptionRecognitionEvent.Final -> "final_result nonEmpty=${text.isNotBlank()}"
                })
            }
            when (event) {
                is CaptionRecognitionEvent.Partial -> publishPartial(event)
                is CaptionRecognitionEvent.Final -> publishFinal(event)
            }
            visibleCaptionExpiresAtMs = SystemClock.elapsedRealtime() + captionHoldMs.get()
        }

        fun invalidatePendingCaptionEventsIfNeeded() {
            val currentGeneration = captionSettingsGeneration.get()
            if (currentGeneration != appliedCaptionSettingsGeneration) {
                pendingCaptionEvents.clear()
                appliedCaptionSettingsGeneration = currentGeneration
            }
        }

        fun enqueueCaptionEvent(event: CaptionRecognitionEvent) {
            pendingCaptionEvents.enqueue(
                event = event,
                delayMs = captionTextOffsetMs.get().coerceAtLeast(0).toLong(),
                nowMs = SystemClock.elapsedRealtime(),
                apply = ::applyCaptionEvent,
            )
        }

        fun resetMetrics() {
            metricsEngineId = if (systemEngineSelected.get()) {
                SYSTEM_SPEECH_ENGINE_ID
            } else {
                MOONSHINE_ENGINE_ID
            }
            metricsStartedAtMs = SystemClock.elapsedRealtime()
            engineInitMs = 0L
            firstOutputAfterStartMs = null
            lastInferenceMs = 0L
            maxInferenceMs = 0L
            inferenceCalls = 0L
            totalInferenceMs = 0L
            acceptedAudioMs = 0L
            droppedBuffersBaseline.reset(droppedAudioBuffers.get())
            nextMetricsLogMs = metricsStartedAtMs + METRICS_LOG_INTERVAL_MS
            publishMetrics(
                LiveCaptionMetrics(
                    engineId = metricsEngineId,
                    droppedAudioBuffers = droppedBuffersBaseline.delta(droppedAudioBuffers.get()),
                ),
            )
        }

        fun closeEngine() {
            runCatching { engine?.close() }
            engine = null
            engineGeneration = -1L
        }

        fun blockForModel() {
            if (modelBlocked) return
            modelBlocked = true
            pendingCaptionEvents.clear()
            closeEngine()
            val lineShiftToken = resetCaptionText()
            visibleCaptionExpiresAtMs = 0L
            if (enabled.get()) {
                stateMutable.value = stateMutable.value.copy(
                    text = "",
                    lineShiftToken = lineShiftToken,
                )
            }
        }

        try {
            while (!closed.get()) {
                invalidatePendingCaptionEventsIfNeeded()
                val deadlineMs = pendingCaptionEvents.nextDeadlineMs(visibleCaptionExpiresAtMs)
                val event = if (deadlineMs == 0L) {
                    audioQueue.take()
                } else {
                    val nowMs = SystemClock.elapsedRealtime()
                    if (nowMs >= deadlineMs) {
                        // Delivery first so fresh text renews a hold expiring at the same instant.
                        pendingCaptionEvents.drain(nowMs, ::applyCaptionEvent)
                        if (visibleCaptionExpiresAtMs != 0L && nowMs >= visibleCaptionExpiresAtMs) {
                            clearVisibleCaption()
                            visibleCaptionExpiresAtMs = 0L
                        }
                        continue
                    }
                    // Recheck the settings generation before publishing on a timeout.
                    audioQueue.poll(deadlineMs - nowMs) ?: continue
                }
                when (event) {
                    AudioEvent.Stop -> {
                        pendingCaptionEvents.clear()
                        closeEngine()
                        // The producer already cleared old audio. A new sink may have
                        // queued its flush and PCM while the old engine was closing.
                        if (!enabled.get()) break
                    }

                    is AudioEvent.Reconfigure -> {
                        if (event.generation != audioGeneration.get()) continue
                        pendingCaptionEvents.clear()
                        closeEngine()
                        resetCaptionText()
                        visibleCaptionExpiresAtMs = 0L
                        resetMetrics()
                    }

                    is AudioEvent.Reset -> {
                        if (event.generation != audioGeneration.get()) continue
                        pendingCaptionEvents.clear()
                        engine?.reset()
                        engineGeneration = event.generation
                        clearVisibleCaption()
                        visibleCaptionExpiresAtMs = 0L
                    }

                    is AudioEvent.Flush -> {
                        pendingCaptionEvents.clear()
                        if (!enabled.get()) {
                            closeEngine()
                            audioQueue.clear()
                            break
                        }
                        if (event.generation != audioGeneration.get()) continue
                        engine?.reset()
                        engineGeneration = event.generation
                        clearVisibleCaption()
                        visibleCaptionExpiresAtMs = 0L
                        Log.i(
                            TAG,
                            "audio format ${event.sampleRateHz}Hz, " +
                                "${event.channelCount}ch, encoding=${event.encoding}, " +
                                "dropped=${droppedBuffersBaseline.delta(droppedAudioBuffers.get())}, " +
                                "queue=${audioQueue.size}",
                        )
                    }

                    is AudioEvent.Pcm -> {
                        if (!enabled.get() || event.generation != audioGeneration.get()) continue

                        // The Moonshine download only gates Moonshine; the system recognizer has its own.
                        when (modelManager?.state?.takeUnless { systemEngineSelected.get() }?.value) {
                            null -> Unit
                            MoonshineModelState.Ready -> {
                                if (modelBlocked) {
                                    modelBlocked = false
                                    publishStarting()
                                }
                            }
                            MoonshineModelState.Checking,
                            is MoonshineModelState.Downloading,
                            MoonshineModelState.Verifying,
                            -> {
                                // Keep the worker alive while verification/download runs.
                                // Throwing here would restart a worker for every queued PCM buffer.
                                blockForModel()
                                publishStarting()
                                continue
                            }
                            is MoonshineModelState.Error,
                            MoonshineModelState.NotInstalled,
                            -> {
                                // A persisted ON setting can outlive the downloaded files.
                                // Keep it disableable without entering an exception loop.
                                blockForModel()
                                publishModelRequired()
                                continue
                            }
                        }

                        if (engine != null &&
                            engineGeneration != event.generation
                        ) {
                            closeEngine()
                        }
                        if (engine == null) {
                            publishStarting()
                            resetMetrics()
                            val initStartedAt = SystemClock.elapsedRealtime()
                            engine = engineFactory(context)
                            engineGeneration = event.generation
                            engineInitMs = SystemClock.elapsedRealtime() - initStartedAt
                            metricsEngineId = checkNotNull(engine).id
                            metricsMutable.value = metricsMutable.value.copy(
                                engineId = metricsEngineId,
                                engineInitMs = engineInitMs,
                            )
                            if (BuildConfig.DEBUG) Log.d(TAG, "engine_initialized id=$metricsEngineId initMs=$engineInitMs abi=${android.os.Build.SUPPORTED_ABIS.joinToString()} cores=${Runtime.getRuntime().availableProcessors()}")
                            publishListening()
                        }

                        if (engineGeneration != event.generation) continue
                        val samples = when (event.encoding) {
                            C.ENCODING_PCM_16BIT -> pcm16ToMono(event.bytes, event.channelCount)
                            C.ENCODING_PCM_FLOAT -> pcmFloatToMono(event.bytes, event.channelCount)
                            else -> continue
                        }
                        if (samples.isEmpty()) continue

                        val activeEngine = checkNotNull(engine)
                        val inferenceStartedAt = SystemClock.elapsedRealtime()
                        val events = activeEngine.accept(samples, event.sampleRateHz)
                        val inferenceMs = SystemClock.elapsedRealtime() - inferenceStartedAt
                        inferenceCalls++
                        lastInferenceMs = inferenceMs
                        maxInferenceMs = maxOf(maxInferenceMs, inferenceMs)
                        totalInferenceMs += inferenceMs
                        acceptedAudioMs += samples.size * 1_000L / event.sampleRateHz

                        if (event.generation != audioGeneration.get() || !enabled.get()) continue
                        invalidatePendingCaptionEventsIfNeeded()
                        events.forEach { recognition ->
                            enqueueCaptionEvent(recognition)
                        }

                        val now = SystemClock.elapsedRealtime()
                        publishMetrics(
                            LiveCaptionMetrics(
                                engineId = metricsEngineId,
                                engineInitMs = engineInitMs,
                                firstOutputAfterStartMs = firstOutputAfterStartMs,
                                lastInferenceMs = lastInferenceMs,
                                maxInferenceMs = maxInferenceMs,
                                inferenceCalls = inferenceCalls,
                                droppedAudioBuffers = droppedBuffersBaseline.delta(droppedAudioBuffers.get()),
                                realTimeFactor = if (acceptedAudioMs == 0L) {
                                    0.0
                                } else {
                                    totalInferenceMs.toDouble() / acceptedAudioMs
                                },
                                pcmBuffersReceived = pcmBuffersReceived.get(),
                                acceptedAudioMs = acceptedAudioMs,
                            ),
                        )
                        if (now >= nextMetricsLogMs) {
                            Log.i(
                                TAG,
                                "LiveCaptions engine=$metricsEngineId " +
                                    "firstOutput=${firstOutputAfterStartMs ?: "none"}ms " +
                                    "lastInfer=${lastInferenceMs}ms " +
                                    "maxInfer=${maxInferenceMs}ms " +
                                    "rtf=${"%.2f".format(java.util.Locale.US, totalInferenceMs.toDouble() / acceptedAudioMs.coerceAtLeast(1L))} " +
                                    "drops=${droppedBuffersBaseline.delta(droppedAudioBuffers.get())}",
                            )
                            nextMetricsLogMs = now + METRICS_LOG_INTERVAL_MS
                        }
                    }
                }
            }
        } catch (throwable: Throwable) {
            if (!closed.get()) publishError(throwable)
        } finally {
            closeEngine()
            var restartWorker = false
            synchronized(workerLock) {
                if (worker === Thread.currentThread()) {
                    worker = null
                    restartWorker = enabled.get() && !closed.get()
                }
            }
            if (restartWorker) startWorker()
        }
    }

    private fun publishStarting() {
        if (enabled.get()) {
            stateMutable.value = stateMutable.value.copy(
                enabled = true,
                status = LiveCaptionState.Status.STARTING,
                error = null,
            )
        }
    }

    private fun publishModelRequired() {
        if (enabled.get()) {
            stateMutable.value = stateMutable.value.copy(
                enabled = true,
                status = LiveCaptionState.Status.ERROR,
                error = MODEL_REQUIRED_ERROR,
            )
        }
    }

    private fun publishListening() {
        if (enabled.get()) {
            stateMutable.value = stateMutable.value.copy(
                enabled = true,
                status = LiveCaptionState.Status.LISTENING,
                error = null,
            )
        }
    }

    private fun publishPartial(event: CaptionRecognitionEvent.Partial) {
        if (!enabled.get()) return
        val output = applyCaptionEvent(event)
        stateMutable.value = stateMutable.value.copy(
            text = output.text,
            lineShiftToken = output.lineShiftToken,
        )
    }

    private fun publishFinal(event: CaptionRecognitionEvent.Final) {
        if (!enabled.get()) return
        val output = applyCaptionEvent(event)
        stateMutable.value = stateMutable.value.copy(
            text = output.text,
            lineShiftToken = output.lineShiftToken,
        )
    }

    /** Lets the caption view decide, in pixels, where rows break. Re-flows what is on screen. */
    fun setCaptionLineFits(fits: (String) -> Boolean) {
        val output = synchronized(captionTextLock) {
            captionText.setLineFits(fits)
            CaptionTextOutput(captionText.visibleText, captionText.lineShiftToken)
        }
        if (enabled.get() && output.text.isNotEmpty() && output.text != stateMutable.value.text) {
            stateMutable.value = stateMutable.value.copy(
                text = output.text,
                lineShiftToken = output.lineShiftToken,
            )
        }
    }

    private fun resetCaptionText(): Long = synchronized(captionTextLock) {
        captionText.reset()
        captionText.lineShiftToken
    }

    private fun applyCaptionEvent(event: CaptionRecognitionEvent): CaptionTextOutput =
        synchronized(captionTextLock) {
            captionText.apply(event)
            CaptionTextOutput(captionText.visibleText, captionText.lineShiftToken)
        }

    private data class CaptionTextOutput(
        val text: String,
        val lineShiftToken: Long,
    )

    private fun publishError(throwable: Throwable) {
        enabled.set(false)
        presentationDelayMs.set(0)
        audioQueue.clear()
        resetCaptionText()
        stateMutable.value = LiveCaptionState(
            status = LiveCaptionState.Status.ERROR,
            error = throwable.message ?: throwable::class.java.simpleName,
        )
        // Initialization/decode failures must remain diagnosable in release builds too.
        // Do not include recognition text in this log.
        Log.e(TAG, "ASR failed ${throwable::class.java.simpleName}: ${throwable.message}", throwable)
    }

    private fun publishMetrics(value: LiveCaptionMetrics) {
        metricsMutable.value = value
    }

    private fun refreshRuntimeSettings() {
        val preferences = context.prefs()
        presentationDelayMs.set(
            preferences.getInt(
                PreferenceKeys.PLAYER_LIVE_CAPTION_PRESENTATION_DELAY_MS,
                DEFAULT_CAPTION_PRESENTATION_DELAY_MS,
            ).coerceIn(0, MAX_CAPTION_PRESENTATION_DELAY_MS),
        )
        captionTextOffsetMs.set(
            parseCaptionTextOffsetMs(
                preferences.getString(
                    PreferenceKeys.PLAYER_LIVE_CAPTION_TEXT_OFFSET_SECONDS,
                    DEFAULT_CAPTION_TEXT_OFFSET_MS.toString(),
                ),
            ),
        )
        systemEngineSelected.set(preferences.liveCaptionUsesSystemEngine())
        captionHoldMs.set(
            preferences.getInt(
                PreferenceKeys.PLAYER_LIVE_CAPTION_HOLD_SECONDS,
                DEFAULT_CAPTION_HOLD_SECONDS,
            ).coerceIn(1, 8) * 1_000,
        )
    }

    private fun loadRuntimeSettings() {
        runtimeSettingsLoader?.invoke() ?: refreshRuntimeSettings()
    }

    private companion object {
        const val NO_AUDIO_SINK = Long.MIN_VALUE
        const val TAG = "LiveCaptionManager"
        const val MODEL_REQUIRED_ERROR = "MODEL_REQUIRED"
        const val METRICS_LOG_INTERVAL_MS = 10_000L
    }
}
