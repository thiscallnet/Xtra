package com.github.andreyasadchy.xtra.ui.player

import android.content.Context
import android.util.Log
import android.util.Pair as AndroidPair
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.source.chunk.MediaChunk
import androidx.media3.exoplayer.source.chunk.MediaChunkIterator
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.trackselection.MappingTrackSelector.MappedTrackInfo
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.trackselection.ForwardingTrackSelection
import androidx.media3.exoplayer.trackselection.TrackSelection
import androidx.media3.exoplayer.upstream.BandwidthMeter
import com.github.andreyasadchy.xtra.BuildConfig
import com.github.andreyasadchy.xtra.model.VideoQuality
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.math.floor
import kotlin.math.roundToInt

/** The requested quality, kept independent from the format currently being loaded. */
data class DesiredHlsQuality(
    val name: String,
    val bitrate: Int? = null,
    val codecs: String? = null,
) {
    val isAuto: Boolean
        get() = name.equals(PlaybackContract.AUTO_QUALITY, ignoreCase = true)

    private val dimensions: Pair<Int, Int>?
        get() = QUALITY_DIMENSIONS.find(name)?.let { match ->
            match.groupValues[1].toIntOrNull()?.let { height ->
                height to (match.groupValues[2].toIntOrNull() ?: 30)
            }
        }

    @OptIn(UnstableApi::class)
    // A quality label stays meaningful across streams; its bitrate does not.
    fun matches(format: Format): Boolean {
        if (format.height <= 0 && !MimeTypes.isVideo(format.sampleMimeType) &&
            format.codecs?.split(',')?.any { MimeTypes.getTrackTypeOfCodec(it.trim()) == C.TRACK_TYPE_VIDEO } != true
        ) return false
        val codecsMatch = videoCodecsMatch(codecs, format.codecs)
        if (!codecsMatch) return false
        if (format.label.equals(name, ignoreCase = true)) return true

        val (height, fps) = dimensions
            ?: return name.equals(PlaybackContract.SOURCE_QUALITY, ignoreCase = true)
        return format.height == height && floor(format.frameRate).toInt() <= fps
    }

    @OptIn(UnstableApi::class)
    private fun videoCodecsMatch(desiredCodecs: String?, formatCodecs: String?): Boolean {
        if (desiredCodecs.isNullOrBlank() || formatCodecs.isNullOrBlank()) return true

        val desiredVideoCodecs = videoCodecTokens(desiredCodecs)
        val formatVideoCodecs = videoCodecTokens(formatCodecs)
        if (desiredVideoCodecs.isEmpty() || formatVideoCodecs.isEmpty()) return true

        return desiredVideoCodecs.any(formatVideoCodecs::contains)
    }

    @OptIn(UnstableApi::class)
    private fun videoCodecTokens(codecs: String): Set<String> =
        codecs.split(',')
            .asSequence()
            .map(String::trim)
            .filter(String::isNotEmpty)
            .filter { MimeTypes.getTrackTypeOfCodec(it) == C.TRACK_TYPE_VIDEO }
            .map(String::lowercase)
            .toSet()

    companion object {
        private val QUALITY_DIMENSIONS = Regex("(\\d+)p(\\d+)?", RegexOption.IGNORE_CASE)
    }
}

/** Thread-safe quality intent shared by the player service and its playback-thread selections. */
class SmoothHlsQualityPolicy {
    private val desired = AtomicReference(DesiredHlsQuality(PlaybackContract.AUTO_QUALITY))
    private val revisionCounter = AtomicLong()
    private val listeners = CopyOnWriteArraySet<(DesiredHlsQuality) -> Unit>()

    fun set(name: String?, bitrate: Int? = null, codecs: String? = null) {
        val next = DesiredHlsQuality(
            name = name?.takeIf { it.isNotBlank() } ?: PlaybackContract.AUTO_QUALITY,
            bitrate = bitrate,
            codecs = codecs,
        )
        val previous = desired.getAndSet(next)
        if (previous != next) {
            revisionCounter.incrementAndGet()
            listeners.forEach { it(next) }
        }
    }

    fun snapshot(): DesiredHlsQuality = desired.get()

    fun revision(): Long = revisionCounter.get()

    fun addChangeListener(listener: (DesiredHlsQuality) -> Unit) {
        listeners += listener
    }
}

/** Applies manual intent before Media3 loads the first video chunks. */
class SmoothHlsTrackSelector(
    context: Context,
    private val qualityPolicy: SmoothHlsQualityPolicy,
    discardHiddenAudio: (Long, List<MediaChunk>) -> Int? = { _, _ -> null },
) : DefaultTrackSelector(context, SmoothHlsTrackSelectionFactory(qualityPolicy, discardHiddenAudio)) {
    override fun selectVideoTrack(
        mappedTrackInfo: MappedTrackInfo,
        rendererFormatSupports: Array<Array<IntArray>>,
        mixedMimeTypeSupports: IntArray,
        params: Parameters,
        selectedAudioLanguage: String?,
    ): AndroidPair<ExoTrackSelection.Definition, Int>? {
        val desired = qualityPolicy.snapshot()
        if (!desired.isAuto) {
            var selected: Triple<Int, Int, Int>? = null
            var selectedFormat: Format? = null
            for (renderer in 0 until mappedTrackInfo.rendererCount) {
                if (mappedTrackInfo.getRendererType(renderer) != C.TRACK_TYPE_VIDEO) continue
                val groups = mappedTrackInfo.getTrackGroups(renderer)
                for (group in 0 until groups.length) {
                    for (track in 0 until groups[group].length) {
                        val format = groups[group].getFormat(track)
                        val support = RendererCapabilities.getFormatSupport(rendererFormatSupports[renderer][group][track])
                        // Match the manual rendition behavior of opening its media URL.
                        // Unsupported codecs remain excluded. Respect preview size limits.
                        if (support != C.FORMAT_HANDLED &&
                            !(params.exceedRendererCapabilitiesIfNecessary && support == C.FORMAT_EXCEEDS_CAPABILITIES)) continue
                        if (!desired.matches(format) || format.width > params.maxVideoWidth ||
                            format.height > params.maxVideoHeight || format.frameRate > params.maxVideoFrameRate ||
                            format.bitrate > params.maxVideoBitrate) continue
                        val previous = selectedFormat
                        if (previous == null || compareValuesBy(format, previous,
                                { it.height }, { it.frameRate }, { it.bitrate }) > 0) {
                            selected = Triple(renderer, group, track)
                            selectedFormat = format
                        }
                    }
                }
            }
            selected?.let { (renderer, group, track) ->
                if (BuildConfig.DEBUG) Log.d("SmoothHlsQuality", "startup_manual desired=${desired.name} selected=${selectedFormat?.height}p")
                return AndroidPair(ExoTrackSelection.Definition(mappedTrackInfo.getTrackGroups(renderer)[group], track), renderer)
            }
        }
        return super.selectVideoTrack(mappedTrackInfo, rendererFormatSupports, mixedMimeTypeSupports, params, selectedAudioLanguage)
    }
}

internal fun resumptionHlsQuality(quality: VideoQuality?): DesiredHlsQuality {
    val savedQuality = quality ?: return DesiredHlsQuality(PlaybackContract.AUTO_QUALITY)
    val name = savedQuality.name?.takeIf { it.isNotBlank() }
        ?: return DesiredHlsQuality(PlaybackContract.AUTO_QUALITY)
    if (name.equals(PlaybackContract.AUTO_QUALITY, ignoreCase = true) ||
        name.equals(PlaybackContract.AUDIO_ONLY_QUALITY, ignoreCase = true) ||
        name.equals(PlaybackContract.CHAT_ONLY_QUALITY, ignoreCase = true)
    ) {
        return DesiredHlsQuality(PlaybackContract.AUTO_QUALITY)
    }
    return DesiredHlsQuality(name, savedQuality.bitrate, savedQuality.codecs)
}

internal fun videoQualityTrackOverride(
    tracks: Tracks,
    quality: VideoQuality,
    allowExceedsCapabilities: Boolean = false,
): TrackSelectionOverride? {
    val desired = DesiredHlsQuality(
        name = quality.name ?: return null,
        bitrate = quality.bitrate,
        codecs = quality.codecs,
    )
    if (desired.isAuto || quality.name == PlaybackContract.AUDIO_ONLY_QUALITY ||
        quality.name == PlaybackContract.CHAT_ONLY_QUALITY
    ) {
        return null
    }

    val selected = tracks.groups.asSequence()
        .filter { it.type == C.TRACK_TYPE_VIDEO }
        .flatMap { group ->
            (0 until group.length).asSequence()
                .filter { group.isTrackSupported(it, allowExceedsCapabilities) }
                .map { index -> Triple(group, index, group.getTrackFormat(index)) }
        }
        .filter { (_, _, format) -> desired.matches(format) }
        .maxWithOrNull(
            compareBy<Triple<Tracks.Group, Int, Format>> { quality.bitrate != null && it.third.bitrate == quality.bitrate }
                .thenBy { it.third.height }
                .thenBy { it.third.frameRate }
                .thenBy { it.third.bitrate },
        ) ?: return null

    return TrackSelectionOverride(selected.first.mediaTrackGroup, selected.second)
}

/**
 * Keeps Media3's adaptive selection object installed for Auto while allowing Xtra to choose a
 * manual rendition. Manual changes can discard queued chunks from the old rendition so the
 * selected quality becomes visible without waiting for the previous buffer to drain.
 */
class SmoothHlsTrackSelectionFactory(
    private val qualityPolicy: SmoothHlsQualityPolicy,
    private val discardHiddenAudio: (Long, List<MediaChunk>) -> Int? = { _, _ -> null },
) : ExoTrackSelection.Factory {
    private val adaptiveFactory = AdaptiveTrackSelection.Factory()

    override fun createTrackSelections(
        definitions: Array<ExoTrackSelection.Definition?>,
        bandwidthMeter: BandwidthMeter,
        mediaPeriodId: MediaSource.MediaPeriodId,
        timeline: Timeline,
    ): Array<ExoTrackSelection?> {
        val selections = adaptiveFactory.createTrackSelections(
            definitions,
            bandwidthMeter,
            mediaPeriodId,
            timeline,
        )
        return selections.mapIndexed { index, selection ->
            val definition = definitions[index]
            if (selection is AdaptiveTrackSelection && definition?.let(::containsVideoFormat) == true) {
                SmoothHlsTrackSelection(selection, qualityPolicy, discardHiddenAudio)
            } else {
                selection
            }
        }.toTypedArray()
    }

    private fun containsVideoFormat(definition: ExoTrackSelection.Definition): Boolean =
        definition.tracks.any { definition.group.getFormat(it).height > 0 }
}

@OptIn(UnstableApi::class)
private class SmoothHlsTrackSelection(
    private val adaptiveSelection: AdaptiveTrackSelection,
    private val qualityPolicy: SmoothHlsQualityPolicy,
    private val discardHiddenAudio: (Long, List<MediaChunk>) -> Int?,
) : ForwardingTrackSelection(adaptiveSelection) {
    private var effectiveIndex = adaptiveSelection.selectedIndex
    private var effectiveReason = adaptiveSelection.selectionReason
    private var lastLoggedDesired: DesiredHlsQuality? = null

    override fun updateSelectedTrack(
        playbackPositionUs: Long,
        bufferedDurationUs: Long,
        availableDurationUs: Long,
        queue: List<MediaChunk>,
        mediaChunkIterators: Array<out MediaChunkIterator>,
    ) {
        adaptiveSelection.updateSelectedTrack(
            playbackPositionUs,
            bufferedDurationUs,
            availableDurationUs,
            queue,
            mediaChunkIterators,
        )

        val autoIndex = adaptiveSelection.selectedIndex
        val desired = qualityPolicy.snapshot()
        val nowMs = android.os.SystemClock.elapsedRealtime()
        val manualIndex = if (desired.isAuto) null else {
            (0 until length())
                .filter { index -> !isTrackExcluded(index, nowMs) && desired.matches(getFormat(index)) }
                .maxWithOrNull(
                    compareBy<Int> { getFormat(it).height }
                        .thenBy { getFormat(it).frameRate }
                        .thenBy { getFormat(it).bitrate },
                )
        }

        effectiveIndex = manualIndex ?: autoIndex
        effectiveReason = if (manualIndex != null) C.SELECTION_REASON_MANUAL
        else adaptiveSelection.selectionReason

        val desiredChanged = desired != lastLoggedDesired
        lastLoggedDesired = desired
        if (desiredChanged && !desired.isAuto && (BuildConfig.DEBUG || BuildConfig.PERF_DIAGNOSTICS)) {
            val candidates = (0 until length()).joinToString(prefix = "[", postfix = "]") { index ->
                val format = getFormat(index)
                val excluded = isTrackExcluded(index, nowMs)
                "${format.label ?: "?"}:${format.width}x${format.height}@${format.frameRate}fps/" +
                    "${format.bitrate}bps/${format.codecs ?: "?"}/excluded=$excluded"
            }
            val requestedMatches = (0 until length()).any { desired.matches(getFormat(it)) }
            val decision = when {
                manualIndex != null -> "manual"
                requestedMatches -> "adaptive-fallback-all-matches-excluded"
                else -> "adaptive-fallback-no-match"
            }
            Log.i(
                QUALITY_SELECTION_TAG,
                "desired=${desired.name} codecs=${desired.codecs ?: "?"} " +
                    "bitrate=${desired.bitrate ?: -1} candidates=$candidates " +
                    "auto=${describeFormat(getFormat(autoIndex))} " +
                    "manual=${manualIndex?.let { describeFormat(getFormat(it)) } ?: "none"} " +
                    "effective=${describeFormat(getFormat(effectiveIndex))} decision=$decision",
            )
        }
    }

    override fun getSelectedIndex(): Int = effectiveIndex

    override fun getSelectedIndexInTrackGroup(): Int = getIndexInTrackGroup(effectiveIndex)

    override fun getSelectedFormat(): Format = getFormat(effectiveIndex)

    override fun getSelectionReason(): Int = effectiveReason

    override fun getSelectionData(): Any? = adaptiveSelection.selectionData

    override fun evaluateQueueSize(
        playbackPositionUs: Long,
        queue: List<MediaChunk>,
    ): Int {
        discardHiddenAudio(playbackPositionUs, queue)?.let { return it }
        val desired = qualityPolicy.snapshot()
        if (desired.isAuto || queue.isEmpty()) {
            return adaptiveSelection.evaluateQueueSize(playbackPositionUs, queue)
        }

        val selectedFormat = getSelectedFormat()
        val firstChunkWithDifferentFormat = queue.indexOfFirst { it.trackFormat != selectedFormat }
        return if (firstChunkWithDifferentFormat == -1) queue.size else firstChunkWithDifferentFormat
    }

    private fun describeFormat(format: Format): String =
        "${format.label ?: "?"}:${format.width}x${format.height}@${format.frameRate}fps/" +
            "${format.bitrate}bps/${format.codecs ?: "?"}"

    private companion object {
        const val QUALITY_SELECTION_TAG = "SmoothHlsQuality"
    }
}

@OptIn(UnstableApi::class)
internal fun HlsMultivariantPlaylist.videoQualities(): List<VideoQuality> =
    variants.mapNotNull { variant ->
        val name = variant.format.label?.takeIf { it.isNotBlank() }
            ?: videos.find { it.groupId == variant.videoGroupId }?.name?.takeIf { it.isNotBlank() }
            ?: videoRenditionName(variant.format.height, variant.format.frameRate)
        if (name != null) {
            VideoQuality(
                name,
                variant.format.codecs,
                variant.format.bitrate,
                variant.url.toString(),
                variant.format.frameRate.takeIf { it > 0f },
            )
        } else null
    }

internal fun videoRenditionName(height: Int, frameRate: Float): String? {
    if (height <= 0) return null
    val fps = frameRate.takeIf { it.isFinite() }?.roundToInt()?.takeIf { it > 30 }
    return "${height}p${fps ?: ""}"
}

// A direct HLS media playlist may expose decoder tracks but no named variants.
// Keep URLs absent so a selection uses a track override, never a source replacement.
@OptIn(UnstableApi::class)
internal fun liveTrackQualities(tracks: Tracks): List<VideoQuality> =
    tracks.groups.asSequence()
        .filter { it.type == C.TRACK_TYPE_VIDEO }
        .flatMap { group ->
            (0 until group.length).asSequence()
                .filter { group.isTrackSupported(it) }
                .map { group.getTrackFormat(it) }
        }
        .mapNotNull { format ->
            val name = videoRenditionName(format.height, format.frameRate) ?: return@mapNotNull null
            // NO_VALUE identifies an actual unknown-rate track. Null is a wildcard
            // in videoQualityTrackOverride and would select a known-rate sibling.
            VideoQuality(name, format.codecs, format.bitrate,
                frameRate = format.frameRate.takeIf { it > 0f })
        }
        .distinctBy { Triple(it.name, it.codecs, it.bitrate) }
        .toList()

// Null keeps the current rows through a transient gap. An empty update removes
// manual video choices only after playback settles on an audio-only source.
@OptIn(UnstableApi::class)
internal fun changedLiveTrackQualities(
    tracks: Tracks,
    previous: Set<LiveTrackRow>?,
    ready: Boolean,
    videoDisabled: Boolean,
): List<VideoQuality>? {
    val rows = liveTrackQualities(tracks)
    if (rows.trackRows() == previous) return null
    if (rows.isNotEmpty()) return rows
    if (previous == null || !ready || videoDisabled) return null
    // Selected video can still be waiting for its dimensions.
    if (tracks.isTypeSelected(C.TRACK_TYPE_VIDEO)) return null
    return rows.takeIf { tracks.isTypeSelected(C.TRACK_TYPE_AUDIO) }
}
