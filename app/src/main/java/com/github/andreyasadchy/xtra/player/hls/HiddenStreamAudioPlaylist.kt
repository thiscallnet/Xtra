package com.github.andreyasadchy.xtra.player.hls

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UriUtil
import androidx.media3.common.util.Util
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylist
import com.github.andreyasadchy.xtra.BuildConfig
import com.github.andreyasadchy.xtra.util.m3u8.TwitchVaftDetector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException

/** Substitutes already downloaded, aligned audio TS segments without changing the HLS track. */
@androidx.media3.common.util.UnstableApi
class HiddenStreamAudioPlaylist(
    private val network: DataSource.Factory,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private data class Audio(val bytes: ByteArray, val signature: TransportStreamAudio.Signature)
    private data class Time(val epochUs: Long, val durationUs: Long, val discontinuity: Int)
    private data class Boundary(val uri: String, val time: Time, val sequence: Long)
    private data class Route(val video: Uri, val audio: Uri, val discontinuity: Int)
    private data class Window(val route: Route, val segments: List<Boundary>, val part: Boundary?, val generation: Long) {
        val targets = segments.takeLast(3) + listOfNotNull(part)
    }
    // A loader can trail the live edge by more than one playlist refresh.
    private val ready = LinkedHashMap<Boundary, Audio>()
    private var verifiedGeneration: Long? = null
    private var lastMediaUri: String? = null

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val changes = Channel<Unit>(Channel.CONFLATED)
    private val formats = HashMap<String, Format>()
    private var audioUri: Uri? = null
    private var audioCodec: String? = null
    private var window: Window? = null
    private var generation = 0L
    private var primed: Route? = null
    private val suppressed = LinkedHashSet<Uri>()
    private var closed = false
    @Volatile var hidden = false
        private set
    // Once a gap has entered this source's video queue, video must not gate its audio clock.
    @Volatile var videoMayBeAbsent = false
        private set
    // Keep the muxed fallback's network cushion. While serving verified local bytes,
    // a shorter queue lets the original video track return without draining 8?10 s of audio.
    @Volatile private var servingCachedAudio = false

    val bufferedAudioLimitUs: Long?
        @Synchronized get() {
            if (!hidden || !videoMayBeAbsent) return null
            val current = window ?: return 8_000_000L
            val edge = current.segments.last()
            val previous = current.segments.getOrNull(current.segments.lastIndex - 1)
            // Twitch advertises the next video before its audio EXTINF exists. A playlist
            // refresh can also move the edge one segment ahead of the audio worker.
            // Defer loading only while we have a recent match and two seconds in reserve.
            // Never wait on the loader thread or use unconfirmed audio.
            if (current.part != null && (edge in ready || previous in ready)) {
                val next = when (lastMediaUri) {
                    current.part.uri -> null
                    edge.uri -> current.part
                    previous?.uri -> edge
                    else -> return 3_000_000L
                }
                return if (next in ready) 3_000_000L else 2_000_000L
            }
            return if (servingCachedAudio || edge in ready) 3_000_000L else 8_000_000L
        }

    private var worker: Job? = null

    @Synchronized
    fun setHidden(value: Boolean) {
        if (closed || value == hidden) return
        hidden = value
        servingCachedAudio = false
        worker?.cancel()
        ready.clear()
        verifiedGeneration = null
        worker = if (value) scope.launch {
            val session = Session()
            var pending = false
            while (isActive) {
                if (!pending) changes.receive()
                pending = false
                val current = synchronized(this@HiddenStreamAudioPlaylist) { window?.takeIf { it.route == primed } } ?: continue
                try {
                    if (session.refresh(current)) {
                        // Retry a lagging edge once, unless a newer playlist is already available.
                        pending = withTimeoutOrNull(1_000L) { changes.receive() } != null
                        if (!pending && synchronized(this@HiddenStreamAudioPlaylist) { window === current }) {
                            session.refresh(current)
                        }
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    log("audio_unavailable")
                    delay(4_000L)
                }
            }
        } else null
        if (value) changes.trySend(Unit)
        log(if (value) "hidden" else "restore_video")
    }

    @Synchronized
    fun observe(uri: Uri, playlist: HlsPlaylist, twitchPrefetch: Boolean = false) {
        if (closed) return
        if (playlist is HlsMultivariantPlaylist) {
            formats.clear()
            playlist.variants.forEach { formats[it.url.toString()] = it.format }
            val audio = playlist.variants.firstOrNull {
                it.format.height <= 0 && Util.getCodecsOfType(it.format.codecs, C.TRACK_TYPE_VIDEO) == null &&
                    Util.getCodecsOfType(it.format.codecs, C.TRACK_TYPE_AUDIO) != null
            }
            audioUri = audio?.url
            audioCodec = audio?.format?.let { Util.getCodecsOfType(it.codecs, C.TRACK_TYPE_AUDIO) }
            generation++
            window = null
            primed = null
            resetAudio()
        } else if (playlist is HlsMediaPlaylist) {
            val format = formats[uri.toString()] ?: return
            if (format.height <= 0) return
            val previous = window
            val next = videoWindow(uri, playlist, format, twitchPrefetch)
            if (next == previous) return
            // A reconnect or a detour through an interstitial may reuse both URL and discontinuity.
            val reset = previous == null || next == null || previous.route != next.route ||
                next.segments.last().sequence < previous.segments.last().sequence ||
                next.segments.last().time.epochUs < previous.segments.last().time.epochUs ||
                previous.segments.none { old -> next.segments.any { it == old } }
            if (reset) {
                generation++
                primed = null
                resetAudio()
            }
            window = if (reset) next?.copy(generation = generation) else next
            if (hidden && next != null && primed != null) changes.trySend(Unit)
        }
    }

    private fun resetAudio() {
        servingCachedAudio = false
        ready.clear()
        verifiedGeneration = null
        lastMediaUri = null
    }

    private fun videoWindow(uri: Uri, playlist: HlsMediaPlaylist, format: Format, twitchPrefetch: Boolean): Window? {
        val audio = audioUri ?: return null
        if (!playlist.hasProgramDateTime || playlist.hasEndTag || TwitchVaftDetector.requiresVaft(playlist) ||
            audioCodec == null || Util.getCodecsOfType(format.codecs, C.TRACK_TYPE_AUDIO) != audioCodec
        ) return null
        val last = playlist.segments.lastOrNull() ?: return null
        if (!clearSegment(last)) return null
        val disc = playlist.discontinuitySequence + last.relativeDiscontinuitySequence
        val segments = buildList {
            for (index in playlist.segments.indices.reversed()) {
                val segment = playlist.segments[index]
                if (segment.relativeDiscontinuitySequence != last.relativeDiscontinuitySequence) break
                if (clearSegment(segment)) add(boundary(playlist, segment, index))
                if (size == 32) break
            }
        }.asReversed()
        // Only Twitch's synthetic whole-segment hint can become a completed audio EXTINF.
        val part = playlist.trailingParts.singleOrNull()?.takeIf {
            twitchPrefetch && clearSegment(it) && it.relativeDiscontinuitySequence == last.relativeDiscontinuitySequence
        }?.let { boundary(playlist, it, playlist.segments.size) }
        return Window(Route(uri, audio, disc), segments, part, generation)
    }

    @Synchronized
    private fun isCurrent(current: Window) = hidden && generation == current.generation && primed == current.route

    // A new route needs a muxed segment in the actual player before we can omit its video.
    @Synchronized
    private fun loadedVideo(uri: Uri, openedGeneration: Long) {
        val current = window ?: return
        if (openedGeneration != generation || primed == current.route) return
        val url = uri.toString()
        if (current.segments.none { it.uri == url } && current.part?.uri != url) return
        primed = current.route
        if (hidden) changes.trySend(Unit)
    }

    @Synchronized
    fun wasVideoSuppressed(uri: Uri): Boolean = uri in suppressed

    @Synchronized
    private fun recordLoad(uri: Uri, omitted: Boolean) {
        if (closed) return
        val key = uri.toString()
        if (window?.let { it.part?.uri == key || it.segments.any { segment -> segment.uri == key } } == true) {
            lastMediaUri = key
        }
        suppressed.remove(uri)
        if (omitted) {
            suppressed.add(uri)
            if (suppressed.size > 64) suppressed.remove(suppressed.first())
        }
    }

    private inner class Session {
        private var activeGeneration = -1L
        private var previousAudio = emptyList<Boundary>()
        private var proof: TransportStreamAudio.Signature? = null
        private var failed: String? = null
        private var incompatible = false
        private val cached = LinkedHashMap<Boundary, Audio?>()

        private suspend fun audio(boundary: Boundary): Audio? {
            if (boundary in cached) return cached[boundary]
            val bytes = read(Uri.parse(boundary.uri), 256 * 1024)
            val audio = TransportStreamAudio.inspect(bytes)?.takeUnless { it.hasVideo }?.let { Audio(bytes, it) }
            cached[boundary] = audio
            if (cached.size > 8) cached.remove(cached.keys.first())
            return audio
        }

        private fun resetProof() {
            proof = null
            failed = null
            incompatible = false
            cached.clear()
            previousAudio = emptyList()
        }

        suspend fun refresh(current: Window): Boolean {
            if (current.generation != activeGeneration) {
                activeGeneration = current.generation
                resetProof()
            }
            if (incompatible || !isCurrent(current)) return false
            val uri = current.route.audio
            val bytes = read(uri, 512 * 1024)
            val playlist = TwitchHlsPlaylistParserFactory(lowLatencyEnabled = false).createPlaylistParser()
                .parse(uri, ByteArrayInputStream(bytes)) as? HlsMediaPlaylist ?: return false
            if (!playlist.hasProgramDateTime || playlist.hasEndTag || TwitchVaftDetector.requiresVaft(playlist)) return false
            val audioWindow = boundaries(playlist).takeLast(32)
            if (audioWindow.isEmpty()) return false
            // Audio can reconnect independently. Compare its own sequence and clock, not the
            // video sequence, which may have a different base on some renditions.
            if (previousAudio.isNotEmpty() && (
                    audioWindow.last().sequence < previousAudio.last().sequence ||
                        audioWindow.last().time.epochUs < previousAudio.last().time.epochUs ||
                        previousAudio.none { it in audioWindow }
                    )
            ) {
                val context = currentCoroutineContext()
                synchronized(this@HiddenStreamAudioPlaylist) {
                    context.ensureActive()
                    if (!isCurrent(current)) return false
                    verifiedGeneration = null
                    servingCachedAudio = false
                    ready.clear()
                }
                resetProof()
            }
            previousAudio = audioWindow
            val available = audioWindow.associateBy { it.time }
            // Include the next requested boundaries for players running behind (e.g. after a stall).
            val last = synchronized(this@HiddenStreamAudioPlaylist) { lastMediaUri }
            val index = current.segments.indexOfLast { it.uri == last }
            val upcoming = if (index >= 0) current.segments.drop(index + 1).take(3) else emptyList()
            val matches = (current.targets + upcoming).distinct().sortedBy { it.sequence }.mapNotNull { target ->
                val candidate = available[target.time] ?: return@mapNotNull null
                if (target == current.part && target.sequence != candidate.sequence) return@mapNotNull null
                target to candidate
            }
            val lagging = playlist.endTimeUs < current.targets.last().time.let { it.epochUs + it.durationUs }
            if (proof == null) {
                val (video, candidate) = matches.lastOrNull { it.first != current.part && it.first in current.targets } ?: return lagging
                if (video.uri == failed || !isCurrent(current)) return false
                val sample = audio(candidate) ?: return false
                if (!isCurrent(current)) return false
                val signature = TransportStreamAudio.inspect(read(Uri.parse(video.uri), 4 * 1024 * 1024))
                if (signature == null || !signature.hasVideo || !signature.alignedWith(sample.signature)) {
                    incompatible = failed != null
                    failed = video.uri
                    log(if (incompatible) "incompatible_audio" else "retry_audio_probe")
                    return false
                }
                proof = signature
                log("audio_verified")
            }
            val verified = checkNotNull(proof)
            val next = mutableMapOf<Boundary, Audio>()
            for ((target, candidate) in matches.asReversed()) {
                if (!isCurrent(current)) return false
                if (synchronized(this@HiddenStreamAudioPlaylist) { target in ready }) continue
                val audio = try {
                    audio(candidate) ?: continue
                } catch (error: IOException) {
                    // A stale backfill must not discard newer, usable audio.
                    if (next.isEmpty()) throw error
                    break
                }
                if (verified.pid == audio.signature.pid && verified.config == audio.signature.config) {
                    next[target] = audio
                }
            }
            val context = currentCoroutineContext()
            synchronized(this@HiddenStreamAudioPlaylist) {
                context.ensureActive()
                if (isCurrent(current)) {
                    verifiedGeneration = current.generation
                    // A newer overlapping video playlist may have arrived while the probe ran.
                    val latest = checkNotNull(window)
                    for ((boundary, audio) in next) {
                        if (boundary == latest.part || boundary in latest.segments) ready[boundary] = audio
                    }
                    while (ready.size > 32) ready.remove(ready.keys.first())
                    if (BuildConfig.DEBUG) Log.d("HiddenStreamAudio", "event=ready matched=${next.size} cached=${ready.size}")
                }
            }
            return lagging
        }
    }

    private fun clearSegment(segment: HlsMediaPlaylist.SegmentBase): Boolean =
        segment.initializationSegment == null && segment.drmInitData == null &&
            segment.fullSegmentEncryptionKeyUri == null && !segment.hasGapTag &&
            segment.byteRangeOffset == 0L && segment.byteRangeLength == C.LENGTH_UNSET.toLong()

    private fun boundary(playlist: HlsMediaPlaylist, segment: HlsMediaPlaylist.SegmentBase, index: Int) =
        Boundary(UriUtil.resolve(playlist.baseUri, segment.url),
            Time(playlist.startTimeUs + segment.relativeStartTimeUs, segment.durationUs,
                playlist.discontinuitySequence + segment.relativeDiscontinuitySequence), playlist.mediaSequence + index)

    private fun boundaries(playlist: HlsMediaPlaylist) = playlist.segments.mapIndexedNotNull { index, segment ->
        if (clearSegment(segment)) boundary(playlist, segment, index) else null
    }

    private suspend fun read(uri: Uri, limit: Int): ByteArray = runInterruptible {
        val source = network.createDataSource()
        try {
            source.open(DataSpec(uri))
            val bytes = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val count = source.read(buffer, 0, buffer.size)
                if (count == C.RESULT_END_OF_INPUT) break
                if (bytes.size() + count > limit) throw IOException("Background audio probe exceeds limit")
                bytes.write(buffer, 0, count)
            }
            bytes.toByteArray()
        } finally { runCatching { source.close() } }
    }

    fun dataSource(upstream: DataSource): DataSource = object : DataSource {
        private var active: DataSource? = null
        private var openedUri: Uri? = null
        private var openedAudio: Audio? = null
        private var filtering = false
        private var primeGeneration: Long? = null
        private var sawPayload = false
        private val input by lazy(LazyThreadSafetyMode.NONE) { ByteArray(64 * 1024) }
        private var inputPosition = 0
        private var inputLength = 0
        private var skipPrefix = 0
        private val packet = ByteArray(188)
        private var packetPosition = 188
        private var packetLength = 188
        private val videoPids = HashSet<Int>()
        private val listeners = mutableListOf<TransferListener>()
        override fun addTransferListener(listener: TransferListener) {
            listeners += listener
            upstream.addTransferListener(listener)
        }
        override fun open(dataSpec: DataSpec): Long {
            val original = dataSpec.uri
            val retry = dataSpec.position > 0 && original == openedUri
            sawPayload = false
            primeGeneration = null
            if (!retry) synchronized(this@HiddenStreamAudioPlaylist) {
                if (primed == null && dataSpec.position == 0L && dataSpec.length == C.LENGTH_UNSET.toLong()) {
                    primeGeneration = generation
                }
                val current = window
                val url = original.toString()
                val match = if (hidden && current != null && verifiedGeneration == current.generation &&
                    dataSpec.position == 0L && dataSpec.length == C.LENGTH_UNSET.toLong()
                ) current.part?.takeIf { it.uri == url } ?: current.segments.lastOrNull { it.uri == url } else null
                openedAudio = match?.let { ready[it] }
                filtering = match != null && openedAudio == null
            }
            val audio = openedAudio
            openedUri = original
            packetPosition = 188
            packetLength = 188
            inputPosition = 0
            inputLength = 0
            skipPrefix = if (filtering) (dataSpec.position % 188).toInt() else 0
            if (!retry) videoPids.clear()
            val source = if (audio != null) ByteArrayDataSource(audio.bytes).also { memory ->
                listeners.forEach(memory::addTransferListener)
            } else upstream
            active = source
            val request = dataSpec.buildUpon().setUri(original)
                .setPosition(dataSpec.position - skipPrefix)
                .setLength(if (dataSpec.length == C.LENGTH_UNSET.toLong()) dataSpec.length else dataSpec.length + skipPrefix)
                .build()
            val size = source.open(request)
            if (audio != null || filtering) {
                servingCachedAudio = audio != null
                videoMayBeAbsent = true
                if (filtering) log("filter_video") else log("route_audio", checkNotNull(audio).bytes.size)
            }
            recordLoad(original, audio != null || filtering)
            return if (size == C.LENGTH_UNSET.toLong()) size else size - skipPrefix
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val source = checkNotNull(active)
            if (!filtering || length == 0) {
                val count = source.read(buffer, offset, length)
                if (primeGeneration != null) {
                    if (count > 0) sawPayload = true
                    if (count == C.RESULT_END_OF_INPUT && sawPayload && source === upstream) {
                        loadedVideo(checkNotNull(openedUri), checkNotNull(primeGeneration))
                        primeGeneration = null
                    }
                }
                return count
            }
            var written = 0
            while (written < length) {
                if (packetPosition == packetLength) {
                    packetLength = 0
                    packetPosition = 0
                    while (packetLength < packet.size) {
                        if (inputPosition == inputLength) {
                            inputLength = source.read(input, 0, input.size)
                            inputPosition = 0
                            if (inputLength == C.RESULT_END_OF_INPUT) { inputLength = 0; break }
                        }
                        val count = minOf(packet.size - packetLength, inputLength - inputPosition)
                        input.copyInto(packet, packetLength, inputPosition, inputPosition + count)
                        inputPosition += count
                        packetLength += count
                    }
                    if (packetLength == 0) return if (written == 0) C.RESULT_END_OF_INPUT else written
                    packetPosition = skipPrefix.coerceAtMost(packetLength)
                    skipPrefix = 0
                    if (packetLength == 188 && packet[0] == 0x47.toByte()) {
                        fun byte(i: Int) = packet[i].toInt() and 255
                        val pid = ((byte(1) and 31) shl 8) or byte(2)
                        val payload = 4 + if (byte(3) and 32 != 0) 1 + byte(4) else 0
                        if (byte(3) and 16 != 0 && byte(1) and 64 != 0 && payload + 4 <= 188 &&
                            byte(payload) == 0 && byte(payload + 1) == 0 && byte(payload + 2) == 1 &&
                            byte(payload + 3) in 0xe0..0xef) videoPids += pid
                        if (pid in videoPids) {
                            // Null TS packets keep byte offsets and all AAC timestamps/PAT/PMT data unchanged.
                            packet.fill(0xff.toByte())
                            packet[0] = 0x47
                            packet[1] = 0x1f
                            packet[2] = 0xff.toByte()
                            packet[3] = 0x10
                        }
                    }
                }
                val count = minOf(length - written, packetLength - packetPosition)
                packet.copyInto(buffer, offset + written, packetPosition, packetPosition + count)
                packetPosition += count
                written += count
            }
            return written
        }
        override fun getUri(): Uri? = active?.uri
        override fun getResponseHeaders(): Map<String, List<String>> = active?.responseHeaders.orEmpty()
        override fun close() { try { active?.close() } finally { active = null } }
    }

    @Synchronized
    fun close() {
        closed = true
        hidden = false
        scope.cancel()
        window = null
        resetAudio()
        primed = null
        formats.clear()
        suppressed.clear()
    }

    private fun log(event: String, bytes: Int = 0) {
        if (BuildConfig.DEBUG) Log.d("HiddenStreamAudio", "event=$event bytes=$bytes elapsedMs=${SystemClock.elapsedRealtime()}")
    }
}
