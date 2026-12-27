package com.github.andreyasadchy.xtra.player.hls

import android.net.Uri
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C.TRACK_TYPE_AUDIO
import androidx.media3.common.C.TRACK_TYPE_VIDEO
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.UriUtil
import androidx.media3.common.util.Util
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceUtil
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt in with -e hiddenAudioChannels channel1,channel2. No live URLs or media leave memory. */
@UnstableApi
class HiddenAudioLiveTest {
    private class Snapshot(
        val video: HlsMediaPlaylist,
        val videoBytes: Int,
        val audio: ByteArray,
        val aligned: List<Uri>,
    )

    private class Fixture(
        val masterUri: Uri,
        val master: HlsMultivariantPlaylist,
        val masterBytes: Int,
        val videoUri: Uri,
        val audioUri: Uri,
        val snapshots: List<Snapshot>,
        val bodies: Map<Uri, ByteArray>,
        val audioSegments: Set<Uri>,
    )

    @Test
    fun replayHiddenAudio() {
        val channels = InstrumentationRegistry.getArguments().getString("hiddenAudioChannels")
        assumeTrue(!channels.isNullOrBlank())
        for (channel in requireNotNull(channels).split(',')) {
            require(channel.matches(Regex("[a-zA-Z0-9_]{1,25}")))
            val fixture = try {
                runBlocking { capture(channel) }
            } catch (e: Exception) {
                // HTTP and parser exceptions can include signed request URIs.
                error("Capture failed for $channel (${e.javaClass.simpleName})")
            }
            try {
                replay(fixture, channel)
            } catch (e: Exception) {
                val line = e.stackTrace.firstOrNull { it.fileName == "HiddenAudioLiveTest.kt" }?.lineNumber
                error("Replay failed for $channel at line $line (${e.javaClass.simpleName})")
            }
        }
    }

    private suspend fun capture(channel: String) = withContext(Dispatchers.IO) {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as XtraApp
        val url = app.xtraModule.playerRepository.loadStreamPlaylistUrl(
            app, C.OKHTTP, TwitchApiHelper.getGQLHeaders(app, false), channel, true, null,
            "site", "h264", false, null, null, null, null,
        )
        val client = OkHttpClient()
        fun fetch(uri: Uri) = client.newCall(Request.Builder().url(uri.toString()).build()).execute().use {
            check(it.isSuccessful)
            val source = requireNotNull(it.body).source()
            check(!source.request(4L * 1024 * 1024 + 1))
            source.readByteArray()
        }
        fun parse(uri: Uri, bytes: ByteArray) = TwitchHlsPlaylistParserFactory(lowLatencyEnabled = false)
            .createPlaylistParser().parse(uri, bytes.inputStream())
        val masterUri = Uri.parse(url)
        val bytes = fetch(masterUri)
        val master = parse(masterUri, bytes) as HlsMultivariantPlaylist
        val variant = master.variants.filter {
            it.format.height in 1..1080 && it.format.codecs?.contains("avc1") == true
        }.maxBy { it.format.height }
        val videoUri = variant.url
        val audioUri = master.variants.first {
            it.format.height <= 0 &&
                Util.getCodecsOfType(it.format.codecs, TRACK_TYPE_VIDEO) == null &&
                Util.getCodecsOfType(it.format.codecs, TRACK_TYPE_AUDIO) != null
        }.url
        fun recent(media: HlsMediaPlaylist): Map<Triple<Long, Long, Int>, Uri> {
            check(media.hasProgramDateTime && !media.hasEndTag)
            return media.segments.takeLast(8).associate {
                check(!it.hasGapTag && it.fullSegmentEncryptionKeyUri == null && it.initializationSegment == null)
                Triple(media.startTimeUs + it.relativeStartTimeUs, it.durationUs,
                    media.discontinuitySequence + it.relativeDiscontinuitySequence) to
                    Uri.parse(UriUtil.resolve(media.baseUri, it.url))
            }
        }
        val audioSegments = mutableSetOf<Uri>()
        val videoSegments = mutableSetOf<Uri>()
        val snapshots = List(3) { index ->
            if (index > 0) delay(2_100)
            val pending = async { fetch(audioUri) }
            val video = fetch(videoUri)
            val audio = pending.await()
            val playlist = parse(videoUri, video) as HlsMediaPlaylist
            val v = recent(playlist)
            val a = recent(parse(audioUri, audio) as HlsMediaPlaylist)
            audioSegments.addAll(a.values)
            val aligned = v.filterKeys { it in a }.values.toList()
            check(aligned.size >= 4)
            videoSegments.addAll(aligned.takeLast(4))
            Snapshot(playlist, video.size, audio, aligned.takeLast(4))
        }
        check(snapshots.first().aligned.last() != snapshots.last().aligned.last())
        check(snapshots.zipWithNext().all { (a, b) -> a.aligned.any { it in b.aligned } })
        val audio = async { audioSegments.associateWith(::fetch) }
        val bodies = videoSegments.associateWith(::fetch) + audio.await()
        Log.i("HiddenAudioBench", "channel=$channel height=${variant.format.height} snapshots=${snapshots.size}")
        Fixture(masterUri, master, bytes.size, videoUri, audioUri, snapshots, bodies, audioSegments)
    }

    private class Network(val fixture: Fixture) : DataSource.Factory {
        private val owner = Thread.currentThread()
        lateinit var snapshot: Snapshot
        var manifests = fixture.masterBytes.toLong()
        var refreshes = 0
        var probes = 0L
        var audio = 0L
        var delivery = 0L
        val total get() = manifests + probes + audio + delivery

        override fun createDataSource() = source(false)

        fun source(player: Boolean): DataSource = object : DataSource {
            private lateinit var delegate: ByteArrayDataSource
            override fun addTransferListener(transferListener: TransferListener) = Unit
            override fun open(dataSpec: DataSpec): Long {
                check(Thread.currentThread() === owner)
                val bytes = if (dataSpec.uri == fixture.audioUri) snapshot.audio.also { refreshes++ }
                    else checkNotNull(fixture.bodies[dataSpec.uri])
                delegate = ByteArrayDataSource(bytes)
                return delegate.open(dataSpec)
            }
            override fun getUri(): Uri? = if (::delegate.isInitialized) delegate.uri else null
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                val n = delegate.read(buffer, offset, length)
                if (n > 0) when {
                    player -> delivery += n
                    delegate.uri == fixture.audioUri -> manifests += n
                    delegate.uri in fixture.audioSegments -> audio += n
                    else -> probes += n
                }
                return n
            }
            override fun close() { if (::delegate.isInitialized) delegate.close() }
        }
    }

    private fun replay(fixture: Fixture, label: String) {
        val network = Network(fixture)
        val playlist = HiddenStreamAudioPlaylist(network, Dispatchers.Unconfined)
        val source = playlist.dataSource(network.source(true))
        fun load(uri: Uri, position: Long = 0): ByteArray = try {
            source.open(DataSpec(uri).subrange(position))
            DataSourceUtil.readToEnd(source)
        } finally {
            source.close()
        }
        val recent = fixture.snapshots.flatMap { it.aligned.takeLast(3) }.distinct()
        val signatures = recent.associateWith {
            checkNotNull(TransportStreamAudio.inspect(fixture.bodies.getValue(it))).also { sig -> check(sig.hasVideo) }
        }
        try {
            val first = fixture.snapshots.first()
            playlist.observe(fixture.masterUri, fixture.master)
            playlist.observe(fixture.videoUri, first.video)
            val before = first.aligned.first()
            check(load(before).contentEquals(fixture.bodies.getValue(before)))
            val preceding = network.delivery
            val setup = network.total
            val delivered = mutableMapOf<Uri, ByteArray>()
            val substitutions = mutableSetOf<Uri>()
            val start = SystemClock.elapsedRealtimeNanos()
            val cpu = Debug.threadCpuTimeNanos()
            fixture.snapshots.forEachIndexed { index, snapshot ->
                network.snapshot = snapshot
                network.manifests += snapshot.videoBytes
                if (index == 0) playlist.setHidden(true)
                else playlist.observe(fixture.videoUri, snapshot.video)
                for (uri in snapshot.aligned.takeLast(3)) {
                    if (uri in delivered) continue
                    val previous = network.delivery
                    val bytes = load(uri)
                    if (network.delivery == previous) substitutions += uri
                    delivered[uri] = bytes
                }
            }
            val cpuUs = (Debug.threadCpuTimeNanos() - cpu) / 1000
            val elapsedUs = (SystemClock.elapsedRealtimeNanos() - start) / 1000
            val hidden = network.total
            var filtered = 0
            for ((uri, bytes) in delivered) {
                val signature = checkNotNull(TransportStreamAudio.inspect(bytes))
                check(signature.alignedWith(signatures.getValue(uri)))
                if (uri in substitutions) check(!signature.hasVideo)
                else if (!signature.hasVideo) filtered++
            }
            val last = recent.last()
            playlist.setHidden(false)
            // Resume the same loader at a non-packet boundary, then reopen from zero in foreground.
            val retry = load(last, 193)
            val original = delivered.getValue(last)
            check(retry.contentEquals(original.copyOfRange(193, original.size)))
            val restored = network.total
            for (uri in recent) check(load(uri).contentEquals(fixture.bodies.getValue(uri)))
            val full = network.total - restored
            check(full == recent.sumOf { fixture.bodies.getValue(it).size.toLong() })
            Log.i("HiddenAudioBench", "case=$label segments=${recent.size} substituted=${substitutions.size} filtered=$filtered " +
                "refreshes=${network.refreshes} manifestB=${network.manifests} probeB=${network.probes} audioB=${network.audio} precedingB=$preceding " +
                "hiddenDeliveryB=${hidden - preceding - network.manifests - network.probes - network.audio} " +
                "hiddenTotalB=${hidden - setup} setupB=$setup retryB=${restored - hidden} restoredB=$full totalB=${network.total} " +
                "elapsedUs=$elapsedUs cpuUs=$cpuUs")
            check(substitutions.isNotEmpty())
        } finally {
            playlist.close()
        }
    }
}
