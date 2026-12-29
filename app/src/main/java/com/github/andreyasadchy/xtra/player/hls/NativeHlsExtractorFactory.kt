package com.github.andreyasadchy.xtra.player.hls

import android.net.Uri
import android.util.Log
import androidx.annotation.Keep
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.hls.DefaultHlsExtractorFactory
import androidx.media3.exoplayer.hls.HlsExtractorFactory
import androidx.media3.exoplayer.hls.HlsMediaChunkExtractor
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ForwardingExtractorInput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.PesReader
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.extractor.ts.TsPayloadReader
import com.github.andreyasadchy.xtra.BuildConfig
import java.io.EOFException

private const val PACKET = 188
// One full 32 KiB HttpEngine read plus any partial packet from the last read.
private const val BATCH = 176

@Keep
internal object NativeTransport {
    val available by lazy {
        try {
            System.loadLibrary("xtra_ts")
            // Resolve the JNI symbol before handing the input to our reader.
            compactBytes(ByteArray(0), 0, 0, ByteArray(0)) == -1
        } catch (_: LinkageError) {
            Log.w("XtraNative", "Transport library unavailable, using Media3")
            false
        }
    }

    external fun compactBytes(bytes: ByteArray, packets: Int, pid: Int, runs: ByteArray, directPes: Boolean = false): Int
}

/** Use the app's normal HLS loader, playlist state, tracks, timestamps and decoder lifecycle. */
@UnstableApi
internal class NativeHlsExtractorFactory(
    private val fallback: DefaultHlsExtractorFactory = DefaultHlsExtractorFactory(),
    private val directPes: Boolean = false,
) : HlsExtractorFactory by fallback {
    override fun createExtractor(
        uri: Uri,
        format: Format,
        muxedCaptionFormats: List<Format>?,
        timestampAdjuster: TimestampAdjuster,
        responseHeaders: Map<String, List<String>>,
        sniffingExtractorInput: ExtractorInput,
        playerId: PlayerId,
    ): HlsMediaChunkExtractor {
        val codecs = format.codecs
        // A direct media playlist has no master CODECS attribute. Let the PMT identify
        // AVC in this case and keep all audio readers enabled, as Media3 does.
        val candidate = codecs.isNullOrEmpty() || MimeTypes.containsCodecsCorrespondingToMimeType(codecs, MimeTypes.VIDEO_H264)
        val useTransport = format.drmInitData == null && format.roleFlags and C.ROLE_FLAG_TRICK_PLAY == 0 &&
            candidate && NativeTransport.available && alignedTransport(sniffingExtractorInput)
        if (BuildConfig.PERF_DIAGNOSTICS) {
            Log.i("XtraNative", "TS reader=$useTransport declaredCodecs=${!codecs.isNullOrEmpty()} avcCandidate=$candidate")
        }
        if (useTransport) {
            val captions = muxedCaptionFormats ?: listOf(
                Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_CEA608).build(),
            )
            var flags = DefaultTsPayloadReaderFactory.FLAG_IGNORE_SPLICE_INFO_STREAM
            if (muxedCaptionFormats != null) flags = flags or DefaultTsPayloadReaderFactory.FLAG_OVERRIDE_CAPTION_DESCRIPTORS
            if (!codecs.isNullOrEmpty() && !MimeTypes.containsCodecsCorrespondingToMimeType(codecs, MimeTypes.AUDIO_AAC)) {
                flags = flags or DefaultTsPayloadReaderFactory.FLAG_IGNORE_AAC_STREAM
            }
            return NativeTsExtractor(timestampAdjuster, DefaultTsPayloadReaderFactory(flags, captions), directPes)
        }
        return fallback.createExtractor(uri, format, muxedCaptionFormats, timestampAdjuster, responseHeaders, sniffingExtractorInput, playerId)
    }

    private fun alignedTransport(input: ExtractorInput): Boolean {
        val probe = ByteArray(PACKET * 5)
        return try {
            input.peekFully(probe, 0, probe.size)
            (0 until 5).all { probe[it * PACKET] == 0x47.toByte() }
        } catch (_: EOFException) {
            false
        } finally {
            input.resetPeekPosition()
        }
    }
}

/**
 * Discover the PID through Media3's PMT routing, never from a channel-specific constant.
 * Only plain AVC continuations and opt-in PES starts bypass the TS loop. The very same PesReader
 * receives both paths, so split NAL units, captions and the timestamp adjuster stay intact.
 */
@UnstableApi
internal class NativeTsExtractor(
    adjuster: TimestampAdjuster,
    delegate: DefaultTsPayloadReaderFactory,
    private val directPes: Boolean = false,
) : HlsMediaChunkExtractor {
    private val bytes = ByteArray(PACKET * BATCH)
    private val payload = ParsableByteArray(bytes)
    private val runs = ByteArray(BATCH)
    private val position = PositionHolder()
    private var video: PesReader? = null
    private var videoPid = -1
    private var offset = 0
    private var pending = 0
    private var passthrough = false
    private var avcDeclared = false
    internal var stockOnly = false
        private set
    private var packetInput: PacketInput? = null
    var mergedPackets = 0L
        private set
    var directStarts = 0L
        private set
    var directSingles = 0L
        private set

    private val readers = object : TsPayloadReader.Factory by delegate {
        override fun createPayloadReader(streamType: Int, esInfo: TsPayloadReader.EsInfo): TsPayloadReader? {
            val reader = delegate.createPayloadReader(streamType, esInfo)
            if (streamType != TsExtractor.TS_STREAM_TYPE_H264 || reader !is PesReader) return reader
            avcDeclared = true
            return object : TsPayloadReader by reader {
                override fun consume(data: ParsableByteArray, flags: Int) {
                    if (video == null) {
                        video = reader
                        if (!passthrough) {
                            videoPid = ((bytes[offset + 1].toInt() and 31) shl 8) or (bytes[offset + 2].toInt() and 255)
                        }
                    }
                    reader.consume(data, flags)
                }
            }
        }
    }

    private val ts = TsExtractor(
        TsExtractor.MODE_HLS, 0, DefaultSubtitleParserFactory(), adjuster, readers, TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES,
    )

    override fun init(extractorOutput: ExtractorOutput) {
        ts.init(object : ExtractorOutput by extractorOutput {
            override fun endTracks() {
                // A direct playlist may omit CODECS. Once the PMT proves there's
                // no AVC track, retire the staging buffer for all future reads.
                stockOnly = !avcDeclared
                extractorOutput.endTracks()
            }
        })
    }
    override fun isReusable() = true
    override fun isPackedAudioExtractor() = false
    override fun recreate(): HlsMediaChunkExtractor = error("Reusable TS extractor")
    override fun onTruncatedSegmentParsed() {
        pending = 0
        packetInput = null
        passthrough = true
        video?.seek()
    }

    override fun read(input: ExtractorInput): Boolean {
        if (passthrough) return readStock(input)
        if (stockOnly) {
            if (pending > 0) return handOff(input, pending)
            packetInput = null
            passthrough = true
            return readStock(input)
        }
        // A short network read can end anywhere. Keep only the incomplete tail
        // between reads instead of filling and copying ExtractorInput's peek buffer.
        val read = input.read(bytes, pending, bytes.size - pending)
        if (read == C.RESULT_END_OF_INPUT) {
            packetInput = null
            return if (pending == 0) readStock(input) else handOff(input, pending)
        }
        val length = pending + read
        val count = length / PACKET
        if (count == 0) {
            pending = length
            return true
        }
        val avc = video
        val merged = if (avc != null) {
            if (directPes && count == 1) {
                // No compaction possible. Handle only simple headers without entering JNI.
                if (bytes[0] != 0x47.toByte()) return handOff(input, length)
                val pid = ((bytes[1].toInt() and 0xbf) shl 8) or (bytes[2].toInt() and 255)
                runs[0] = if (videoPid in 16..8190 && pid == videoPid && bytes[3].toInt() and 0xf0 == 0x10) 1 else 0
                0
            } else NativeTransport.compactBytes(bytes, count, videoPid, runs, directPes)
        } else if ((0 until count).any { bytes[it * PACKET] != 0x47.toByte() }) -1 else 0
        if (merged < 0) return handOff(input, length)
        val packet = packetInput?.takeIf { it.source === input } ?: PacketInput(input).also { packetInput = it }
        var index = 0
        while (index < count) {
            offset = index * PACKET
            val run = runs[index].toInt() and 0xff
            if (run > 0 && avc != null) {
                var start = offset + 4
                var flags = 0
                if (directPes && bytes[offset + 1].toInt() and 0x40 != 0) {
                    directStarts++
                    flags = TsPayloadReader.FLAG_PAYLOAD_UNIT_START_INDICATOR
                    // The native scan admits only non-empty adaptation fields
                    // with payload and preserves the first header of every run.
                    if (bytes[offset + 3].toInt() and 0x20 != 0) {
                        start += 1 + (bytes[offset + 4].toInt() and 255)
                        if (bytes[offset + 5].toInt() and 0x40 != 0) {
                            flags = flags or TsPayloadReader.FLAG_RANDOM_ACCESS_INDICATOR
                        }
                    }
                }
                if (run == 1) directSingles++
                payload.reset(bytes, offset + 4 + run * (PACKET - 4))
                payload.position = start
                avc.consume(payload, flags)
                index += run
            } else {
                ts.read(packet, position)
                index++
            }
        }
        pending = length - count * PACKET
        if (pending > 0) bytes.copyInto(bytes, 0, count * PACKET, length)
        if (merged > 0) {
            if (BuildConfig.PERF_DIAGNOSTICS && mergedPackets == 0L) Log.i("XtraNative", "AVC transport batching active")
            mergedPackets += merged
        }
        return true
    }

    // A malformed batch is still byte-for-byte intact. Drain it through the
    // original parser before letting that parser continue at the live input.
    private fun handOff(input: ExtractorInput, length: Int): Boolean {
        passthrough = true
        packetInput = null
        pending = 0
        var cursor = 0
        val prefix = object : ForwardingExtractorInput(input) {
            override fun read(buffer: ByteArray, targetOffset: Int, requested: Int): Int {
                if (cursor == length) return input.read(buffer, targetOffset, requested)
                val size = minOf(requested, length - cursor)
                bytes.copyInto(buffer, targetOffset, cursor, cursor + size)
                cursor += size
                return size
            }
        }
        while (cursor < length) if (!readStock(prefix)) return false
        return true
    }

    private fun readStock(input: ExtractorInput): Boolean {
        if (ts.read(input, position) == Extractor.RESULT_CONTINUE) return true
        // TsExtractor only flushes concrete PesReaders. Flush the wrapped AVC reader too.
        video?.let {
            if (it.canConsumeSynthesizedEmptyPusi(true)) {
                it.consume(ParsableByteArray(), TsPayloadReader.FLAG_PAYLOAD_UNIT_START_INDICATOR)
            }
        }
        return false
    }

    // Constrain the stock reader's lookahead to a single intact packet.
    private inner class PacketInput(val source: ExtractorInput) : ForwardingExtractorInput(source) {
        override fun read(buffer: ByteArray, targetOffset: Int, length: Int): Int {
            check(length >= PACKET)
            bytes.copyInto(buffer, targetOffset, offset, offset + PACKET)
            return PACKET
        }
    }
}
