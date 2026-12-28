package com.github.andreyasadchy.xtra.player.hls

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException

@UnstableApi
class HiddenAudioPacketReaderTest {
    private val video = packet(0x47, 0x41, 0, 0x30, 2, 0, 0, 0, 0, 1, 0xe0)
    private val continuation = packet(0x47, 0x01, 0, 0x11)
    private val audio = packet(0x47, 0x41, 1, 0x10, 0, 0, 1, 0xc0)
    private val replacement = packet(0x47, 0x1f, 0xff, 0x10)
    private val reader = HiddenAudioPacketReader()

    @Test
    fun deliversAllAvailablePacketsBeforeAStalledNextRead() {
        val first = video + audio + continuation.copyOf(37)
        var calls = 0
        val upstream = DataReader { target, offset, _ ->
            if (++calls > 1) throw IOException("Stalled next read")
            first.copyInto(target, offset)
            first.size
        }
        val buffer = ByteArray(33_088)
        assertEquals(0, reader.read(upstream, buffer, 0, 0))
        assertEquals(0, calls)
        assertEquals(376, reader.read(upstream, buffer, 0, buffer.size))
        assertEquals(1, calls)
        assertArrayEquals(replacement + audio, buffer.copyOf(376))
        assertThrows(IOException::class.java) { reader.read(upstream, buffer, 0, buffer.size) }
    }

    @Test
    fun bufferedPacketSuffixReturnsWithoutRefilling() {
        val upstream = source(video + audio, 188)
        val buffer = ByteArray(376)
        assertEquals(11, reader.read(upstream, buffer, 0, 11))
        assertEquals(177, reader.read(upstream, buffer, 11, 365))
        assertEquals(188, reader.read(upstream, buffer, 188, 188))
        assertArrayEquals(replacement + audio, buffer)
    }

    @Test
    fun fragmentedReadsPreserveAudioUnknownPacketsAndPartialEofAcrossRefills() {
        val malformed = continuation.clone().apply { this[0] = 0 }
        val partial = video.copyOf(97)
        val bytes = ByteArrayOutputStream()
        val expected = ByteArrayOutputStream()
        repeat(120) {
            bytes.write(video + audio + continuation + malformed)
            expected.write(replacement + audio + replacement + malformed)
        }
        bytes.write(partial)
        expected.write(partial)
        for (chunk in listOf(1, 187, 189, 4_096, 65_536)) {
            reader.reset(0, retry = false)
            assertArrayEquals(expected.toByteArray(), drain(source(bytes.toByteArray(), chunk)))
        }
    }

    @Test
    fun unalignedRetryKeepsDiscoveredVideoPidUntilTheNextSegment() {
        val prefix = ByteArray(188 + 45)
        val upstream = source(video + continuation + audio, 1024)
        assertEquals(prefix.size, reader.read(upstream, prefix, 0, prefix.size))
        assertEquals(45, reader.reset(prefix.size.toLong(), retry = true))
        val suffix = drain(source(continuation + audio, 101))
        assertArrayEquals(replacement + replacement + audio, prefix + suffix)
        reader.reset(0, retry = false)
        assertArrayEquals(continuation, drain(source(continuation, 188)))
    }

    @Test
    fun truncatedRetryInsideSkippedPrefixDoesNotReturnZero() {
        reader.reset(77, retry = true)
        assertArrayEquals(ByteArray(0), drain(source(audio.copyOf(47), 13)))
    }

    @Test
    fun brokenUpstreamCannotCauseASpin() {
        assertThrows(IOException::class.java) {
            reader.read(DataReader { _, _, _ -> 0 }, ByteArray(1), 0, 1)
        }
    }

    private fun drain(upstream: DataReader): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(503)
        while (true) {
            val count = reader.read(upstream, buffer, 1, buffer.size - 1)
            if (count == C.RESULT_END_OF_INPUT) return output.toByteArray()
            assertTrue(count > 0)
            output.write(buffer, 1, count)
        }
    }

    private fun source(bytes: ByteArray, chunk: Int): DataReader {
        val stream = bytes.inputStream()
        return DataReader { target, offset, length -> stream.read(target, offset, minOf(length, chunk)) }
    }

    private fun packet(vararg header: Int) = ByteArray(188) { header.getOrElse(it) { 0xff }.toByte() }
}
