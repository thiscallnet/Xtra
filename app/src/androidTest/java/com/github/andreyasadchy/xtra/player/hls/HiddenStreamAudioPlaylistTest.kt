package com.github.andreyasadchy.xtra.player.hls

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceUtil
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import com.github.andreyasadchy.xtra.util.AdaptiveLiveLoadControl
import com.github.andreyasadchy.xtra.util.AdaptiveLivePlaybackController
import com.github.andreyasadchy.xtra.util.LivePlaybackPolicies
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@androidx.media3.common.util.UnstableApi
class HiddenStreamAudioPlaylistTest {
    private val root = "https://fixture.invalid/"
    private val requests = mutableListOf<String>()
    private var audioPlaylist = media("a", 0..1)
    private var manifestOpens = 0
    private var audioPtsShift = 0
    private var expiredSegment: String? = null
    private var onSegmentOpen: ((String) -> Unit)? = null
    private val network = DataSource.Factory {
        ByteArrayDataSource { uri ->
            val name = requireNotNull(uri.lastPathSegment)
            when (name) {
                "audio.m3u8" -> {
                    manifestOpens++
                    audioPlaylist.toByteArray()
                }
                else -> {
                    requests += name
                    onSegmentOpen?.invoke(name)
                    if (name == expiredSegment) throw IOException("Expired segment")
                    val index = name.substring(1).substringBefore('.').toInt()
                    if (name.startsWith("a")) audio(index + audioPtsShift) else muxed(index)
                }
            }
        }
    }

    // The in-memory network completes the initial refresh inline, without sleeps.
    private val playlist = HiddenStreamAudioPlaylist(network, Dispatchers.Unconfined)
    private val source = playlist.dataSource(network.createDataSource())

    @After
    fun release() = playlist.close()

    @Test
    fun absentAndIncompatibleVideoRoutesDoNotFetchAudioSegments() {
        master(videoAudioCodec = "mp4a.40.5")
        playlist.setHidden(true)
        assertTrue(requests.isEmpty())
        playlist.setHidden(false)
        startVideo()
        playlist.setHidden(true)
        assertTrue(requests.isEmpty())
        assertArrayEquals(muxed(1), read("v1.ts"))
    }

    @Test
    fun onlyAlignedAudioIsFetchedAndAVisibleRetryKeepsItsOriginalBytes() {
        master()
        startVideo()
        audioPlaylist = media("a", 0..3)
        playlist.setHidden(true)
        assertTrue("Unexpected payloads: $requests", "a1.ts" in requests && "a2.ts" !in requests && "a3.ts" !in requests)
        requests.clear()
        val prefix = ByteArray(37)
        try {
            source.open(DataSpec(Uri.parse(root + "v1.ts")))
            assertEquals(prefix.size, source.read(prefix, 0, prefix.size))
        } finally {
            source.close()
        }
        playlist.setHidden(false)
        assertArrayEquals(audio(1), prefix + read("v1.ts", prefix.size))
        assertTrue(playlist.wasVideoSuppressed(Uri.parse(root + "v1.ts")))
        assertTrue(requests.isEmpty())
        assertArrayEquals(muxed(1), read("v1.ts"))
        assertFalse(playlist.wasVideoSuppressed(Uri.parse(root + "v1.ts")))
        assertEquals(listOf("v1.ts"), requests)
    }

    @Test
    fun discontinuityCannotReuseCachedAudioForTheSameVideoUrl() {
        master()
        startVideo()
        playlist.setHidden(true)
        assertArrayEquals(audio(1), read("v1.ts"))
        requests.clear()
        observe("video.m3u8", media("v", 1..2, discontinuity = 1))
        assertTrue(requests.isEmpty())
        assertArrayEquals(muxed(1), read("v1.ts"))
    }

    @Test
    fun reconnectWithIdenticalUrlsRequiresFreshTransportProof() {
        master()
        startVideo()
        playlist.setHidden(true)
        assertArrayEquals(audio(1), read("v1.ts"))
        audioPtsShift = 1
        requests.clear()
        master()
        observe("video.m3u8", media("v", 0..1))
        assertArrayEquals(muxed(0), read("v0.ts"))
        assertTrue("Expected fresh audio and muxed probes: $requests", "a1.ts" in requests && "v1.ts" in requests)
        assertArrayEquals(muxed(1), read("v1.ts"))
    }

    @Test
    fun audioSequenceResetRequiresFreshProofEvenWhenVideoKeepsAdvancing() {
        master()
        startVideo()
        playlist.setHidden(true)
        assertArrayEquals(audio(1), read("v1.ts"))
        requests.clear()
        audioPtsShift = 1
        audioPlaylist = media("a", 1..2).replace("#EXT-X-MEDIA-SEQUENCE:101", "#EXT-X-MEDIA-SEQUENCE:0")
        observe("video.m3u8", media("v", 1..2))
        assertTrue("Expected fresh transport probes: $requests", "a2.ts" in requests && "v2.ts" in requests)
        assertArrayEquals(muxed(1), read("v1.ts"))
        assertArrayEquals(muxed(2), read("v2.ts"))
    }

    @Test
    fun expiredUpcomingSegmentCannotBlockFreshLiveEdgeAudio() {
        master()
        observe("video.m3u8", media("v", 0..8))
        assertArrayEquals(muxed(0), read("v0.ts"))
        audioPlaylist = media("a", 0..8)
        expiredSegment = "a3.ts"
        playlist.setHidden(true)
        assertTrue("Expected delayed-player backfill: $requests", "a3.ts" in requests)
        assertTrue("Expected live edge first: $requests", requests.indexOf("a7.ts") in 0 until requests.indexOf("a3.ts"))
        requests.clear()
        assertArrayEquals(audio(8), read("v8.ts"))
        assertTrue(requests.isEmpty())
    }

    @Test
    fun overlappingVideoRefreshWhileDownloadingAudioKeepsTheCompletedBoundary() {
        master()
        startVideo()
        playlist.setHidden(true)
        audioPlaylist = media("a", 0..2)
        onSegmentOpen = { name ->
            if (name == "a2.ts") {
                onSegmentOpen = null
                // v2 remains playable but falls outside the next refresh's three live targets.
                audioPlaylist = media("a", 1..6)
                observe("video.m3u8", media("v", 1..6))
            }
        }
        observe("video.m3u8", media("v", 0..2))
        assertEquals(1, requests.count { it == "a2.ts" })
        requests.clear()
        assertArrayEquals(audio(2), read("v2.ts"))
        assertTrue(requests.isEmpty())
    }

    @Test
    fun expiredBackfillDoesNotDiscardTheNewestVerifiedAudio() {
        master()
        startVideo()
        expiredSegment = "a0.ts"
        playlist.setHidden(true)
        assertTrue("Expected backfill attempt: $requests", "a0.ts" in requests)
        requests.clear()
        assertArrayEquals(audio(1), read("v1.ts"))
        assertTrue(requests.isEmpty())
    }

    @Test
    fun unchangedVideoWindowDoesNotReopenAudioManifest() {
        master()
        startVideo()
        playlist.setHidden(true)
        assertEquals(1, manifestOpens)
        repeat(3) { observe("video.m3u8", media("v", 0..1)) }
        assertEquals(1, manifestOpens)
        audioPlaylist = media("a", 1..2)
        observe("video.m3u8", media("v", 1..2))
        assertEquals(2, manifestOpens)
        assertArrayEquals(audio(2), read("v2.ts"))
    }

    @Test
    fun delayedPlayerCanStillReadAnEarlierVerifiedSegment() {
        master()
        startVideo()
        playlist.setHidden(true)
        audioPlaylist = media("a", 0..5)
        observe("video.m3u8", media("v", 0..5))
        requests.clear()
        assertArrayEquals(audio(1), read("v1.ts"))
        assertTrue(requests.isEmpty())
    }

    @Test
    fun verifiedEdgeShortensQueueEvenWhenLoaderWonTheRace() {
        master()
        startVideo()
        audioPlaylist = media("a", 0..0)
        playlist.setHidden(true)
        read("v1.ts")
        assertEquals(8_000_000L, playlist.bufferedAudioLimitUs)
        audioPlaylist = media("a", 0..2)
        observe("video.m3u8", media("v", 0..2))
        assertEquals(3_000_000L, playlist.bufferedAudioLimitUs)
        assertArrayEquals(audio(2), read("v2.ts"))
    }

    @Test
    fun livePrefetchKeepsHeadroomAcrossPlaylistRolloverUntilMatchingAudioArrives() {
        master()
        startVideo()
        playlist.setHidden(true)
        assertArrayEquals(audio(1), read("v1.ts"))
        fun edge(last: Int) = observe(
            "video.m3u8",
            media("v", 0..last) + "#EXT-X-TWITCH-PREFETCH:v${last + 1}.ts\n",
            twitchPrefetch = true,
        )
        edge(1)
        assertEquals(2_000_000L, playlist.bufferedAudioLimitUs)
        edge(2)
        assertEquals(2_000_000L, playlist.bufferedAudioLimitUs)
        assertTrue("a2.ts" !in requests)
        audioPlaylist = media("a", 0..2)
        edge(3)
        requests.clear()
        assertArrayEquals(audio(2), read("v2.ts"))
        assertTrue(requests.isEmpty())
        playlist.setHidden(false)
        assertEquals(null, playlist.bufferedAudioLimitUs)
    }

    @Test
    fun hiddenPrefetchAllowsMuxedRecoveryUntilPlayoutThresholdIsMet() {
        master()
        startVideo()
        playlist.setHidden(true)
        assertArrayEquals(audio(1), read("v1.ts"))
        observe("video.m3u8", media("v", 0..1) + "#EXT-X-TWITCH-PREFETCH:v2.ts\n", twitchPrefetch = true)
        assertEquals(2_000_000L, playlist.bufferedAudioLimitUs)

        val policy = LivePlaybackPolicies.LOW_LATENCY.copy(
            targetOffsetMs = 10_000L,
            buffers = LivePlaybackPolicies.NORMAL.buffers.copy(bufferForPlaybackAfterRebufferMs = 3_000),
        )
        val control = AdaptiveLiveLoadControl(
            controller = AdaptiveLivePlaybackController(policy, adaptiveEnabled = false),
            initialPolicy = policy,
            hiddenAudioBufferLimitUs = { playlist.bufferedAudioLimitUs },
        )
        val id = PlayerId("hidden")
        val timeline = SinglePeriodTimeline(60_000_000L, true, true, true, null, MediaItem.fromUri(root))
        fun params(bufferUs: Long, speed: Float = 1f, rebuffering: Boolean = true) = LoadControl.Parameters(
            id, timeline, MediaPeriodId(timeline.getUidOfPeriod(0)), 0L, bufferUs, speed,
            true, rebuffering, 10_000_000L, C.TIME_UNSET,
        )
        control.onPrepared(id)
        try {
            val stalled = params(2_100_000L)
            assertFalse(control.shouldStartPlayback(stalled))
            assertTrue(control.shouldContinueLoading(stalled))
            assertTrue(control.shouldStartPlayback(params(3_000_000L)))
            assertFalse(control.shouldContinueLoading(params(3_000_000L)))
            assertTrue(control.shouldContinueLoading(params(3_100_000L, speed = 1.5f)))
            assertTrue(control.shouldContinueLoading(params(2_100_000L, speed = 1.5f, rebuffering = false)))
            assertFalse(control.shouldContinueLoading(params(2_100_000L, rebuffering = false)))
            requests.clear()
            read("v2.ts")
            assertEquals(listOf("v2.ts"), requests)
        } finally {
            control.onReleased(id)
        }
    }

    @Test
    fun newerVideoInterruptsLagRetryAndOnlyLocalAudioShortensTheQueue() {
        master()
        startVideo()
        audioPlaylist = media("a", 0..0)
        playlist.setHidden(true)
        assertEquals(null, playlist.bufferedAudioLimitUs)
        read("v1.ts")
        assertEquals(8_000_000L, playlist.bufferedAudioLimitUs)
        audioPlaylist = media("a", 0..2)
        observe("video.m3u8", media("v", 0..2))
        assertEquals(2, manifestOpens)
        assertArrayEquals(audio(2), read("v2.ts"))
        assertEquals(3_000_000L, playlist.bufferedAudioLimitUs)
        playlist.setHidden(false)
        assertEquals(null, playlist.bufferedAudioLimitUs)
    }

    @Test
    fun initialRangeReadCannotPrimeVideoForSubstitution() {
        master()
        observe("video.m3u8", media("v", 0..1))
        playlist.setHidden(true)
        assertArrayEquals(audio(0), read("v0.ts", offset = 188))
        assertEquals(0, manifestOpens)
        assertArrayEquals(muxed(0), read("v0.ts"))
        assertEquals(1, manifestOpens)
        assertArrayEquals(audio(1), read("v1.ts"))
    }

    @Test
    fun matchingPlaylistTimeCannotOverrideDifferentAudioPts() {
        master()
        startVideo()
        audioPlaylist = media("a", 0..1).replace("a1.ts", "a3.ts")
        playlist.setHidden(true)
        assertTrue("Expected a transport alignment check: $requests", "a3.ts" in requests)
        assertArrayEquals(muxed(1), read("v1.ts"))
    }

    @Test
    fun audioPrefetchHintAloneDoesNotAuthorizeAnAudioDownload() {
        master()
        startVideo()
        audioPlaylist += "#EXT-X-TWITCH-PREFETCH:a2.ts\n"
        observe(
            "video.m3u8",
            media("v", 0..1) + "#EXT-X-TWITCH-PREFETCH:v2.ts\n",
            twitchPrefetch = true,
        )
        playlist.setHidden(true)
        assertArrayEquals(audio(1), read("v1.ts"))
        assertTrue("Unconfirmed audio fetch: $requests", "a2.ts" !in requests)
        requests.clear()
        read("v2.ts")
        assertEquals(listOf("v2.ts"), requests)
    }

    @Test
    fun hiddenObservationUsesConfirmedAudioForTwitchPrefetch() {
        master()
        startVideo()
        playlist.setHidden(true)
        assertArrayEquals(audio(1), read("v1.ts"))
        audioPlaylist = media("a", 1..2)
        val next = observe(
            "video.m3u8",
            media("v", 0..1) + "#EXT-X-TWITCH-PREFETCH:v2.ts\n",
            twitchPrefetch = true,
        ) as HlsMediaPlaylist
        assertEquals("v2.ts", next.trailingParts.single().url)
        requests.clear()
        assertArrayEquals(audio(2), read("v2.ts"))
        assertTrue(requests.isEmpty())
    }

    private fun startVideo() {
        observe("video.m3u8", media("v", 0..1))
        assertArrayEquals(muxed(0), read("v0.ts"))
        requests.clear()
    }

    private fun read(name: String, offset: Int = 0): ByteArray = try {
        source.open(DataSpec(Uri.parse(root + name)).subrange(offset.toLong()))
        DataSourceUtil.readToEnd(source)
    } finally {
        source.close()
    }

    private fun observe(name: String, text: String, twitchPrefetch: Boolean = false) = Uri.parse(root + name).let { uri ->
        TwitchHlsPlaylistParserFactory(lowLatencyEnabled = true).createPlaylistParser()
            .parse(uri, text.byteInputStream()).also { playlist.observe(uri, it, twitchPrefetch = twitchPrefetch) }
    }

    private fun master(videoAudioCodec: String = "mp4a.40.2") {
        observe("master.m3u8", """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=4000000,RESOLUTION=1280x720,CODECS="avc1.640020,$videoAudioCodec"
            video.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=160000,CODECS="mp4a.40.2"
            audio.m3u8
        """.trimIndent())
    }

    private fun media(prefix: String, indices: IntRange, discontinuity: Int = 0) = buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-TARGETDURATION:2")
        appendLine("#EXT-X-MEDIA-SEQUENCE:${100 + indices.first}")
        appendLine("#EXT-X-DISCONTINUITY-SEQUENCE:$discontinuity")
        appendLine("#EXT-X-PROGRAM-DATE-TIME:2025-01-01T00:00:0${indices.first * 2}Z")
        for (index in indices) {
            appendLine("#EXTINF:2,")
            appendLine("$prefix$index.ts")
        }
    }

    // One ADTS AAC-LC frame, with an AVC access unit delimiter on the muxed rendition.
    private fun audio(index: Int) = packet(1, 0xc0, index,
        bytes(0xff, 0xf1, 0x4c, 0x80, 0x01, 0xbf, 0xfc, 0x21, 0x10, 0x04, 0x60, 0x8c, 0x1c))

    private fun muxed(index: Int) = packet(0, 0xe0, index, bytes(0, 0, 0, 1, 9, 0xf0)) + audio(index)

    private fun packet(pidLow: Int, streamId: Int, index: Int, payload: ByteArray): ByteArray {
        val pts = index * 180_000
        val pes = bytes(
            0, 0, 1, streamId, 0, 8 + payload.size, 0x80, 0x80, 5,
            0x21, pts shr 22, (pts shr 14 and 0xfe) or 1, pts shr 7, (pts shl 1) or 1,
        ) + payload
        return ByteArray(188) { 0xff.toByte() }.also {
            bytes(0x47, 0x41, pidLow, 0x30, 183 - pes.size, 0).copyInto(it)
            pes.copyInto(it, 188 - pes.size)
        }
    }

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
}
