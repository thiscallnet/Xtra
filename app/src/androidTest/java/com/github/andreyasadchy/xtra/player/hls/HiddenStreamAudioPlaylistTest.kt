package com.github.andreyasadchy.xtra.player.hls

import android.net.Uri
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceUtil
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@androidx.media3.common.util.UnstableApi
class HiddenStreamAudioPlaylistTest {
    private val root = "https://fixture.invalid/"
    private val requests = mutableListOf<String>()
    private var audioPlaylist = media("a", 0..1)
    private val network = DataSource.Factory {
        ByteArrayDataSource { uri ->
            val name = requireNotNull(uri.lastPathSegment)
            requests += name
            when (name) {
                "audio.m3u8" -> audioPlaylist.toByteArray()
                else -> {
                    val index = name.substring(1).substringBefore('.').toInt()
                    if (name.startsWith("a")) audio(index) else muxed(index)
                }
            }
        }
    }

    // The in-memory network completes inline, so each observation drains its refresh without sleeps.
    private val playlist = HiddenStreamAudioPlaylist(network, Dispatchers.Unconfined)
    private val source = playlist.dataSource(network.createDataSource())

    @After
    fun release() = playlist.close()

    @Test
    fun absentAndIncompatibleVideoRoutesDoNotFetchAudioSegments() {
        master(videoAudioCodec = "mp4a.40.5")
        playlist.setHidden(true)
        assertTrue(requests.none { it.endsWith(".ts") })
        playlist.setHidden(false)
        startVideo()
        playlist.setHidden(true)
        assertTrue(requests.none { it.endsWith(".ts") })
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
        assertTrue(requests.isEmpty())
        assertArrayEquals(muxed(1), read("v1.ts"))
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
        assertTrue(requests.none { it.endsWith(".ts") })
        assertArrayEquals(muxed(1), read("v1.ts"))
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
