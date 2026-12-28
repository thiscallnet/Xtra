package com.github.andreyasadchy.xtra.player.hls

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.util.UnstableApi
import java.io.IOException
import java.util.BitSet

/** Replaces video in verified muxed fallback segments without changing TS offsets or audio clocks. */
@UnstableApi
internal class HiddenAudioPacketReader {
    private val input = ByteArray(64 * 1024)
    private val videoPids = BitSet(8192)
    private var skipPrefix = 0
    private var position = 0
    private var filtered = 0
    private var available = 0
    private var limit = 0
    private var ended = false

    /** Return the number of bytes to include before the requested offset to recover the TS header. */
    fun reset(offset: Long, retry: Boolean): Int {
        if (!retry) videoPids.clear()
        skipPrefix = (offset % PACKET).toInt()
        position = 0
        filtered = 0
        available = 0
        limit = 0
        ended = false
        return skipPrefix
    }

    fun read(source: DataReader, buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (position == available) {
            if (ended) return C.RESULT_END_OF_INPUT
            // Only a partial packet can remain. Never wait for more network data
            // when the extractor can already consume a complete packet or its suffix.
            if (available < limit) input.copyInto(input, 0, available, limit)
            limit -= available
            position = 0
            filtered = 0
            available = 0
            while (limit < PACKET) {
                val count = source.read(input, limit, input.size - limit)
                if (count == C.RESULT_END_OF_INPUT) {
                    ended = true
                    break
                }
                if (count <= 0) throw IOException("No progress reading hidden audio")
                limit += count
            }
            // Pass a truncated final packet through unchanged, as the original source did.
            available = if (ended) limit else limit - limit % PACKET
            position = skipPrefix.coerceAtMost(available)
            skipPrefix = 0
        }
        val count = minOf(length, available - position)
        if (count == 0) return C.RESULT_END_OF_INPUT
        // Discover PIDs only up to the last packet requested. A retry can start
        // before the end of the network buffer, including inside the current packet.
        while (!ended && filtered < position + count) {
            filterPacket(filtered)
            filtered += PACKET
        }
        input.copyInto(buffer, offset, position, position + count)
        position += count
        return count
    }

    private fun filterPacket(start: Int) {
        fun byte(i: Int) = input[start + i].toInt() and 255
        if (byte(0) != 0x47) return
        val pid = ((byte(1) and 31) shl 8) or byte(2)
        val payload = 4 + if (byte(3) and 32 != 0) 1 + byte(4) else 0
        if (byte(3) and 16 != 0 && byte(1) and 64 != 0 && payload + 4 <= PACKET &&
            byte(payload) == 0 && byte(payload + 1) == 0 && byte(payload + 2) == 1 &&
            byte(payload + 3) in 0xe0..0xef
        ) videoPids.set(pid)
        if (videoPids[pid]) NULL_PACKET.copyInto(input, start)
    }

    private companion object {
        const val PACKET = 188
        val NULL_PACKET = ByteArray(PACKET) { 0xff.toByte() }.apply {
            this[0] = 0x47
            this[1] = 0x1f
            this[3] = 0x10
        }
    }
}
