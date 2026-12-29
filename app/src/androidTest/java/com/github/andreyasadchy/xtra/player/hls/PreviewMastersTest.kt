package com.github.andreyasadchy.xtra.player.hls

import android.net.Uri
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class PreviewMastersTest {
    private var now = 0L
    private val masters = PreviewMasters { now }
    private val uri = Uri.parse("https://example.invalid/master.m3u8?version=1")
    private val master = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=2000000\nvariant.m3u8\n"
    private val network = DataSource.Factory { ByteArrayDataSource("upstream".toByteArray()) }

    private fun read(factory: DataSource.Factory, spec: DataSpec = DataSpec(uri)): String =
        DataSourceInputStream(factory.createDataSource(), spec).use { it.readBytes().decodeToString() }

    @Test fun onlyTheExactInitialGetReusesAParsedMaster() {
        val parser = TwitchHlsPlaylistParserFactory(
            lowLatencyEnabled = true, onMasterParsed = masters::remember,
        ).createPlaylistParser()
        val parsed = parser.parse(uri, master.byteInputStream()) as HlsMultivariantPlaylist
        assertSame(network, masters.forPlayback(Uri.parse("https://example.invalid/master.m3u8?version=2"), network))
        val playback = masters.forPlayback(uri, network)
        assertEquals("upstream", read(playback, DataSpec(parsed.variants.first().url)))
        assertEquals("pst", read(playback, DataSpec.Builder().setUri(uri).setPosition(1).setLength(3).build()))
        assertEquals("upstream", read(playback, DataSpec.Builder().setUri(uri).setHttpMethod(DataSpec.HTTP_METHOD_POST).build()))
        assertEquals(master, read(playback))
        assertEquals("upstream", read(playback))
        assertSame(network, masters.forPlayback(uri, network))
    }

    @Test fun rejectsExpiryAtSelectionAndAtReadTime() {
        masters.remember(uri, master)
        assertTrue(masters.hasFresh(uri))
        now = 2001
        assertFalse(masters.hasFresh(uri))
        assertSame(network, masters.forPlayback(uri, network))
        masters.remember(uri, master)
        val playback = masters.forPlayback(uri, network)
        now += 2001
        assertEquals("upstream", read(playback))
    }

    @Test fun invalidOrOversizedPreviewCannotSeedPlayback() {
        masters.remember(uri, "unavailable")
        masters.remember(uri, master + "a".repeat(512 * 1024))
        assertSame(network, masters.forPlayback(uri, network))
    }

    @Test fun neverCapturesAMediaPlaylistOrKeepsMoreThanTwoPreviews() {
        val parser = TwitchHlsPlaylistParserFactory(
            lowLatencyEnabled = false, onMasterParsed = masters::remember,
        ).createPlaylistParser()
        val media = "#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXTINF:2,\nchunk.ts\n"
        parser.parse(uri, media.byteInputStream())
        assertSame(network, masters.forPlayback(uri, network))
        masters.remember(uri, master)
        masters.remember(uri.buildUpon().appendQueryParameter("a", "1").build(), master)
        masters.remember(uri.buildUpon().appendQueryParameter("a", "2").build(), master)
        assertSame(network, masters.forPlayback(uri, network))
    }
}
