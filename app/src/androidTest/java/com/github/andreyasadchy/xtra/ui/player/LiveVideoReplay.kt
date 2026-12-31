package com.github.andreyasadchy.xtra.ui.player

import android.net.Uri
import android.util.Log
import androidx.media3.common.util.UriUtil
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.hls.playlist.DefaultHlsPlaylistParserFactory
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request

/** Freeze contiguous AVC segments in RAM unless explicitly testing network playback. Never log URLs. */
internal class LiveVideoReplay(channel: String, height: Int, live: Boolean = false) {
    val resolveNs = System.nanoTime()
    val urlNs: Long
    val variantNs: Long
    val uri: Uri
    private val files = mutableMapOf<String, ByteArray>()
    val factory = if (live) null else DataSource.Factory { ByteArrayDataSource { files.getValue(checkNotNull(it.lastPathSegment)) } }

    init {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as XtraApp
        val url = runBlocking {
            app.xtraModule.playerRepository.loadStreamPlaylistUrl(
                app, C.OKHTTP, TwitchApiHelper.getGQLHeaders(app, false), channel, true, null,
                "site", "h264", false, null, null, null, null,
            )
        }
        urlNs = System.nanoTime()
        val client = OkHttpClient()
        fun fetch(uri: String): ByteArray = client.newCall(Request.Builder().url(uri).build()).execute().use {
            check(it.isSuccessful) { "Capture unavailable (${it.code})" }
            val body = requireNotNull(it.body).source()
            check(!body.request(8L * 1024 * 1024 + 1)) { "Fixture too large" }
            body.readByteArray()
        }
        val parser = DefaultHlsPlaylistParserFactory().createPlaylistParser()
        val master = parser.parse(Uri.parse(url), fetch(url).inputStream()) as HlsMultivariantPlaylist
        val variant = master.variants.filter {
            it.format.height == height && it.format.codecs?.contains("avc1") == true
        }.maxByOrNull { it.format.frameRate } ?: error("Available heights: ${master.variants.map { it.format.height }}")
        uri = if (live) variant.url else Uri.parse("memory:///stream.m3u8")
        variantNs = System.nanoTime()
        if (live) {
            Log.i("VideoBench", "channel=$channel height=$height fps=${variant.format.frameRate} live=true")
        } else {
            val playlist = parser.parse(variant.url, fetch(variant.url.toString()).inputStream()) as HlsMediaPlaylist
            val durationUs = freeze(playlist, ::fetch)
            Log.i("VideoBench", "channel=$channel height=$height fps=${variant.format.frameRate} durationUs=$durationUs")
        }
    }

    private fun freeze(playlist: HlsMediaPlaylist, fetch: (String) -> ByteArray): Long {
        val segments = playlist.segments.takeLast(4)
        check(segments.isNotEmpty()) { "No complete HLS segments to replay" }
        for (segment in segments) {
            check(!segment.hasGapTag) { "Replay window contains a gap" }
            check(segment.fullSegmentEncryptionKeyUri == null) { "Replay requires clear segments" }
            check(segment.initializationSegment == null) { "Replay cannot freeze a separate initialization segment" }
            check(segment.byteRangeLength == -1L) { "Replay cannot freeze byte ranges" }
            check(segment.relativeDiscontinuitySequence == segments.last().relativeDiscontinuitySequence) {
                "Replay window crosses an HLS discontinuity"
            }
        }
        val target = (segments.maxOf { it.durationUs } + 999_999) / 1_000_000
        val manifest = buildString {
            appendLine("#EXTM3U")
            appendLine("#EXT-X-VERSION:3")
            appendLine("#EXT-X-TARGETDURATION:$target")
            appendLine("#EXT-X-PLAYLIST-TYPE:VOD")
            segments.forEachIndexed { index, segment ->
                files["$index.ts"] = fetch(UriUtil.resolve(playlist.baseUri, segment.url))
                appendLine("#EXTINF:${segment.durationUs / 1_000_000.0},")
                appendLine("$index.ts")
            }
            appendLine("#EXT-X-ENDLIST")
        }
        files["stream.m3u8"] = manifest.toByteArray()
        return segments.sumOf { it.durationUs }
    }
}
