package com.github.andreyasadchy.xtra.player.hls

import android.net.Uri
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.hls.DefaultHlsExtractorFactory
import androidx.media3.exoplayer.hls.HlsExtractorFactory
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

@UnstableApi
class NativeTransportTest {
    private val format = Format.Builder().setCodecs("avc1.42C00A").build()

    @Test
    fun fullNetworkBatchPreservesUnsignedRunLengthAndTail() {
        val packets = 176
        val data = ByteArray(188 * packets + 17) { 42 }
        repeat(packets) { i ->
            byteArrayOf(0x47, 1, 1, 0x10).copyInto(data, i * 188)
            data.fill(i.toByte(), i * 188 + 4, (i + 1) * 188)
        }
        val runs = ByteArray(packets)
        assertTrue(NativeTransport.available)
        assertEquals(175, NativeTransport.compactBytes(data, packets, 257, runs))
        assertEquals(176, runs[0].toInt() and 0xff)
        repeat(packets) { i ->
            assertArrayEquals(ByteArray(184) { i.toByte() }, data.copyOfRange(4 + i * 184, 4 + (i + 1) * 184))
        }
        assertArrayEquals(ByteArray(17) { 42 }, data.copyOfRange(packets * 188, data.size))
    }

    @Test
    fun rejectsInvalidLengthsAndSyncBeforeChangingInput() {
        assertTrue(NativeTransport.available)
        val data = fixture().also { it[it.lastIndex - 187] = 0 }
        val original = data.copyOf()
        val runs = ByteArray(128)
        for (count in listOf(-1, 0, data.size / 188, data.size / 188 + 1, Int.MAX_VALUE)) {
            assertEquals(-1, NativeTransport.compactBytes(data, count, 481, runs))
        }
        assertEquals(-1, NativeTransport.compactBytes(data, 10, 481, ByteArray(9)))
        assertArrayEquals(original, data)
    }

    @Test
    fun nativeAndStockEmitIdenticalVideoAcrossFragmentedReads() {
        val bytes = fixture()
        val reference = extract(DefaultHlsExtractorFactory(), bytes)
        assertTrue(reference.first.events.isNotEmpty())
        for (limit in listOf(7, 188, 379, 4096, 32768)) {
            val (output, merged) = extract(NativeHlsExtractorFactory(), bytes, limit)
            assertEquals(reference.first.events, output.events)
            assertArrayEquals(reference.first.data.toByteArray(), output.data.toByteArray())
            if (limit >= 4096) assertTrue(merged > 0)
        }
    }

    @Test
    fun lostSyncAndTruncatedLastPacketKeepAllDecodableSamples() {
        val ts = fixture()
        val split = 20 * 188
        val shifted = ts.copyOfRange(0, split) + byteArrayOf(0) + ts.copyOfRange(split, ts.size)
        for (input in listOf(shifted, ts.copyOf(ts.size - 21))) {
            val (stock, _) = extract(DefaultHlsExtractorFactory(), input)
            val (native, merged) = extract(NativeHlsExtractorFactory(), input, limit = 7 * 188)
            assertTrue(merged > 0)
            assertEquals(stock.events, native.events)
            assertArrayEquals(stock.data.toByteArray(), native.data.toByteArray())
        }
    }

    @Test
    fun batchesNeverCrossAnotherTrackOrAdaptationField() {
        val data = ByteArray(188 * 12)
        repeat(12) { i ->
            val start = i * 188
            data[start] = 0x47
            data[start + 1] = 1
            data[start + 2] = if (i == 3) 2 else 1
            data[start + 3] = if (i == 7) 0x30 else 0x10
            data.fill(i.toByte(), start + 4, start + 188)
        }
        data[10 * 188 + 1] = 0x41
        val original = data.copyOf()
        val runs = ByteArray(12)
        assertTrue(NativeTransport.available)
        assertEquals(5, NativeTransport.compactBytes(data, 12, 257, runs))
        assertArrayEquals(byteArrayOf(3, 0, 0, 0, 3, 0, 0, 0, 2, 0, 0, 0), runs)
        for (i in listOf(3, 7, 10, 11)) {
            val range = i * 188 until (i + 1) * 188
            assertArrayEquals(original.sliceArray(range), data.sliceArray(range))
        }
    }

    @Test
    fun directMediaPlaylistDiscoversAvcFromProgramMap() {
        val bytes = fixture()
        val (stock, _) = extract(DefaultHlsExtractorFactory(), bytes, codecs = null)
        val (native, merged) = extract(NativeHlsExtractorFactory(), bytes, limit = 4096, codecs = null)
        assertTrue(merged > 0)
        assertEquals(stock.events, native.events)
        assertArrayEquals(stock.data.toByteArray(), native.data.toByteArray())
    }

    @Test
    fun audioOnlyProgramMapRetiresNativeStagingEvenWithAPartialPacket() {
        val bytes = fixture().also {
            "02b0120001c10000e1e1f0000fe1e1f000d51ae164".chunked(2).map { octet -> octet.toInt(16).toByte() }
                .toByteArray().copyInto(it, 188 + 5)
        }
        val reader = bytes.inputStream()
        val input = DefaultExtractorInput({ dst, at, n -> reader.read(dst, at, minOf(n, 379)) }, 0, bytes.size.toLong())
        val extractor = NativeHlsExtractorFactory().createExtractor(
            Uri.parse("https://example.invalid/audio.ts"), Format.Builder().build(),
            null, TimestampAdjuster(0), emptyMap(), input, PlayerId.UNSET,
        ) as NativeTsExtractor
        extractor.init(Output())
        assertTrue(extractor.read(input))
        assertTrue(extractor.stockOnly)
        while (extractor.read(input)) Unit
        assertEquals(bytes.size.toLong(), input.position)
        assertEquals(0L, extractor.mergedPackets)
    }

    @Test
    fun otherCodecsUseMedia3() {
        val (_, merged) = extract(NativeHlsExtractorFactory(), fixture(), codecs = "hvc1")
        assertEquals(-1L, merged)
    }

    internal fun extract(factory: HlsExtractorFactory, bytes: ByteArray, limit: Int = 32768, codecs: String? = format.codecs): Pair<Output, Long> {
        val source = bytes.inputStream()
        val input = DefaultExtractorInput({ dst, at, n -> source.read(dst, at, minOf(n, limit)) }, 0, bytes.size.toLong())
        val extractor = factory.createExtractor(
            Uri.parse("https://example.invalid/video.ts"), format.buildUpon().setCodecs(codecs).build(),
            null, TimestampAdjuster(0), emptyMap(), input, PlayerId.UNSET,
        )
        val output = Output()
        extractor.init(output)
        var reads = 0
        while (extractor.read(input)) check(++reads <= bytes.size)
        return output to ((extractor as? NativeTsExtractor)?.mergedPackets ?: -1L)
    }

    // One PAT, one PMT, and a 64x64 black AVC sequence with filler NALs on PID 481.
    private fun fixture(): ByteArray {
        val out = ByteArrayOutputStream()
        fun packet(header: String, payload: String = "") {
            val data = (header + payload).chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            out.write(data)
            repeat(188 - data.size) { out.write(255) }
        }
        packet("47400010", "0000b00d0001c100000001f0002ab104b2")
        packet("47500010", "0002b0120001c10000e1e1f0001be1e1f000763c6ceb")
        packet("4741e110", "000001e0000080800521000100010000000109f0000000016742c00ada109b0110000003001000000303c0f1226a0000000168ce0fc80000016588843a2628000902c9c9c9d75d75d75d75d75d75e00000010c")
        repeat(30) { packet("4701e1" + (16 + (it + 1) % 16).toString(16)) }
        packet("4741e11f", "000001e0000080800521000117710000000109f000000001419a203682300000010c")
        packet("4741e110", "000001e000008080052100012ee10000000109f000000001419a403a8230")
        return out.toByteArray()
    }

    internal class Output : ExtractorOutput, TrackOutput {
        val data = ByteArrayOutputStream()
        val events = mutableListOf<Triple<Long, Int, Int>>()
        override fun track(id: Int, type: Int) = this
        override fun endTracks() = Unit
        override fun seekMap(seekMap: SeekMap) = Unit
        override fun format(format: Format) = Unit
        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int =
            error("Unexpected direct read")
        override fun sampleData(source: ParsableByteArray, length: Int, sampleDataPart: Int) {
            data.write(source.data, source.position, length)
            source.skipBytes(length)
        }
        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
            events += Triple(timeUs, size, data.size() - offset)
        }
    }
}
