package com.github.andreyasadchy.xtra.ui.player

import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.github.andreyasadchy.xtra.player.hls.SelectedLivePlaylist
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HandoffObservationTest {
    private val spec = DataSpec(android.net.Uri.parse("memory:///test.m3u8"))

    @Test
    fun refreshDoesNotChangeTheInitialOutcome() {
        for (status in listOf("direct", "reused", "timeout", "fallback")) {
            val observation = HandoffObservation()
            val source = observation.observe(ByteArrayDataSource(byteArrayOf(1)))
            if (status != "direct") observation.request(true)
            if (status == "timeout") observation.timedOut = true
            if (status != "reused") observation.request(false)
            source.open(spec)
            source.close()
            val result = observation.report()
            assertTrue(result, result.contains("handoff=$status "))
            observation.request(false)
            source.open(spec)
            source.close()
            assertEquals(result, observation.report())
        }
    }

    @Test
    fun stalledHandoffTimesOutAndUsesUpstreamOnlyOnce() {
        val scope = CoroutineScope(Dispatchers.IO)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        var timeouts = 0
        var calls = 0
        val handoff = SelectedLivePlaylist(10) { timeouts++ }
        try {
            handoff.start(scope, spec.uri.toString(), "test") {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
                ByteArrayDataSource("#EXTM3U".toByteArray())
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val upstream = DataSource.Factory {
                calls++
                ByteArrayDataSource(byteArrayOf(42))
            }
            val source = handoff.forSource(upstream, spec.uri, "test").createDataSource()
            try {
                assertEquals(1L, source.open(spec))
            } finally {
                source.close()
            }
            assertEquals(1, timeouts)
            assertEquals(1, calls)
        } finally {
            release.countDown()
            scope.cancel()
        }
    }
}
