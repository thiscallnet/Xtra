package com.github.andreyasadchy.xtra.player.hls

import android.net.Uri
import android.net.http.HttpEngine
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.Format
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.UriUtil
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.hls.DefaultHlsExtractorFactory
import androidx.media3.exoplayer.hls.playlist.DefaultHlsPlaylistParserFactory
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.extractor.DefaultExtractorInput
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.player.lowlatency.HttpEngineDataSource
import com.github.andreyasadchy.xtra.player.lowlatency.NativeSegment
import com.github.andreyasadchy.xtra.player.lowlatency.OkHttpDataSource
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.IOException
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

@UnstableApi
@SdkSuppress(minSdkVersion = 34)
class NativeIngestionTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as XtraApp

    private fun withSources(block: (List<DataSource>) -> Unit) {
        val engine = HttpEngine.Builder(app).setEnableHttpCache(HttpEngine.Builder.HTTP_CACHE_DISABLED, 0).build()
        val executor = Executors.newSingleThreadExecutor()
        val client = OkHttpClient()
        fun http() = HttpEngineDataSource.Factory(
            engine, executor, false, false, null, null, null,
        ) { false }.createDataSource()
        val sources = listOf(http(), http(), OkHttpDataSource.Factory(client, null) { false }.createDataSource())
        try {
            block(sources)
        } finally {
            sources.forEach { it.close() }
            engine.shutdown()
            executor.shutdownNow()
            client.connectionPool.evictAll()
        }
    }

    private fun serve(
        bytes: ByteArray,
        declared: Int? = bytes.size,
        jitter: Boolean = false,
        hold: CountDownLatch? = null,
        serverCpuUs: AtomicLong? = null,
        read: (DataSpec) -> Unit,
    ) = ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { server ->
        val worker = thread(isDaemon = true) {
            val startCpu = android.os.Debug.threadCpuTimeNanos()
            try {
                server.accept().use { socket ->
                    socket.soTimeout = 5000
                    val input = socket.getInputStream().bufferedReader()
                    while (!input.readLine().isNullOrEmpty()) { }
                    val out = socket.getOutputStream()
                    val length = declared?.let { "Content-Length: $it\r\n" }.orEmpty()
                    out.write("HTTP/1.1 200 OK\r\n${length}Connection: close\r\n\r\n".toByteArray())
                    if (hold != null) {
                        out.write(bytes[0].toInt())
                        out.flush()
                        hold.await(5, TimeUnit.SECONDS)
                        return@thread
                    }
                    for (at in bytes.indices step 32768) {
                        if (jitter && (at / 32768) % 4 == 2) SystemClock.sleep(8)
                        out.write(bytes, at, minOf(32768, bytes.size - at))
                        out.flush()
                    }
                }
            } catch (_: IOException) {
                // A short consumer or a failed assertion can close the socket early.
            } finally {
                serverCpuUs?.set((android.os.Debug.threadCpuTimeNanos() - startCpu) / 1000)
            }
        }
        try {
            read(DataSpec(Uri.parse("http://127.0.0.1:${server.localPort}/clip.ts")))
        } finally {
            server.close()
            worker.join(5000)
        }
    }

    private fun DataSpec.segment() = buildUpon().setCustomData(NativeSegment).build()

    @Test
    fun onlyMediaStartsReadAheadAndAnAbandonedReadCannotPolluteTheNextLoad() = withSources { sources ->
        val http = sources[1] as HttpEngineDataSource
        val factory = NativeSegment.factory { http }
        val media = factory.createDataSource(androidx.media3.common.C.DATA_TYPE_MEDIA)
        val manifest = factory.createDataSource(androidx.media3.common.C.DATA_TYPE_MANIFEST)
        val hold = CountDownLatch(1)
        serve(byteArrayOf(17, 18), hold = hold) { spec ->
            try {
                media.open(spec)
                assertTrue(http.isReadAheadActive)
                assertEquals(1, media.read(ByteArray(1), 0, 1))
            } finally {
                media.close()
            }
            serve(byteArrayOf(92)) { next ->
                try {
                    manifest.open(next)
                    assertFalse(http.isReadAheadActive)
                    hold.countDown()
                    val data = ByteArray(1)
                    assertEquals(1, manifest.read(data, 0, 1))
                    assertEquals(92, data[0].toInt())
                } finally {
                    manifest.close()
                }
            }
        }
    }

    @Test
    fun mixedReadsUnknownLengthEarlyCloseRangeAndReopen() = withSources { sources ->
        val source = sources[1] as HttpEngineDataSource
        val bytes = ByteArray(170013) { (it * 73).toByte() }
        for (mode in listOf("close", "range", "unknown", "full")) {
            serve(bytes, if (mode == "unknown") null else bytes.size) { spec ->
                val expected = when (mode) {
                    "close" -> bytes.copyOf(1)
                    "range" -> bytes.copyOfRange(51, 125)
                    else -> bytes
                }
                try {
                    source.open(if (mode == "range") spec.segment().subrange(51, 74) else spec.segment())
                    assertEquals(mode != "range", source.isReadAheadActive)
                    val output = ByteArray(expected.size)
                    assertEquals(1, source.read(output, 0, 1))
                    if (mode != "close") {
                        val direct = ByteBuffer.allocateDirect(4096)
                        var at = 1
                        while (at < output.size) {
                            direct.clear()
                            if (mode != "range") direct.limit(minOf(direct.capacity(), output.size - at))
                            val count = source.read(direct)
                            assertTrue(count > 0)
                            direct.flip()
                            direct.get(output, at, count)
                            at += count
                        }
                        assertEquals(-1, source.read(output, 0, 1))
                    }
                    assertArrayEquals(expected, output)
                } finally {
                    source.close()
                }
            }
        }
    }

    @Test
    fun truncatedResponseFailsAndNextRequestStartsClean() = withSources { sources ->
        val source = sources[1]
        val bytes = ByteArray(90000) { it.toByte() }
        for (truncated in listOf(true, false)) {
            serve(bytes, bytes.size + if (truncated) 100 else 0) { spec ->
                try {
                    source.open(spec.segment())
                    val output = ByteArray(4096)
                    var count = 0
                    fun consume() {
                        while (true) {
                            val n = source.read(output, 0, output.size)
                            if (n == -1) return
                            count += n
                        }
                    }
                    if (truncated) assertThrows(IOException::class.java) { consume() }
                    else {
                        consume()
                        assertEquals(bytes.size, count)
                    }
                } finally {
                    source.close()
                }
            }
        }
    }

    // Opt in with -e ingestChannel <login>. Keep the public live sample in memory only.
    @Test
    fun replayLiveTransportWithJitter() {
        val channel = InstrumentationRegistry.getArguments().getString("ingestChannel")
        assumeTrue(!channel.isNullOrEmpty())
        val (format, sample) = runBlocking { capture(requireNotNull(channel)) }
        withSources { sources ->
            val reference = NativeTransportTest().extract(DefaultHlsExtractorFactory(), sample, codecs = format.codecs).first
            // Same bytes, same output sink, no socket or server. Alternate who goes first.
            val replay = NativeTransportTest()
            val expected = reference.data.toByteArray()
            repeat(12) { round ->
                repeat(2) { position ->
                    val native = (round + position) % 2 == 0
                    val factory = if (native) NativeHlsExtractorFactory() else DefaultHlsExtractorFactory()
                    val start = android.os.Debug.threadCpuTimeNanos()
                    val (output, merged) = replay.extract(factory, sample, codecs = format.codecs)
                    val cpuUs = (android.os.Debug.threadCpuTimeNanos() - start) / 1000
                    assertEquals(native, merged > 0)
                    assertEquals(reference.events, output.events)
                    assertArrayEquals(expected, output.data.toByteArray())
                    if (round >= 4) Log.i("IngestTest", "round=$round native=$native extractionCpuUs=$cpuUs")
                }
            }
            val order = listOf(0, 1, 2, 2, 1, 0, 1, 0, 2, 2, 0, 1, 0, 2, 1, 1, 2, 0)
            for ((pass, index) in (listOf(0, 1, 2) + order).withIndex()) {
                val source = sources[index]
                val serverCpu = AtomicLong(-1)
                var processMs = 0L
                serve(sample, jitter = true, serverCpuUs = serverCpu) { spec ->
                    val processStart = android.os.Process.getElapsedCpuTime()
                    try {
                        val start = SystemClock.elapsedRealtimeNanos()
                        val cpu = android.os.Debug.threadCpuTimeNanos()
                        val length = source.open(if (index == 1) spec.segment() else spec)
                        if (source is HttpEngineDataSource) assertEquals(index == 1, source.isReadAheadActive)
                        val input = DefaultExtractorInput(source, 0, length)
                        val extractor = NativeHlsExtractorFactory().createExtractor(
                            spec.uri, format,
                            null, TimestampAdjuster(0), emptyMap(), input, PlayerId.UNSET,
                        ) as NativeTsExtractor
                        val output = NativeTransportTest.Output()
                        extractor.init(output)
                        while (extractor.read(input)) { }
                        val wallUs = (SystemClock.elapsedRealtimeNanos() - start) / 1000
                        val cpuUs = (android.os.Debug.threadCpuTimeNanos() - cpu) / 1000
                        processMs = android.os.Process.getElapsedCpuTime() - processStart
                        assertTrue(output.events.isNotEmpty() && extractor.mergedPackets > 0)
                        assertEquals(reference.events, output.events)
                        assertArrayEquals(reference.data.toByteArray(), output.data.toByteArray())
                        Log.i("IngestTest", "pass=$pass mode=$index wallUs=$wallUs loaderCpuUs=$cpuUs bytes=${sample.size} events=${output.events.size}")
                    } finally {
                        source.close()
                    }
                }
                // Process ticks are coarse. Aggregate by mode after warmup and report server cost separately.
                check(serverCpu.get() >= 0)
                Log.i("IngestTest", "pass=$pass mode=$index processMs=$processMs serverCpuUs=${serverCpu.get()}")
            }
        }
    }

    /** Isolate the compressed sample -> codec boundary. No presentation or audio clock. */
    @Test
    fun decodeLiveAccessUnitsDirectly() {
        val channel = InstrumentationRegistry.getArguments().getString("directCodecChannel")
        assumeTrue(!channel.isNullOrBlank())
        val (variant, segment) = runBlocking { capture(requireNotNull(channel)) }
        val source = segment.inputStream()
        val input = DefaultExtractorInput({ dst, at, n -> source.read(dst, at, minOf(n, 32768)) }, 0, segment.size.toLong())
        val extractor = NativeHlsExtractorFactory().createExtractor(
            Uri.parse("https://example.invalid/capture.ts"), variant, null,
            TimestampAdjuster(0), emptyMap(), input, PlayerId.UNSET,
        ) as NativeTsExtractor
        val video = NativeTransportTest.Output()
        val other = NativeTransportTest.Output()
        var avc: Format? = null
        val track = object : androidx.media3.extractor.TrackOutput by video {
            override fun format(format: Format) {
                check(format.sampleMimeType == "video/avc")
                avc = format
            }
        }
        extractor.init(object : androidx.media3.extractor.ExtractorOutput by other {
            override fun track(id: Int, type: Int) =
                if (type == androidx.media3.common.C.TRACK_TYPE_VIDEO) track else other
        })
        while (extractor.read(input)) Unit
        check(extractor.mergedPackets > 0 && video.events.isNotEmpty())
        val format = requireNotNull(avc)
        val media = android.media.MediaFormat.createVideoFormat("video/avc", format.width, format.height)
        format.initializationData.forEachIndexed { index, bytes ->
            media.setByteBuffer("csd-$index", ByteBuffer.wrap(bytes))
        }
        val bytes = video.data.toByteArray()
        val codec = android.media.MediaCodec.createDecoderByType("video/avc")
        try {
            codec.configure(media, null, null, 0)
            codec.start()
            val info = android.media.MediaCodec.BufferInfo()
            var queued = 0
            val decoded = mutableListOf<Long>()
            val start = SystemClock.elapsedRealtime()
            val cpu = android.os.Debug.threadCpuTimeNanos()
            while (true) {
                check(SystemClock.elapsedRealtime() - start < 15000) { "Decoder stalled" }
                val slot = if (queued <= video.events.size) codec.dequeueInputBuffer(1000) else -1
                if (slot >= 0) {
                    if (queued == video.events.size) {
                        codec.queueInputBuffer(slot, 0, 0, 0, android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    } else {
                        val (pts, size, end) = video.events[queued]
                        requireNotNull(codec.getInputBuffer(slot)).put(bytes, end - size, size)
                        codec.queueInputBuffer(slot, 0, size, pts, 0)
                    }
                    queued++
                }
                val out = codec.dequeueOutputBuffer(info, 1000)
                if (out >= 0) {
                    if (info.size > 0) decoded.add(info.presentationTimeUs)
                    codec.releaseOutputBuffer(out, false)
                    if (info.flags and android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
            val cpuUs = (android.os.Debug.threadCpuTimeNanos() - cpu) / 1000
            Log.i("IngestTest", "direct=${codec.name} input=${video.events.size} output=${decoded.size} wallMs=${SystemClock.elapsedRealtime() - start} feederCpuUs=$cpuUs")
            assertEquals(video.events.map { it.first }.sorted(), decoded.sorted())
        } finally {
            codec.release()
        }
    }

    private suspend fun capture(channel: String): Pair<Format, ByteArray> {
        val url = app.xtraModule.playerRepository.loadStreamPlaylistUrl(
            app, C.OKHTTP, TwitchApiHelper.getGQLHeaders(app, false), channel, true, null,
            "site", "h264", false, null, null, null, null,
        )
        val client = OkHttpClient()
        fun fetch(uri: String): ByteArray = client.newCall(Request.Builder().url(uri).build()).execute().use {
            check(it.isSuccessful) { "Live fixture unavailable (${it.code})" }
            val body = requireNotNull(it.body).source()
            check(!body.request(8L * 1024 * 1024 + 1)) { "Fixture too large" }
            body.readByteArray()
        }
        val parser = DefaultHlsPlaylistParserFactory().createPlaylistParser()
        val master = parser.parse(Uri.parse(url), fetch(url).inputStream()) as HlsMultivariantPlaylist
        val variant = master.variants.filter { it.format.height in 1..1080 && it.format.codecs?.contains("avc1") == true }.maxBy { it.format.height }
        val media = parser.parse(variant.url, fetch(variant.url.toString()).inputStream()) as HlsMediaPlaylist
        val segment = media.segments.last { !it.hasGapTag && it.fullSegmentEncryptionKeyUri == null }
        Log.i("IngestTest", "height=${variant.format.height} fps=${variant.format.frameRate} durationUs=${segment.durationUs}")
        return variant.format to fetch(UriUtil.resolve(media.baseUri, segment.url))
    }
}
