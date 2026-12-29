package com.github.andreyasadchy.xtra.ui.player

import android.media.MediaCodec
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter.OnBufferAvailableListener
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InputRetryTest {
    private class FakeCodec(val acceptsListener: Boolean = true) {
        lateinit var listener: OnBufferAvailableListener
        var polls = 0
        var flushes = 0
        var result = MediaCodec.INFO_TRY_AGAIN_LATER
        val adapter = Proxy.newProxyInstance(
            MediaCodecAdapter::class.java.classLoader, arrayOf(MediaCodecAdapter::class.java),
        ) { _, method, args ->
            when (method.name) {
                "registerOnBufferAvailableListener" -> {
                    if (acceptsListener) listener = args[0] as OnBufferAvailableListener
                    acceptsListener
                }
                "dequeueInputBufferIndex" -> { polls++; result }
                "flush" -> { flushes++; null }
                else -> error("Unexpected call ${method.name}")
            }
        } as MediaCodecAdapter
    }

    private class Listener : OnBufferAvailableListener {
        var inputs = 0
        var outputs = 0
        override fun onInputBufferAvailable() { inputs++ }
        override fun onOutputBufferAvailable() { outputs++ }
    }

    @Test
    fun adapterForwardsSignalsAndRetriesAfterVideoOrFlush() {
        val probe = DecoderWakeupProbe(true) { 0L }
        val audio = FakeCodec()
        val video = FakeCodec()
        val adapter = probe.ObservedCodec(video.adapter, true)
        val listener = Listener()
        assertTrue(probe.ObservedCodec(audio.adapter, false).registerOnBufferAvailableListener(listener))
        assertTrue(adapter.registerOnBufferAvailableListener(listener))
        assertEquals("matched", probe.callbackStatus(expectVideoCallbacks = true))
        assertEquals("unexpected", probe.callbackStatus(expectVideoCallbacks = false))
        assertEquals("noOpportunities", probe.retryStatus())
        assertEquals(MediaCodec.INFO_TRY_AGAIN_LATER, adapter.dequeueInputBufferIndex())
        audio.listener.onOutputBufferAvailable()
        assertEquals(MediaCodec.INFO_TRY_AGAIN_LATER, adapter.dequeueInputBufferIndex())
        assertEquals(1, video.polls)
        assertEquals("guarded", probe.retryStatus())
        video.listener.onInputBufferAvailable()
        adapter.dequeueInputBufferIndex()
        assertEquals(2, video.polls)
        audio.listener.onOutputBufferAvailable()
        adapter.flush()
        video.result = 7
        assertEquals(7, adapter.dequeueInputBufferIndex())
        assertEquals(3, video.polls)
        assertEquals(1, video.flushes)
        assertEquals(1, listener.inputs)
        assertEquals(2, listener.outputs)
    }

    @Test
    fun missingVideoCallbacksNeverSuppressDequeue() {
        val probe = DecoderWakeupProbe(true) { 0L }
        val audio = FakeCodec()
        val video = FakeCodec(false)
        val adapter = probe.ObservedCodec(video.adapter, true)
        probe.ObservedCodec(audio.adapter, false).registerOnBufferAvailableListener(Listener())
        assertEquals("unconfirmed", probe.callbackStatus(expectVideoCallbacks = false))
        assertFalse(adapter.registerOnBufferAvailableListener(Listener()))
        assertEquals("matched", probe.callbackStatus(expectVideoCallbacks = false))
        assertEquals("unexpected", probe.callbackStatus(expectVideoCallbacks = true))
        adapter.dequeueInputBufferIndex()
        audio.listener.onInputBufferAvailable()
        video.result = 4
        assertEquals(4, adapter.dequeueInputBufferIndex())
        assertEquals("callbacksUnavailable", probe.retryStatus())
    }

    @Test
    fun replacingEitherAdapterInvalidatesTheRunAndStopsSuppression() {
        for (replaceVideo in listOf(false, true)) {
            val probe = DecoderWakeupProbe(true) { 0L }
            val listener = Listener()
            val audio = FakeCodec()
            val video = FakeCodec()
            val original = probe.ObservedCodec(video.adapter, true)
            original.registerOnBufferAvailableListener(listener)
            probe.ObservedCodec(audio.adapter, false).registerOnBufferAvailableListener(listener)
            val replacement = FakeCodec()
            val next = probe.ObservedCodec(replacement.adapter, replaceVideo)
            assertEquals("adapterReplaced", probe.callbackStatus(expectVideoCallbacks = true))
            next.registerOnBufferAvailableListener(listener)
            val active = if (replaceVideo) next else original
            active.dequeueInputBufferIndex()
            (if (replaceVideo) audio else replacement).listener.onInputBufferAvailable()
            (if (replaceVideo) replacement else video).result = 8
            assertEquals(8, active.dequeueInputBufferIndex())
            assertEquals("adapterReplaced", probe.callbackStatus(expectVideoCallbacks = true))
            assertEquals("adapterReplaced", probe.retryStatus())
        }
    }

    @Test
    fun onlyAudioAfterEmptyCanDeferInput() {
        val retry = InputRetry()
        assertFalse(retry.audioOnly(0, 1, 0))
        retry.recordEmpty(10, 1, 2)
        assertFalse(retry.audioOnly(15, 1, 2))
        assertTrue(retry.audioOnly(20, 2, 2))
        assertFalse(retry.audioOnly(21, 2, 3))
        retry.clear()
        assertFalse(retry.audioOnly(22, 2, 2))
    }

    @Test
    fun moreAudioCannotPostponeRealPollIndefinitely() {
        val retry = InputRetry()
        retry.recordEmpty(10, 1, 2)
        assertTrue(retry.audioOnly(5_000_009, 2, 2))
        assertFalse(retry.audioOnly(5_000_010, 3, 2))
        assertFalse(retry.audioOnly(9, 3, 2))
    }
}
