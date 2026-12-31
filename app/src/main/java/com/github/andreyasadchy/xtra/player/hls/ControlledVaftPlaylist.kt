package com.github.andreyasadchy.xtra.player.hls

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Util
import androidx.media3.common.util.UriUtil
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylist
import com.github.andreyasadchy.xtra.BuildConfig
import com.github.andreyasadchy.xtra.XtraModule
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsCategory
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsField
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsFieldKey
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsPhase
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsSeverity
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsTransport
import com.github.andreyasadchy.xtra.ui.player.TwitchVaftController
import com.github.andreyasadchy.xtra.util.C as Settings
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.httpProxyHost
import com.github.andreyasadchy.xtra.util.httpProxyPort
import com.github.andreyasadchy.xtra.util.m3u8.TwitchVaftDetector
import com.github.andreyasadchy.xtra.util.m3u8.VaftBoundaryObservation
import com.github.andreyasadchy.xtra.util.prefs
import com.github.andreyasadchy.xtra.util.isVaftEnabled
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.UUID
import java.time.Instant
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

private const val VAFT_RESOLUTION_DIAGNOSTIC_INTERVAL_MS = 15_000L
private const val VAFT_RESOLUTION_RETRY_INITIAL_DELAY_MS = 1_000L
private const val VAFT_RESOLUTION_RETRY_MAX_DELAY_MS = 10_000L

/** Owns the sequence that the HLS loader sees, before any media is queued. */
@androidx.media3.common.util.UnstableApi
class ControlledVaftPlaylist(
    private val context: Context,
    private val module: XtraModule,
    private val network: DataSource.Factory,
    private val channel: String,
    private val formats: ConcurrentHashMap<String, Format>,
    private val lowLatency: Boolean,
    private val resolutionTimeoutMs: Long = 8_000L,
    private val elapsedRealtime: () -> Long = SystemClock::elapsedRealtime,
    private val customProxy: Boolean = false,
) {
    class WaitingForVerifiedMediaException : IOException("Verified live media is being resolved")
    private data class Published(
        val identity: String,
        val epochUs: Long,
        val sequence: Long,
        val discontinuity: Int,
        val sourceDiscontinuity: Int,
        val playerType: String,
        val segment: HlsMediaPlaylist.Segment,
        val format: Format? = null,
        val availableFormats: List<Format>? = null,
        val liveSequence: Long? = null,
    )

    private data class Candidate(val playerType: String, val uri: Uri, val playlist: HlsMediaPlaylist, val format: Format? = null)
    private inner class Feed(val fingerprints: ConcurrentHashMap<String, String> = ConcurrentHashMap()) {
        val published = mutableListOf<Published>()
        var visibleSegments = emptyList<HlsMediaPlaylist.Segment>()
        var candidate: Candidate? = null
        var diagnosticId: String? = null
        var attempts = 0
        var lastSearchMs = Long.MIN_VALUE
        var resolving: Job? = null
        val createdMs = elapsedRealtime()
        var lastProgressMs = createdMs
        var recoveryEpochUs: Long? = null
        var recoveryAtWindowEnd = false
        var resolved: Resolution? = null
        var generation = 0L
        var qualityRefresh: Job? = null
        var lastQualityRefreshMs = Long.MIN_VALUE
        var improved: Resolution? = null
        var initialResolutionStartedMs: Long? = null
        var initialResolutionStartReported = false
        var initialResolutionReported = false
        var lastInitialWaitDiagnosticMs = Long.MIN_VALUE
        var lastStallDiagnosticMs = Long.MIN_VALUE
        var nextResolutionAttemptMs = Long.MIN_VALUE
        var resolutionRetryDelayMs = VAFT_RESOLUTION_RETRY_INITIAL_DELAY_MS
        var lastResolutionDiagnosticMs = Long.MIN_VALUE
        var lastResolutionDiagnosticOutcome: String? = null
        @Volatile var visible: List<Published> = emptyList()
        @Volatile var primaryVaftRanges = emptyList<VaftBoundaryObservation>()
    }

    private data class Resolution(val candidate: Candidate?, val anchor: Pair<Int, Published>?, val primary: Boolean)
    private class CandidateProbeStats {
        val signals = ProbeCounts()
        val failures = ProbeCounts()
        val cachedMasters = AtomicInteger()
        val staleMasters = AtomicInteger()
        val emptyMasters = AtomicInteger()
        val completedTypes = AtomicInteger()
        @Volatile var deadlineReached = false
        val playerTypeCount = AtomicInteger()
        val masterMissCount = AtomicInteger()
        val masterFetchErrorCount = AtomicInteger()
        val noCompatibleRenditionCount = AtomicInteger()
        val renditionCount = AtomicInteger()
        val fetchErrorCount = AtomicInteger()
        val emptyPlaylistCount = AtomicInteger()
        val partOnlyPlaylistCount = AtomicInteger()
        val blockedTailCount = AtomicInteger()
        val timelineMissCount = AtomicInteger()

        fun outcome(): String = when {
            deadlineReached -> "search_deadline"
            renditionCount.get() > 0 && blockedTailCount.get() == renditionCount.get() -> "all_candidate_tails_blocked"
            partOnlyPlaylistCount.get() > 0 && renditionCount.get() == partOnlyPlaylistCount.get() -> "candidate_parts_only"
            emptyPlaylistCount.get() > 0 && renditionCount.get() == emptyPlaylistCount.get() -> "candidate_playlists_empty"
            timelineMissCount.get() > 0 -> "candidate_timeline_unmatched"
            fetchErrorCount.get() > 0 && renditionCount.get() == fetchErrorCount.get() -> "candidate_fetch_failed"
            playerTypeCount.get() > 0 && masterMissCount.get() == playerTypeCount.get() -> "no_candidate_master"
            playerTypeCount.get() > 0 && emptyMasters.get() == playerTypeCount.get() -> "candidate_masters_empty"
            noCompatibleRenditionCount.get() > 0 && renditionCount.get() == 0 -> "no_compatible_candidate_rendition"
            else -> "no_candidate_media"
        }

        fun fields(candidateOutcome: String?): List<DiagnosticsField> = listOfNotNull(
            candidateOutcome?.let { DiagnosticsField(DiagnosticsFieldKey.CANDIDATE_OUTCOME, it) },
            signals.field(DiagnosticsFieldKey.CANDIDATE_TAIL_SIGNALS),
            failures.field(DiagnosticsFieldKey.CANDIDATE_FAILURES),
            DiagnosticsField(DiagnosticsFieldKey.CANDIDATE_COMPLETED_TYPE_COUNT, completedTypes.get().toString()),
            DiagnosticsField(DiagnosticsFieldKey.CANDIDATE_CACHED_MASTER_COUNT, cachedMasters.get().toString()),
            DiagnosticsField(DiagnosticsFieldKey.CANDIDATE_STALE_MASTER_COUNT, staleMasters.get().toString()),
            DiagnosticsField(DiagnosticsFieldKey.CANDIDATE_EMPTY_MASTER_COUNT, emptyMasters.get().toString()),
            DiagnosticsField(DiagnosticsFieldKey.CANDIDATE_INCOMPATIBLE_MASTER_COUNT, noCompatibleRenditionCount.get().toString()),
            DiagnosticsField(DiagnosticsFieldKey.SEARCH_DEADLINE_REACHED, deadlineReached.toString()),
            DiagnosticsField(DiagnosticsFieldKey.CANDIDATE_PLAYER_TYPE_COUNT, playerTypeCount.get().toString()),
            DiagnosticsField(DiagnosticsFieldKey.CANDIDATE_RENDITION_COUNT, renditionCount.get().toString()),
            DiagnosticsField(DiagnosticsFieldKey.CANDIDATE_MASTER_MISS_COUNT, masterMissCount.get().toString()),
            DiagnosticsField(DiagnosticsFieldKey.CANDIDATE_MASTER_FETCH_ERROR_COUNT, masterFetchErrorCount.get().toString()),
            DiagnosticsField(DiagnosticsFieldKey.CANDIDATE_FETCH_ERROR_COUNT, fetchErrorCount.get().toString()),
            DiagnosticsField(DiagnosticsFieldKey.CANDIDATE_EMPTY_PLAYLIST_COUNT, emptyPlaylistCount.get().toString()),
            DiagnosticsField(DiagnosticsFieldKey.CANDIDATE_PART_ONLY_COUNT, partOnlyPlaylistCount.get().toString()),
            DiagnosticsField(DiagnosticsFieldKey.CANDIDATE_BLOCKED_TAIL_COUNT, blockedTailCount.get().toString()),
            DiagnosticsField(DiagnosticsFieldKey.CANDIDATE_TIMELINE_MISS_COUNT, timelineMissCount.get().toString()),
        )
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var closed = false

    fun close() {
        closed = true
        scope.cancel()
        feeds.clear()
        candidateMasters.clear()
        synchronized(warmRoutes) { warmRoutes.clear() }
        highMisses.clear()
        replacementCatalogs.clear()
        initializationClocks.clear()
    }

    data class Recovery(val prioritizeLive: Boolean, val seekPositionMs: Long? = null)

    fun consumeRecovery(
        windowStartUs: Long,
        windowEndUs: Long,
        defaultPositionMs: Long,
        targetOffsetMs: Long,
        readyPositionMs: Long? = null,
    ): Recovery? = currentFeed?.let { feed -> synchronized(feed) {
        val recovery = feed.recoveryEpochUs ?: return@synchronized null
        val prioritizeLive = feed.recoveryAtWindowEnd
        if (!prioritizeLive && windowStartUs < recovery) return@synchronized null
        // The default position can snap to a retained segment before the gap.
        // Wait for a complete fresh segment in the player's millisecond timeline,
        // then use its real boundary if the default would replay old footage.
        val position = if (prioritizeLive) {
            // The new track can be selected before its timeline replaces the old one.
            // A window from the previous quality may also overlap the recovery epoch.
            val start = feed.visible.firstOrNull()?.epochUs ?: return@synchronized null
            if (start / 1_000L != windowStartUs / 1_000L) return@synchronized null
            val first = feed.visible.firstOrNull { it.epochUs >= recovery } ?: return@synchronized null
            if (first.epochUs + first.segment.durationUs > windowEndUs + 999L) return@synchronized null
            // Media3 may have resumed on the fresh suffix before the timeline
            // callback. Seeking again discards that buffer and reports a false stall.
            if (readyPositionMs != null &&
                windowStartUs + readyPositionMs * 1_000L in (first.epochUs - 999L)..windowEndUs
            ) {
                feed.recoveryEpochUs = null
                return@synchronized null
            }
            if (defaultPositionMs < 0L || windowStartUs + defaultPositionMs * 1_000L < first.epochUs) {
                val targetUs = windowEndUs - targetOffsetMs * 1_000L
                val destination = feed.visible.lastOrNull {
                    it.epochUs >= recovery && it.epochUs <= targetUs &&
                        it.epochUs + it.segment.durationUs <= windowEndUs + 999L
                } ?: first
                ((destination.epochUs - windowStartUs + 999L) / 1_000L).coerceAtLeast(0L)
            } else null
        } else null
        feed.recoveryEpochUs = null
        Recovery(prioritizeLive, position)
    } }

    // Process-local IDs group interleaved streams and renditions without recording channel names.
    private val sourceId by lazy { module.diagnosticsLogger.newCorrelationId() }
    private val primaryType = context.prefs().getString(Settings.TOKEN_PLAYER_TYPE, "site") ?: "site"
    private val deviceId = UUID.randomUUID().toString().replace("-", "")
    private val subtitleRoutes = ConcurrentHashMap.newKeySet<String>()
    private val feeds = ConcurrentHashMap<String, Feed>()
    private data class CachedMaster(val playlist: HlsMultivariantPlaylist, val fetchedMs: Long)
    // Keep only route metadata. Every reuse must fetch and verify a fresh media window.
    private data class WarmRoute(val type: String, val uri: Uri, val format: Format, val verifiedMs: Long)
    private val warmRoutes = linkedMapOf<String, WarmRoute>()
    private val highMisses = ConcurrentHashMap<String, Long>()

    private fun highRenditionCoolingDown(type: String): Boolean =
        highMisses[type]?.let { elapsedRealtime() - it < 10_000L } == true

    private fun remember(candidate: Candidate) {
        val format = candidate.format ?: return
        synchronized(warmRoutes) {
            if (closed) return
            warmRoutes.remove(candidate.playerType)
            warmRoutes[candidate.playerType] = WarmRoute(candidate.playerType, candidate.uri, format, elapsedRealtime())
            if (warmRoutes.size > 3) warmRoutes.remove(warmRoutes.keys.first())
        }
    }

    private val candidateMasters = ConcurrentHashMap<String, CachedMaster>()
    private val replacementCatalogs = ConcurrentHashMap<String, List<Format>>()
    private val initializationClocks = ConcurrentHashMap<String, Map<Long, FragmentedMp4Clock.Track>>()
    @Volatile private var currentFeed: Feed? = null
    @Volatile private var lastSelectedFormat: Format? = null
    @Volatile private var alternateQualityLimit: Pair<Int, Float?>? = null

    fun setAlternateQualityLimit(height: Int?, frameRate: Float?) {
        val next = height?.takeIf { it > 0 }?.let { it to frameRate }
        if (next == alternateQualityLimit) return
        alternateQualityLimit = next
        if (BuildConfig.DEBUG) {
            Log.d("XtraVaftFeed", "event=quality_limit channel=$channel height=${next?.first ?: "auto"} frameRate=${next?.second ?: "auto"}")
        }
        feeds.values.forEach { feed -> synchronized(feed) {
            feed.generation++
            feed.resolving?.cancel()
            feed.qualityRefresh?.cancel()
            feed.resolved = null
            feed.improved = null
            feed.candidate = null
            feed.lastSearchMs = Long.MIN_VALUE
            feed.lastQualityRefreshMs = Long.MIN_VALUE
            feed.nextResolutionAttemptMs = Long.MIN_VALUE
            feed.resolutionRetryDelayMs = VAFT_RESOLUTION_RETRY_INITIAL_DELAY_MS
        } }
    }

    fun selectFormat(format: Format?) {
        if (format == null) return
        val sameKind = feeds.entries.filter { (formats[it.key]?.height?.let { height -> height > 0 }) == (format.height > 0) }
        val matching = sameKind.filter { formats[it.key]?.let { value ->
            value.height == format.height && value.frameRate == format.frameRate &&
                Util.getCodecsOfType(value.codecs, if (format.height > 0) C.TRACK_TYPE_VIDEO else C.TRACK_TYPE_AUDIO) ==
                Util.getCodecsOfType(format.codecs, if (format.height > 0) C.TRACK_TYPE_VIDEO else C.TRACK_TYPE_AUDIO)
        } == true }
        // The extractor can report replacement dimensions and codec level under the original manifest ID.
        val exact = sameKind.firstOrNull { formats[it.key] == format }
            ?: sameKind.singleOrNull { format.id != null && formats[it.key]?.id == format.id }
            ?: matching.singleOrNull()
        exact?.value?.let { currentFeed = it }
        if (BuildConfig.DEBUG && lastSelectedFormat != format) {
            Log.d("XtraVaftFeed", "event=active_rendition channel=$channel height=${format.height} idToken=${format.id?.hashCode()} " +
                "known=${exact != null} routes=${sameKind.map { formats[it.key]?.let { value -> "${value.height}:${value.id?.hashCode()}" } }}")
        }
        lastSelectedFormat = format
    }

    fun availableFormatsAt(epochUs: Long): List<Format>? {
        val item = currentFeed?.visible?.lastOrNull {
            epochUs >= it.epochUs && epochUs < it.epochUs + it.segment.durationUs
        } ?: return null
        if (item.playerType == primaryType) return null
        // Catalog probes can finish while this segment is already queued.
        return (replacementCatalogs[item.playerType] ?: item.availableFormats)?.let { catalog ->
            (catalog + listOfNotNull(item.format)).distinctBy { Triple(it.height, it.frameRate, it.codecs) }
        }
    }

    fun formatAt(epochUs: Long): Format? = currentFeed?.visible?.lastOrNull {
        epochUs >= it.epochUs && epochUs < it.epochUs + it.segment.durationUs
    }?.takeIf { it.playerType != primaryType }?.format

    fun isAlternateAt(epochUs: Long): Boolean = currentFeed?.visible?.any {
        it.playerType != primaryType && epochUs >= it.epochUs && epochUs < it.epochUs + it.segment.durationUs
    } == true

    fun playerTypeAt(epochUs: Long): String? = currentFeed?.visible?.lastOrNull {
        epochUs >= it.epochUs && epochUs < it.epochUs + it.segment.durationUs
    }?.playerType

    fun adWindowRemainingMsAt(epochUs: Long): Long? = currentFeed?.primaryVaftRanges?.mapNotNull { range ->
        val start = range.epochStartTimeUs ?: return@mapNotNull null
        val end = range.epochEndTimeUs ?: return@mapNotNull null
        if (epochUs in start until end) (end - epochUs + 999L) / 1_000L else null
    }?.maxOrNull()

    fun nextChangeAfter(epochUs: Long): Long? {
        val visible = currentFeed?.visible ?: return null
        for (index in 1 until visible.size) {
            val a = visible[index - 1]
            val b = visible[index]
            if (b.epochUs > epochUs &&
                ((a.playerType != primaryType) != (b.playerType != primaryType) || a.format != b.format)
            ) return b.epochUs
        }
        return null
    }

    @Volatile private var hasMaster = false

    fun transform(uri: Uri, playlist: HlsPlaylist): HlsPlaylist {
        if (playlist is HlsMultivariantPlaylist) {
            hasMaster = true
            if (module.diagnosticsLogger.isEnabled) {
                val empty = playlist.variants.isEmpty()
                module.diagnosticsLogger.event(
                    category = DiagnosticsCategory.PLAYBACK,
                    severity = if (empty) DiagnosticsSeverity.WARN else DiagnosticsSeverity.INFO,
                    transport = DiagnosticsTransport.PLAYER,
                    operation = "vaft_playlist",
                    event = "master_parsed",
                    correlationId = sourceId,
                    code = if (empty) "no_variants" else "variants_available",
                    fields = listOf(
                        DiagnosticsField(DiagnosticsFieldKey.PRIMARY_PLAYER_TYPE, safePlayerType(primaryType)),
                        DiagnosticsField(DiagnosticsFieldKey.RESULT_COUNT, playlist.variants.size.toString()),
                    ),
                )
            }
            playlist.variants.forEach { formats[route(it.url)] = it.format }
            playlist.audios.forEach { rendition -> rendition.url?.let { formats[route(it)] = rendition.format } }
            playlist.subtitles.forEach { rendition -> rendition.url?.let { subtitleRoutes += route(it) } }
            return playlist
        }
        if (playlist !is HlsMediaPlaylist) return playlist
        // A proxy can return a media playlist directly. It has no parent format
        // and cannot safely be spliced with a replacement of unknown quality.
        if (customProxy && !hasMaster) {
            if (marked(playlist).any { it } || TwitchVaftDetector.requiresVaft(playlist)) {
                throw IOException("Standalone proxy playlist requires a different source")
            }
            return playlist
        }
        if (route(uri) in subtitleRoutes) return playlist
        val format = formats[route(uri)] ?: run {
            if (module.diagnosticsLogger.isEnabled) {
                module.diagnosticsLogger.event(
                    category = DiagnosticsCategory.PLAYBACK,
                    severity = DiagnosticsSeverity.WARN,
                    transport = DiagnosticsTransport.PLAYER,
                    operation = "vaft_playlist",
                    event = "rendition_unavailable",
                    correlationId = sourceId,
                    code = "missing_format",
                    fields = listOf(DiagnosticsField(DiagnosticsFieldKey.SEGMENT_COUNT, playlist.segments.size.toString())),
                )
            }
            throw IOException("Controlled live rendition is missing its format")
        }
        val feed = feeds.getOrPut(route(uri)) { Feed() }
        return synchronized(feed) {
            feed.primaryVaftRanges = TwitchVaftDetector.dateRanges(playlist)
            if (currentFeed == null && format.height > 0) currentFeed = feed
            val blocked = if (context.prefs().isVaftEnabled()) marked(playlist, ranges = feed.primaryVaftRanges)
                else java.util.Collections.nCopies(playlist.segments.size, false)
            val tailBlocked = blocked.lastOrNull() == true
            val before = feed.published.lastOrNull()?.sequence
            val resolved = feed.resolved.also { feed.resolved = null }
            val blockedAhead = if (resolved?.primary == true) {
                // Revalidate against this response, rather than publishing an older primary response.
                val anchorIdentity = resolved.anchor?.second?.identity
                val source = resolved.candidate?.playlist
                val anchorIndex = resolved.anchor?.first
                val sourceIdentity = if (source != null && anchorIndex != null) identity(source, source.segments[anchorIndex]) else null
                val anchor = if (sourceIdentity != null) playlist.segments.indexOfFirst {
                    identity(playlist, it) == sourceIdentity
                }.takeIf { it >= 0 }?.let { index ->
                    feed.published.lastOrNull { it.identity == anchorIdentity }?.let { index to it }
                } else null
                append(feed, playlist, primaryType, blocked, anchor, format)
            } else append(feed, playlist, primaryType, blocked, format = format)
            val primaryExtended = feed.published.lastOrNull()?.let { it.sequence != before && it.playerType == primaryType } == true
            if (primaryExtended && !tailBlocked) {
                feed.candidate = null
                feed.qualityRefresh?.cancel()
                feed.improved = null
            }
            val improved = feed.improved.also { feed.improved = null }
            var improvedApplied = false
            if (!primaryExtended && improved != null) {
                improved.candidate?.let { candidate ->
                    val previous = feed.published.lastOrNull()?.sequence
                    append(feed, candidate.playlist, candidate.playerType, marked(candidate.playlist), improved.anchor, candidate.format)
                    if (feed.published.lastOrNull()?.sequence != previous) {
                        feed.candidate = candidate
                        improvedApplied = true
                        feed.generation++
                        feed.resolving?.cancel()
                        feed.resolved = null
                        feed.nextResolutionAttemptMs = Long.MIN_VALUE
                        feed.resolutionRetryDelayMs = VAFT_RESOLUTION_RETRY_INITIAL_DELAY_MS
                    }
                }
            }
            if (resolved != null && !resolved.primary && !primaryExtended && !improvedApplied && feed.candidate == null) {
                feed.candidate = resolved.candidate
                resolved.candidate?.let {
                    val candidateBlocked = marked(it.playlist)
                    append(feed, it.playlist, it.playerType, candidateBlocked, resolved.anchor, it.format)
                    recoverExpiredWindow(feed, it.playlist, candidateBlocked, elapsedRealtime(), it.playerType, it.format)
                    if (feed.published.lastOrNull()?.playerType == it.playerType) feed.candidate = it
                }
            }
            val now = elapsedRealtime()
            if (feed.published.lastOrNull()?.sequence != before) feed.lastProgressMs = now
            recoverExpiredWindow(feed, playlist, blocked, now, format = format)
            // append inspects the same aligned timeline used for publication.
            val last = feed.published.lastOrNull()
            val needsResolution = tailBlocked || blockedAhead ||
                (!primaryExtended && feed.candidate != null) || (last != null && last.playerType != primaryType)
            val resolutionReason = when {
                feed.published.isEmpty() -> "initial_empty"
                tailBlocked -> "blocked_tail"
                blockedAhead -> "blocked_ahead"
                feed.candidate != null -> "candidate_pending"
                last?.playerType != null && last.playerType != primaryType -> "alternate_active"
                else -> "unknown"
            }
            if (!needsResolution && primaryExtended) {
                feed.generation++
                feed.resolving?.cancel()
                feed.resolved = null
                feed.nextResolutionAttemptMs = Long.MIN_VALUE
                feed.resolutionRetryDelayMs = VAFT_RESOLUTION_RETRY_INITIAL_DELAY_MS
            }
            if (feed.published.isEmpty()) {
                if (feed.initialResolutionStartedMs == null) {
                    feed.initialResolutionStartedMs = now
                }
                if (!feed.initialResolutionStartReported && module.diagnosticsLogger.isEnabled) {
                    feed.initialResolutionStartReported = true
                    reportVaftResolution(
                        feed = feed,
                        playlist = playlist,
                        blocked = blocked,
                        event = "resolution_wait_started",
                        phase = DiagnosticsPhase.REQUEST,
                        severity = DiagnosticsSeverity.INFO,
                        code = resolutionReason,
                        elapsedMs = null,
                        format = format,
                        fields = listOf(
                            DiagnosticsField(DiagnosticsFieldKey.RESOLUTION_REASON, resolutionReason),
                            DiagnosticsField(DiagnosticsFieldKey.COUNT, blocked.count { it }.toString()),
                        ),
                    )
                }
                if (needsResolution) resolveAsync(feed, format, uri, playlist, blocked, now, resolutionReason)
                val waitStartedMs = feed.initialResolutionStartedMs ?: feed.createdMs
                val waitElapsedMs = (now - waitStartedMs).coerceAtLeast(0L)
                if (waitElapsedMs >= VAFT_RESOLUTION_DIAGNOSTIC_INTERVAL_MS &&
                    (feed.lastInitialWaitDiagnosticMs == Long.MIN_VALUE ||
                        now - feed.lastInitialWaitDiagnosticMs >= VAFT_RESOLUTION_DIAGNOSTIC_INTERVAL_MS) &&
                    module.diagnosticsLogger.isEnabled
                ) {
                    feed.lastInitialWaitDiagnosticMs = now
                    reportVaftResolution(
                        feed = feed,
                        playlist = playlist,
                        blocked = blocked,
                        event = "resolution_wait_pending",
                        phase = DiagnosticsPhase.EVENT,
                        severity = DiagnosticsSeverity.WARN,
                        code = "no_verified_media",
                        elapsedMs = waitElapsedMs,
                        format = format,
                        fields = listOf(
                            DiagnosticsField(DiagnosticsFieldKey.RESOLUTION_REASON, resolutionReason),
                            DiagnosticsField(DiagnosticsFieldKey.COUNT, blocked.count { it }.toString()),
                            DiagnosticsField(DiagnosticsFieldKey.FEED_AGE_MS, (now - feed.createdMs).coerceAtLeast(0L).toString()),
                            DiagnosticsField(DiagnosticsFieldKey.RETRY_DELAY_MS, feed.resolutionRetryDelayMs.toString()),
                        ),
                    )
                }
                // Keep this source alive while an ad window or an empty live edge is
                // being resolved. Turning the wait into a terminal IOException makes
                // the player restart the source and can repeatedly reset VAFT state.
                throw WaitingForVerifiedMediaException()
            }
            if (module.diagnosticsLogger.isEnabled) {
                val stalledMs = now - feed.lastProgressMs
                val wasStalled = feed.lastStallDiagnosticMs != Long.MIN_VALUE
                val recovered = wasStalled && feed.published.lastOrNull()?.sequence != before
                if (recovered || (stalledMs >= VAFT_RESOLUTION_DIAGNOSTIC_INTERVAL_MS &&
                        (!wasStalled || now - feed.lastStallDiagnosticMs >= VAFT_RESOLUTION_DIAGNOSTIC_INTERVAL_MS))) {
                    feed.lastStallDiagnosticMs = if (recovered) Long.MIN_VALUE else now
                    reportVaftResolution(
                        feed = feed,
                        playlist = playlist,
                        blocked = blocked,
                        event = if (recovered) "publication_resumed" else "publication_stalled",
                        phase = DiagnosticsPhase.EVENT,
                        severity = if (recovered) DiagnosticsSeverity.INFO else DiagnosticsSeverity.WARN,
                        code = if (recovered) "progress" else "no_new_segments",
                        elapsedMs = if (recovered) null else stalledMs,
                        format = format,
                        fields = emptyList(),
                    )
                }
            }
            feed.initialResolutionStartedMs?.let { startedAtMs ->
                if (!feed.initialResolutionReported && module.diagnosticsLogger.isEnabled) {
                    feed.initialResolutionReported = true
                    reportVaftResolution(
                        feed = feed,
                        playlist = playlist,
                        blocked = blocked,
                        event = "resolution_wait_ready",
                        phase = DiagnosticsPhase.RESULT,
                        severity = DiagnosticsSeverity.INFO,
                        code = if (feed.published.lastOrNull()?.playerType == primaryType) "primary_media" else "replacement_media",
                        elapsedMs = (now - startedAtMs).coerceAtLeast(0L),
                        format = format,
                        fields = listOf(
                            DiagnosticsField(DiagnosticsFieldKey.RESOLUTION_REASON, "initial_empty"),
                            DiagnosticsField(DiagnosticsFieldKey.RESULT_COUNT, feed.published.size.toString()),
                        ),
                    )
                }
            }
            while (feed.published.size > 30) feed.published.removeAt(0)
            if (feed.fingerprints.size > 120) feed.fingerprints.clear()
            val first = feed.published.first()
            val publishedLast = feed.published.last()
            // Full segments are immutable. Part-only reloads still need fresh tags and
            // trailing parts, but their published window and relative offsets are unchanged.
            if (feed.visible.lastOrNull() !== publishedLast) {
                feed.visible = feed.published.toList()
                feed.visibleSegments = feed.visible.map {
                    it.segment.copyWith(it.epochUs - first.epochUs, it.discontinuity - first.discontinuity)
                }
            }
            val result = snapshot(playlist, feed)
            if (needsResolution) resolveAsync(feed, format, uri, playlist, blocked, now, resolutionReason)
            if (publishedLast.playerType != primaryType) refreshAlternateQuality(feed, format, now)
            if (VaftPlaylistCapture.isEnabled) {
                VaftPlaylistCapture.record(uri.toString(), buildString {
                    appendLine("#EXTM3U")
                    appendLine("#EXT-X-MEDIA-SEQUENCE:${first.sequence}")
                    appendLine("#EXT-X-PROGRAM-DATE-TIME:${Instant.ofEpochMilli(first.epochUs / 1_000L)}")
                    feed.published.forEach {
                        appendLine("#XTRA-DISCONTINUITY:${it.discontinuity}")
                        appendLine("#XTRA-PLAYER-TYPE:${it.playerType}")
                        appendLine("#EXTINF:${it.segment.durationUs / 1_000_000.0},")
                        appendLine(it.segment.url)
                    }
                    result.trailingParts.forEach {
                        appendLine("#EXT-X-PART:DURATION=${it.durationUs / 1_000_000.0},URI=\"${it.url}\"")
                    }
                }, "controlled_publish")
            }
            if (BuildConfig.DEBUG) {
                Log.d("XtraVaftFeed", "event=publish channel=$channel height=${format.height} sequence=${first.sequence} " +
                    "count=${feed.published.size} appended=${before?.let { publishedLast.sequence - it } ?: feed.published.size} " +
                    "withheld=${blocked.count { it }} alternate=${publishedLast.playerType != primaryType} " +
                    "startUs=${first.epochUs} endUs=${publishedLast.epochUs + publishedLast.segment.durationUs}")
            }
            result
        }
    }

    private fun resolveAsync(feed: Feed, format: Format, uri: Uri, primary: HlsMediaPlaylist,
                             blocked: List<Boolean>, now: Long, resolutionReason: String) {
        if (closed || feed.resolving?.isActive == true ||
            (feed.nextResolutionAttemptMs != Long.MIN_VALUE && now < feed.nextResolutionAttemptMs) ||
            (feed.lastSearchMs != Long.MIN_VALUE && now - feed.lastSearchMs < 500L)) return
        feed.lastSearchMs = now
        val probe = Feed(feed.fingerprints).also {
            it.published.addAll(feed.published)
            it.lastProgressMs = feed.lastProgressMs
        }
        val wanted = wantedFormat(format)
        val known = feed.candidate?.takeIf { it.format == null || (compatible(it.format, wanted) && it.format.height <= wanted.height) }
        val candidateStats = if (module.diagnosticsLogger.isEnabled) CandidateProbeStats() else null
        val primaryRanges = feed.primaryVaftRanges
        val attempt = ++feed.attempts
        val generation = feed.generation
        // Retain committed segments, but never publish cached prefetch while its refresh is pending.
        feed.candidate = null
        feed.resolving = scope.launch {
            val result = withTimeoutOrNull(resolutionTimeoutMs) {
                val primaryAnchor = contentAnchor(probe, primary, blocked)
                val before = probe.published.lastOrNull()?.sequence
                append(probe, primary, primaryType, blocked, primaryAnchor, format)
                if (probe.published.lastOrNull()?.sequence != before) {
                    Resolution(Candidate(primaryType, uri, primary), primaryAnchor, true)
                } else {
                    resolveReplacement(wanted, probe, known, candidateStats) ?: Resolution(null, null, false)
                }
            }
            val completedAtMs = elapsedRealtime()
            var retryDelayMs = 0L
            val isCurrentResult = synchronized(feed) {
                if (closed || generation != feed.generation) {
                    false
                } else {
                    feed.resolved = result ?: Resolution(null, null, false)
                    if (result?.candidate == null) {
                        retryDelayMs = feed.resolutionRetryDelayMs
                        feed.nextResolutionAttemptMs = completedAtMs + retryDelayMs
                        feed.resolutionRetryDelayMs = (retryDelayMs * 2L)
                            .coerceAtMost(VAFT_RESOLUTION_RETRY_MAX_DELAY_MS)
                    } else {
                        retryDelayMs = 0L
                        feed.nextResolutionAttemptMs = Long.MIN_VALUE
                        feed.resolutionRetryDelayMs = VAFT_RESOLUTION_RETRY_INITIAL_DELAY_MS
                    }
                    true
                }
            }
            if (!isCurrentResult) return@launch
            val outcome = when {
                result == null -> "timed_out"
                result.candidate == null -> "no_media"
                result.primary -> "primary_media"
                else -> "replacement_media"
            }
            // The outer deadline includes alignment and can cancel the inner
            // search before its own deadline. Its counts are only partial.
            val candidateOutcome = when {
                result == null -> "resolution_timeout"
                result.candidate == null -> candidateStats?.outcome()
                else -> null
            }
            val diagnosticOutcome = candidateOutcome?.let { "$outcome:$it" } ?: outcome
            val shouldReport = synchronized(feed) {
                if (!module.diagnosticsLogger.isEnabled) return@synchronized false
                val changed = feed.lastResolutionDiagnosticOutcome != diagnosticOutcome
                val intervalElapsed = feed.lastResolutionDiagnosticMs == Long.MIN_VALUE ||
                    completedAtMs - feed.lastResolutionDiagnosticMs >= VAFT_RESOLUTION_DIAGNOSTIC_INTERVAL_MS
                if (!changed && !intervalElapsed) return@synchronized false
                feed.lastResolutionDiagnosticOutcome = diagnosticOutcome
                feed.lastResolutionDiagnosticMs = completedAtMs
                true
            }
            if (shouldReport) {
                reportVaftResolution(
                    feed = feed,
                    playlist = primary,
                    blocked = blocked,
                    ranges = primaryRanges,
                    attempt = attempt,
                    event = "resolution_completed",
                    phase = if (result?.candidate != null) DiagnosticsPhase.RESULT else DiagnosticsPhase.EVENT,
                    severity = if (result?.candidate != null) DiagnosticsSeverity.INFO else DiagnosticsSeverity.WARN,
                    code = outcome,
                    elapsedMs = (completedAtMs - now).coerceAtLeast(0L),
                    format = format,
                    fields = listOf(
                        DiagnosticsField(DiagnosticsFieldKey.RESOLUTION_REASON, resolutionReason),
                        DiagnosticsField(DiagnosticsFieldKey.RESULT_COUNT, if (result?.candidate != null) "1" else "0"),
                        DiagnosticsField(DiagnosticsFieldKey.FEED_AGE_MS, (completedAtMs - feed.createdMs).coerceAtLeast(0L).toString()),
                        DiagnosticsField(DiagnosticsFieldKey.RETRY_DELAY_MS, retryDelayMs.toString()),
                    ) + candidateStats?.fields(candidateOutcome).orEmpty() +
                        listOfNotNull(
                            result?.candidate?.let {
                                DiagnosticsField(DiagnosticsFieldKey.SELECTED_PLAYER_TYPE, safePlayerType(it.playerType))
                            },
                            result?.candidate?.format?.let {
                                DiagnosticsField(DiagnosticsFieldKey.SELECTED_HEIGHT, it.height.toString())
                            },
                        ),
                )
            }
            if (BuildConfig.DEBUG) Log.d("XtraVaftFeed", "event=resolve_complete channel=$channel elapsedMs=${elapsedRealtime() - now} ready=${result?.candidate != null}")
        }
    }

    private fun safePlayerType(type: String) = type.takeIf { it in TwitchVaftController.PLAYER_TYPES } ?: "other"

    private fun reportVaftResolution(
        feed: Feed,
        playlist: HlsMediaPlaylist,
        blocked: List<Boolean>,
        ranges: List<VaftBoundaryObservation> = feed.primaryVaftRanges,
        attempt: Int = feed.attempts,
        event: String,
        phase: DiagnosticsPhase,
        severity: DiagnosticsSeverity,
        code: String,
        elapsedMs: Long?,
        format: Format,
        fields: List<DiagnosticsField>,
    ) {
        if (!module.diagnosticsLogger.isEnabled) return
        val (correlation, publishedCount) = synchronized(feed) {
            val id = feed.diagnosticId ?: module.diagnosticsLogger.newCorrelationId().also { feed.diagnosticId = it }
            id to feed.published.size
        }
        module.diagnosticsLogger.event(
            correlationId = correlation,
            parentCorrelationId = sourceId,
            category = DiagnosticsCategory.PLAYBACK,
            severity = severity,
            transport = DiagnosticsTransport.PLAYER,
            operation = "vaft_playlist",
            event = event,
            phase = phase,
            code = code,
            elapsedMs = elapsedMs,
            fields = listOf(
                DiagnosticsField(DiagnosticsFieldKey.PRIMARY_PLAYER_TYPE, safePlayerType(primaryType)),
                DiagnosticsField(DiagnosticsFieldKey.VIDEO_HEIGHT, format.height.toString()),
                DiagnosticsField(DiagnosticsFieldKey.ATTEMPT, attempt.toString()),
                DiagnosticsField(DiagnosticsFieldKey.PUBLISHED_SEGMENT_COUNT, publishedCount.toString()),
            ) + primaryPlaylistFields(playlist, blocked, ranges) + fields,
        )
    }

    private fun wantedFormat(format: Format): Format {
        val limit = alternateQualityLimit ?: return format
        // The selected primary track can still be at the previous, lower rung while
        // a manual quality change is taking effect. Keep the user's requested target
        // independent of that transient track selection so VAFT can probe upward.
        return if (format.height > 0) {
            format.buildUpon().setHeight(limit.first).setFrameRate(limit.second ?: format.frameRate).build()
        } else format
    }

    /** A fast healthy fallback must not cancel the search for a better rendition. */
    private fun refreshAlternateQuality(feed: Feed, format: Format, now: Long) {
        if (closed || feed.qualityRefresh?.isActive == true ||
            (feed.lastQualityRefreshMs != Long.MIN_VALUE && now - feed.lastQualityRefreshMs < 5_000L)) return
        val current = feed.published.lastOrNull() ?: return
        val currentFormat = current.format ?: return
        val wanted = wantedFormat(format)
        val generation = feed.generation
        val probe = Feed(feed.fingerprints).also {
            it.published.addAll(feed.published)
            it.lastProgressMs = feed.lastProgressMs
        }
        feed.lastQualityRefreshMs = now
        feed.qualityRefresh = scope.launch {
            withTimeoutOrNull(8_000L) {
                val belowTarget = currentFormat.height < wanted.height ||
                    (currentFormat.height == wanted.height && currentFormat.frameRate < wanted.frameRate)
                if (BuildConfig.DEBUG) Log.d("XtraVaftFeed",
                    "event=quality_upgrade_probe channel=$channel current=${currentFormat.height}p${currentFormat.frameRate.toInt()} " +
                        "target=${wanted.height}p${wanted.frameRate.toInt()} eligible=$belowTarget")
                // Playback recovery takes priority over populating the menu. Save a
                // usable result before slower catalog inspection can exhaust this job.
                val result = if (belowTarget) {
                    findCandidate(wanted, probe, currentFormat)?.let { usableReplacement(probe, it) }
                } else null
                synchronized(feed) {
                    if (!closed && generation == feed.generation) feed.improved = result
                }
                if (BuildConfig.DEBUG) Log.d("XtraVaftFeed",
                    "event=quality_upgrade_result channel=$channel current=${currentFormat.height}p${currentFormat.frameRate.toInt()} " +
                        "target=${wanted.height}p${wanted.frameRate.toInt()} candidate=${result?.candidate?.format?.let { "${it.height}p${it.frameRate.toInt()}" } ?: "none"}")
                val master = candidateMaster(current.playerType)
                if (master != null) {
                    // Only offer renditions whose current media playlist was inspected.
                    val inspected = coroutineScope {
                        master.variants.filter { compatible(it.format, format) }.map { variant -> async {
                            if (variant.format.height >= 1440 && highRenditionCoolingDown(current.playerType)) {
                                return@async variant.format to null
                            }
                            val playable = try {
                                withTimeoutOrNull(1_500L) { fetch(variant.url) as? HlsMediaPlaylist }
                                    ?.let { it.segments.isNotEmpty() && marked(it).lastOrNull() == false }
                            } catch (error: CancellationException) { throw error } catch (_: IOException) { null }
                            variant.format to playable
                        } }.awaitAll()
                    }
                    val previous = replacementCatalogs[current.playerType].orEmpty()
                    replacementCatalogs[current.playerType] = inspected.mapNotNull { (format, playable) ->
                        format.takeIf { playable == true || (playable == null && format in previous) }
                    }.distinct()
                }
            }
        }
    }

    private fun compatible(candidate: Format, wanted: Format): Boolean {
        if ((candidate.height > 0) != (wanted.height > 0)) return false
        if (candidate.height <= 0) return candidate.codecs?.substringBefore('.') == wanted.codecs?.substringBefore('.')
        val requested = MimeTypes.getVideoMediaMimeType(wanted.codecs)
        val offered = MimeTypes.getVideoMediaMimeType(candidate.codecs)
        // Media3 recognizes both HEVC sample entries and audio-first codec lists.
        // Never infer compatibility between two different unknown codec strings.
        return if (requested != null) requested == offered else candidate.codecs == wanted.codecs
    }

    private suspend fun candidateMaster(type: String, stats: CandidateProbeStats? = null): HlsMultivariantPlaylist? {
        val cached = candidateMasters[type]
        val now = elapsedRealtime()
        if (cached != null && now - cached.fetchedMs < 10_000L) {
            stats?.cachedMasters?.incrementAndGet()
            return cached.playlist
        }
        return try {
            val prefs = context.prefs()
            val includeToken = type !in TwitchVaftController.EXTRA_PLAYER_TYPES &&
                prefs.getBoolean(Settings.TOKEN_INCLUDE_TOKEN_STREAM, true)
            val url = module.playerRepository.loadStreamPlaylistUrl(
                context, prefs.getString(Settings.NETWORK_LIBRARY, Settings.OKHTTP),
                TwitchApiHelper.getGQLHeaders(context, includeToken),
                channel, false, deviceId, type, prefs.getString(Settings.TOKEN_SUPPORTED_CODECS, "av1,h265,h264"),
                prefs.getBoolean(Settings.PROXY_PLAYBACK_ACCESS_TOKEN, false), prefs.httpProxyHost(), prefs.httpProxyPort(),
                prefs.getString(Settings.PROXY_USER, null), prefs.getString(Settings.PROXY_PASSWORD, null), lowLatency = lowLatency,
            )
            (fetch(Uri.parse(url)) as? HlsMultivariantPlaylist)?.also {
                candidateMasters[type] = CachedMaster(it, now)
            } ?: run {
                stats?.failures?.count("master_wrong_kind")
                if (cached != null) stats?.staleMasters?.incrementAndGet()
                cached?.playlist
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            stats?.failures?.count("master_${probeFailure(error)}")
            if (cached != null) stats?.staleMasters?.incrementAndGet()
            stats?.masterFetchErrorCount?.incrementAndGet()
            cached?.playlist
        }
    }

    private suspend fun resolveReplacement(
        format: Format,
        feed: Feed,
        known: Candidate?,
        stats: CandidateProbeStats? = null,
    ): Resolution? = coroutineScope {
        val results = Channel<Resolution?>(Channel.UNLIMITED)
        val jobs = mutableListOf<Job>()
        val now = elapsedRealtime()
        val routes = synchronized(warmRoutes) {
            warmRoutes.values.filter {
                now - it.verifiedMs < 60_000L && it.uri != known?.uri &&
                    compatible(it.format, format) && it.format.height <= format.height
            }.sortedByDescending { it.format.height }.distinctBy { it.uri }
        }
        fun refresh(type: String, uri: Uri, rendition: Format?, cached: WarmRoute?) = launch {
            if (known != null && cached != null) delay(100L)
            val result = withTimeoutOrNull(2_000L) {
                try {
                    (fetch(uri) as? HlsMediaPlaylist)?.let {
                        usableReplacement(feed, Candidate(type, uri, it, rendition), allowCurrentTail = cached == null)
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: IOException) {
                    stats?.failures?.count("refresh_${probeFailure(error)}")
                    null
                }
            }
            if (result == null) synchronized(warmRoutes) {
                val entry = warmRoutes[type]
                if (entry?.uri == uri && entry.verifiedMs <= now) warmRoutes.remove(type)
            }
            results.trySend(result)
        }
        if (known != null) jobs += refresh(known.playerType, known.uri, known.format, null)
        for (route in routes) jobs += refresh(route.type, route.uri, route.format, route)
        jobs += launch {
            // A healthy cached route gets a short head start. A slow or stale route
            // must not hold up the other player types for its whole timeout.
            if (known != null || routes.isNotEmpty()) delay(150L)
            results.send(findCandidate(format, feed, stats = stats)?.let { usableReplacement(feed, it) })
        }
        try {
            repeat(jobs.size) {
                results.receive()?.let { result ->
                    result.candidate?.let(::remember)
                    return@coroutineScope result
                }
            }
            null
        } finally {
            jobs.forEach { it.cancel() }
            results.close()
        }
    }

    private suspend fun usableReplacement(feed: Feed, candidate: Candidate, allowCurrentTail: Boolean = false): Resolution? {
        val blocked = marked(candidate.playlist)
        if (blocked.lastOrNull() != false) return null
        val anchor = contentAnchor(feed, candidate.playlist, blocked)
        val probe = Feed(feed.fingerprints).also {
            it.published.addAll(feed.published)
            it.lastProgressMs = feed.lastProgressMs
        }
        val before = probe.published.lastOrNull()?.sequence
        append(probe, candidate.playlist, candidate.playerType, blocked, anchor, candidate.format)
        recoverExpiredWindow(probe, candidate.playlist, blocked, elapsedRealtime(), candidate.playerType, candidate.format)
        val currentTail = feed.published.lastOrNull()
        // A fresh response may still end at the current tail while the next segment
        // is being produced. Keep that healthy route and its verified trailing parts.
        val refreshedTail = allowCurrentTail && currentTail != null && currentTail.playerType == candidate.playerType &&
            candidate.playlist.segments.lastOrNull()?.let { identity(candidate.playlist, it) } == currentTail.identity
        return if (probe.published.lastOrNull()?.sequence != before || refreshedTail) Resolution(candidate, anchor, false) else null
    }

    private fun recoverExpiredWindow(feed: Feed, raw: HlsMediaPlaylist, blocked: List<Boolean>, now: Long,
                                     type: String = primaryType, format: Format? = null) {
        val previous = feed.published.lastOrNull() ?: return
        if (!raw.hasProgramDateTime) return
        val first = raw.segments.firstOrNull() ?: return
        val index = maxOf(blocked.indexOfLast { it } + 1, raw.segments.size - 3)
        if (index >= raw.segments.size) return
        val preferences = context.prefs()
        val prioritizeLive = preferences.isVaftEnabled() &&
            preferences.getString(Settings.PLAYER_VAFT_PLAYBACK_PRIORITY,
                Settings.VAFT_PRIORITY_LIVE) == Settings.VAFT_PRIORITY_LIVE
        val previousEndUs = previous.epochUs + previous.segment.durationUs
        if (prioritizeLive) {
            // Only jump to a verified clean suffix which is meaningfully newer.
            // Comparing the source clock also catches delay retained by content alignment.
            if (raw.startTimeUs + raw.segments[index].relativeStartTimeUs < previousEndUs + 6_000_000L) return
        } else {
            if (now - feed.lastProgressMs < 8_000L ||
                raw.startTimeUs + first.relativeStartTimeUs <= previousEndUs + 2_000L) return
        }
        val replacement = Feed(feed.fingerprints)
        append(replacement, raw, type, blocked, format = format)
        val fresh = replacement.published.dropWhile { it.epochUs < raw.startTimeUs + raw.segments[index].relativeStartTimeUs }
        if (fresh.isEmpty()) return
        // Keep the old sequence available until the player receives the new timeline
        // and seeks. Evicting it here races the loader into BEHIND_LIVE_WINDOW.
        if (!prioritizeLive) feed.published.clear()
        feed.generation++
        feed.resolving?.cancel()
        feed.candidate = null
        feed.resolved = null
        feed.nextResolutionAttemptMs = Long.MIN_VALUE
        feed.resolutionRetryDelayMs = VAFT_RESOLUTION_RETRY_INITIAL_DELAY_MS
        feed.published.addAll(fresh.mapIndexed { offset, item -> item.copy(
            sequence = previous.sequence + offset + 1, discontinuity = previous.discontinuity + 1,
        ) })
        feed.recoveryEpochUs = fresh.first().epochUs
        feed.recoveryAtWindowEnd = prioritizeLive
        feed.lastProgressMs = now
        if (BuildConfig.DEBUG) Log.d("XtraVaftFeed", "event=${if (prioritizeLive) "live_priority_recovery" else "expired_window_recovery"} channel=$channel")
    }

    private fun route(uri: Uri): String = uri.buildUpon().clearQuery().build().toString()

    private fun HlsMediaPlaylist.isMarked(
        segment: HlsMediaPlaylist.Segment,
        ranges: List<VaftBoundaryObservation>,
    ): Boolean = TwitchVaftDetector.isVaftTitle(segment.title) || (hasProgramDateTime && ranges.any {
        it.overlapsSegment(startTimeUs + segment.relativeStartTimeUs, segment.durationUs)
    })

    private fun marked(
        playlist: HlsMediaPlaylist,
        stats: CandidateProbeStats? = null,
        ranges: List<VaftBoundaryObservation> = TwitchVaftDetector.dateRanges(playlist),
    ): List<Boolean> {
        val blocked = playlist.segments.map { playlist.isMarked(it, ranges) }
        if (stats != null && blocked.lastOrNull() == true) {
            val tail = playlist.segments.last()
            val title = TwitchVaftDetector.titleEvidence(tail.title)
            val range = playlist.hasProgramDateTime && ranges.any {
                it.overlapsSegment(playlist.startTimeUs + tail.relativeStartTimeUs, tail.durationUs)
            }
            stats.signals.count(if (range) "${title}_with_range" else title)
        }
        return blocked
    }

    private fun identity(playlist: HlsMediaPlaylist, segment: HlsMediaPlaylist.Segment): String {
        val path = UriUtil.resolveToUri(playlist.baseUri, segment.url).path
        return "$path:${segment.byteRangeOffset}:${segment.byteRangeLength}:${segment.durationUs}"
    }

    private fun append(feed: Feed, playlist: HlsMediaPlaylist, type: String, blocked: List<Boolean>,
                       contentAnchor: Pair<Int, Published>? = null, format: Format? = null): Boolean {
        val input = playlist.segments
        if (input.isEmpty()) return false
        // The usual low-latency reload adds parts but no complete segment.
        // Match the newest segment before allocating an index of the whole window.
        if (contentAnchor == null && feed.published.lastOrNull()?.identity == identity(playlist, input.last())) return false
        val liveBase = liveSequenceBase(playlist)
        val known = feed.published.associateByTo(HashMap()) { it.identity }
        var overlap = contentAnchor?.second
        val overlapIndex = contentAnchor?.first ?: if (known.isEmpty()) -1 else input.indexOfLast {
            overlap = known[identity(playlist, it)]
            overlap != null
        }
        var firstIndex = if (overlap != null) overlapIndex + 1 else 0
        if (feed.published.isEmpty()) firstIndex = blocked.indexOfLast { it } + 1
        val origin = overlap?.let { it.epochUs - input[overlapIndex].relativeStartTimeUs }
            ?: playlist.startTimeUs
        for (index in firstIndex until input.size) {
            val segment = input[index]
            val key = identity(playlist, segment)
            if (key in known) continue
            val previous = feed.published.lastOrNull()
            val proposed = origin + segment.relativeStartTimeUs
            val nextEpoch = previous?.let { it.epochUs + it.segment.durationUs } ?: proposed
            if (blocked[index] && (previous == null || proposed + segment.durationUs > nextEpoch + 2_000L)) return true
            if (previous != null && abs(proposed - nextEpoch) > 2_000L) {
                if (proposed < nextEpoch) continue
                if (BuildConfig.DEBUG) Log.d("XtraVaftFeed", "event=wait_for_continuity channel=$channel deltaUs=${proposed - nextEpoch}")
                break
            }
            val sourceDiscontinuity = playlist.discontinuitySequence + segment.relativeDiscontinuitySequence
            val discontinuity = (previous?.discontinuity ?: 0) + if (previous != null &&
                ((previous.playerType == type && previous.sourceDiscontinuity != sourceDiscontinuity) ||
                    (previous.playerType != type && overlap == null) ||
                    (previous.format != null && format != null &&
                        (previous.format.height != format.height || previous.format.frameRate != format.frameRate ||
                            previous.format.codecs != format.codecs)))) 1 else 0
            val published = Published(key, nextEpoch, previous?.sequence?.plus(1) ?: playlist.mediaSequence + index,
                discontinuity, sourceDiscontinuity, type, absolute(playlist.baseUri, segment), format,
                if (type != primaryType) replacementCatalogs[type] else null, liveBase?.plus(index))
            feed.published += published
            known[key] = published
        }
        return false
    }

    // Twitch emits one base for the window. Do not extrapolate across an
    // inserted ad, delta update or discontinuity where numbering can diverge.
    private fun liveSequenceBase(playlist: HlsMediaPlaylist): Long? {
        if (!playlist.hasProgramDateTime || playlist.tags.any { it.startsWith("#EXT-X-SKIP:") }) return null
        val tag = playlist.tags.singleOrNull { it.startsWith("#EXT-X-TWITCH-LIVE-SEQUENCE:") } ?: return null
        return tag.substringAfter(':').trim().toLongOrNull()?.takeIf {
            it >= 0 && it == playlist.mediaSequence && playlist.segments.all { segment -> segment.relativeDiscontinuitySequence == 0 }
        }
    }

    /** Signed paths can differ for the same transport bytes. Only inspect a switch boundary. */
    private suspend fun contentAnchor(feed: Feed, playlist: HlsMediaPlaylist, blocked: List<Boolean>): Pair<Int, Published>? {
        if (feed.published.isEmpty()) return null
        val known = feed.published.mapTo(HashSet()) { it.identity }
        if (playlist.segments.any { identity(playlist, it) in known }) return null
        val inputs = playlist.segments.indices.filter { !blocked[it] }.takeLast(3)
        if (inputs.isEmpty()) return null
        val outputs = feed.published.takeLast(3)
        val base = liveSequenceBase(playlist)
        if (base != null) {
            for (index in inputs.asReversed()) {
                val segment = playlist.segments[index]
                if (segment.hasGapTag) continue
                val epoch = playlist.startTimeUs + segment.relativeStartTimeUs
                val match = outputs.lastOrNull {
                    !it.segment.hasGapTag && it.liveSequence == base + index && it.segment.durationUs == segment.durationUs &&
                        abs(it.epochUs - epoch) <= 2_000L
                }
                if (match != null) return index to match
            }
        }
        return withTimeoutOrNull(1_500L) {
            coroutineScope {
                val incoming = inputs.map { index -> async {
                    index to fingerprint(feed, absolute(playlist.baseUri, playlist.segments[index]))
                } }
                val previous = outputs.map { item -> async { item to fingerprint(feed, item.segment) } }
                val incomingValues = incoming.awaitAll()
                val previousValues = previous.awaitAll()
                incomingValues.asReversed().firstNotNullOfOrNull { (index, digest) ->
                    digest?.let { value -> previousValues.lastOrNull { (item, known) ->
                        known == value && item.segment.durationUs == playlist.segments[index].durationUs
                    }?.first?.let { index to it } }
                }?.also {
                    if (BuildConfig.DEBUG) Log.d("XtraVaftFeed", "event=content_overlap channel=$channel sequence=${it.second.sequence}")
                }
            }
        }
    }

    private suspend fun fingerprint(feed: Feed, segment: HlsMediaPlaylist.Segment): String? {
        if (segment.hasGapTag || segment.fullSegmentEncryptionKeyUri != null) return null
        val key = "${segment.url}:${segment.byteRangeOffset}:${segment.byteRangeLength}"
        feed.fingerprints[key]?.let { return it }
        return try {
            runInterruptible(Dispatchers.IO) {
                val source = network.createDataSource()
                try {
                    val limit = minOf(65_536L, segment.byteRangeLength.takeIf { it > 0 } ?: 65_536L)
                    source.open(DataSpec.Builder().setUri(segment.url).setPosition(segment.byteRangeOffset).setLength(limit).build())
                    val bytes = ByteArrayOutputStream()
                    val buffer = ByteArray(8 * 1024)
                    var remaining = limit
                    var count = 0L
                    while (remaining > 0 && !Thread.currentThread().isInterrupted) {
                        val size = source.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                        if (size == C.RESULT_END_OF_INPUT) break
                        bytes.write(buffer, 0, size)
                        remaining -= size
                        count += size
                    }
                    if (count < 188L) null else {
                        val prefix = bytes.toByteArray()
                        val clocks = segment.initializationSegment?.let { init ->
                            val initKey = "${init.url}:${init.byteRangeOffset}:${init.byteRangeLength}"
                            if (initializationClocks.size > 120) initializationClocks.clear()
                            initializationClocks[initKey] ?: readInitializationClocks(init).also { initializationClocks[initKey] = it }
                        }.orEmpty()
                        FragmentedMp4Clock.signature(prefix, clocks) ?: TransportStreamClock.signature(prefix) ?: "$count:" + MessageDigest.getInstance("SHA-256")
                            .digest(prefix).joinToString("") { "%02x".format(it) }
                    }
                } finally { runCatching { source.close() } }
            }?.also { feed.fingerprints[key] = it }
        } catch (error: CancellationException) { throw error } catch (_: IOException) { null }
    }

    private fun readInitializationClocks(segment: HlsMediaPlaylist.Segment): Map<Long, FragmentedMp4Clock.Track> {
        val source = network.createDataSource()
        return try {
            source.open(DataSpec.Builder().setUri(segment.url).setPosition(segment.byteRangeOffset)
                .setLength(segment.byteRangeLength.takeIf { it > 0 } ?: C.LENGTH_UNSET.toLong()).build())
            val bytes = ByteArrayOutputStream()
            val buffer = ByteArray(4 * 1024)
            while (bytes.size() < 65_536) {
                val size = source.read(buffer, 0, minOf(buffer.size, 65_536 - bytes.size()))
                if (size == C.RESULT_END_OF_INPUT) break
                bytes.write(buffer, 0, size)
            }
            FragmentedMp4Clock.tracks(bytes.toByteArray())
        } finally { runCatching { source.close() } }
    }

    private fun absolute(base: String, segment: HlsMediaPlaylist.Segment): HlsMediaPlaylist.Segment =
        HlsMediaPlaylist.Segment(
            UriUtil.resolve(base, segment.url), segment.initializationSegment?.let { absolute(base, it) },
            segment.title, segment.durationUs, segment.relativeDiscontinuitySequence, segment.relativeStartTimeUs,
            segment.drmInitData, segment.fullSegmentEncryptionKeyUri?.let { UriUtil.resolve(base, it) },
            segment.encryptionIV, segment.byteRangeOffset, segment.byteRangeLength, segment.hasGapTag, emptyList(),
        )

    private fun snapshot(raw: HlsMediaPlaylist, feed: Feed): HlsMediaPlaylist {
        val published = feed.visible
        val first = published.first()
        val last = published.last()
        val tail = if (last.playerType == primaryType) raw else feed.candidate?.playlist
        // Parts retain their source sequence. Only expose the next part after the exact published tail.
        val parts = tail?.takeIf {
            lowLatency && !it.hasEndTag && it.trailingParts.isNotEmpty() &&
                it.segments.lastOrNull()?.let { segment -> identity(it, segment) } == last.identity
        }?.let { source ->
            val sourceLast = source.segments.last()
            val ranges = if (source === raw) feed.primaryVaftRanges else TwitchVaftDetector.dateRanges(source)
            if (source.isMarked(sourceLast, ranges)) return@let null
            val origin = last.epochUs - sourceLast.relativeStartTimeUs
            source.trailingParts.takeWhile { part ->
                val start = source.startTimeUs + part.relativeStartTimeUs
                !part.hasGapTag && (!source.hasProgramDateTime || ranges.none {
                    it.epochStartTimeUs != null && start + part.durationUs > it.epochStartTimeUs &&
                        (it.epochEndTimeUs == null || start < it.epochEndTimeUs)
                })
            }.map { part ->
                HlsMediaPlaylist.Part(
                    UriUtil.resolve(source.baseUri, part.url), part.initializationSegment?.let { absolute(source.baseUri, it) },
                    part.durationUs, last.discontinuity - first.discontinuity +
                        part.relativeDiscontinuitySequence - sourceLast.relativeDiscontinuitySequence,
                    origin + part.relativeStartTimeUs - first.epochUs, part.drmInitData,
                    part.fullSegmentEncryptionKeyUri?.let { UriUtil.resolve(source.baseUri, it) }, part.encryptionIV,
                    part.byteRangeOffset, part.byteRangeLength, part.hasGapTag, part.isIndependent, part.isPreload,
                )
            }
        }.orEmpty()
        if (BuildConfig.DEBUG && parts.isNotEmpty()) Log.d("XtraVaftFeed", "event=prefetch_publish channel=$channel parts=${parts.size}")
        return HlsMediaPlaylist(
            // Keep the source tags available to playback diagnostics; the published segments are filtered separately.
            raw.playlistType, raw.baseUri, raw.tags, C.TIME_UNSET, false, first.epochUs,
            true, first.discontinuity, first.sequence, raw.version,
            ((published.maxOf { it.segment.durationUs } + 999_999L) / 1_000_000L) * 1_000_000L,
            tail?.partTargetDurationUs?.takeIf { parts.isNotEmpty() } ?: C.TIME_UNSET,
            raw.hasIndependentSegments,
            raw.hasEndTag && published.last().identity == raw.segments.lastOrNull()?.let { identity(raw, it) },
            raw.hasProgramDateTime, raw.protectionSchemes,
            feed.visibleSegments,
            parts, HlsMediaPlaylist.ServerControl(C.TIME_UNSET, false, C.TIME_UNSET, C.TIME_UNSET, false),
            emptyMap(), emptyList(), raw.lastSeenInitSegment,
        )
    }

    private suspend fun findCandidate(
        wanted: Format,
        feed: Feed,
        betterThan: Format? = null,
        stats: CandidateProbeStats? = null,
    ): Candidate? {
        val deadline = elapsedRealtime() + 7_000L
        return coroutineScope {
            val results = Channel<Candidate?>(Channel.UNLIMITED)
            val types = TwitchVaftController.PLAYER_TYPES.filter { it != primaryType }
            stats?.playerTypeCount?.set(types.size)
            val jobs = types.map { type -> launch {
                val candidate = try {
                    // Avoid doubling token traffic on the normal healthy path.
                    if (type in TwitchVaftController.EXTRA_PLAYER_TYPES) delay(600L)
                    val master = candidateMaster(type, stats)
                    // Skip repeat upgrade probes, but keep the high rung as a
                    // last resort if every lower rendition fails during recovery.
                    val preferLower = wanted.height >= 1440 && highRenditionCoolingDown(type)
                    if (master == null) stats?.masterMissCount?.incrementAndGet()
                    val compatibleVariants = master?.variants?.filter {
                        // Keep codec compatibility and media kind; a lower temporary rung is usable.
                        compatible(it.format, wanted) &&
                            !(preferLower && betterThan != null && it.format.height >= 1440) &&
                            (wanted.height <= 0 || it.format.height <= wanted.height) &&
                            (betterThan == null || it.format.height > betterThan.height ||
                                (it.format.height == betterThan.height && it.format.frameRate > betterThan.frameRate))
                    }?.sortedWith(compareBy(
                        { if (preferLower && it.format.height >= 1440) 1 else 0 },
                        { abs(it.format.height - wanted.height) },
                        { abs(it.format.frameRate - wanted.frameRate) },
                        { abs(it.format.bitrate.toLong() - wanted.bitrate) },
                    ))
                    if (master != null && master.variants.isEmpty()) {
                        stats?.emptyMasters?.incrementAndGet()
                    } else if (master != null && compatibleVariants.isNullOrEmpty()) {
                        stats?.noCompatibleRenditionCount?.incrementAndGet()
                    }
                    var selectedCandidate: Candidate? = null
                    for (selected in compatibleVariants.orEmpty()) {
                        stats?.renditionCount?.incrementAndGet()
                        val source = try {
                            val fetched = withTimeoutOrNull(1_500L) { fetch(selected.url) }
                            if (fetched !is HlsMediaPlaylist) {
                                stats?.failures?.count(if (fetched == null) "media_timeout" else "media_wrong_kind")
                            }
                            fetched as? HlsMediaPlaylist
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: IOException) {
                            stats?.failures?.count("media_${probeFailure(error)}")
                            // One failed rendition must not hide the healthy rungs
                            // below it, including during a background upgrade.
                            if (BuildConfig.DEBUG) Log.d("XtraVaftFeed",
                                "event=rendition_probe_failed channel=$channel playerType=$type height=${selected.format.height}")
                            null
                        }
                        if (source != null) {
                            if (source.segments.isEmpty()) {
                                if (source.trailingParts.isEmpty()) {
                                    stats?.emptyPlaylistCount?.incrementAndGet()
                                } else {
                                    stats?.partOnlyPlaylistCount?.incrementAndGet()
                                }
                                continue
                            }
                            val blocked = marked(source, stats)
                            if (blocked.lastOrNull() != false) {
                                if (selected.format.height >= 1440) highMisses[type] = elapsedRealtime()
                                stats?.blockedTailCount?.incrementAndGet()
                                continue
                            }
                            val probe = Feed(feed.fingerprints).also {
                                it.published.addAll(feed.published)
                                it.lastProgressMs = feed.lastProgressMs
                            }
                            val before = probe.published.lastOrNull()?.sequence
                            append(probe, source, type, blocked, contentAnchor(feed, source, blocked))
                            recoverExpiredWindow(probe, source, blocked, elapsedRealtime(), type, selected.format)
                            if (probe.published.lastOrNull()?.sequence != before) {
                                replacementCatalogs[type] = (replacementCatalogs[type].orEmpty() + selected.format).distinct()
                                if (selected.format.height >= 1440) highMisses.remove(type)
                                selectedCandidate = Candidate(type, selected.url, source, selected.format)
                                remember(selectedCandidate)
                                break
                            } else {
                                stats?.timelineMissCount?.incrementAndGet()
                            }
                        } else {
                            if (selected.format.height >= 1440) highMisses[type] = elapsedRealtime()
                            stats?.fetchErrorCount?.incrementAndGet()
                        }
                    }
                    selectedCandidate
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    stats?.failures?.count("probe_${probeFailure(error)}")
                    stats?.fetchErrorCount?.incrementAndGet()
                    null
                }
                stats?.completedTypes?.incrementAndGet()
                results.trySend(candidate)
            } }
            var best: Candidate? = null
            var settleDeadline = deadline
            try {
                repeat(types.size) {
                    val remaining = settleDeadline - elapsedRealtime()
                    if (remaining <= 0) {
                        if (best == null) stats?.deadlineReached = true
                        return@coroutineScope best
                    }
                    // Retain a healthy result when slower player types time out.
                    val response = withTimeoutOrNull(remaining) { results.receive() }
                    response?.let { candidate ->
                        if (BuildConfig.DEBUG) Log.d("XtraVaftFeed", "event=candidate_ready channel=$channel playerType=${candidate.playerType} height=${candidate.format?.height}")
                        val previous = best?.format
                        val next = candidate.format
                        if (best == null || (next != null && previous != null &&
                            (next.height > previous.height || (next.height == previous.height && next.frameRate > previous.frameRate)))) {
                            best = candidate
                        }
                        if (next != null && next.height == wanted.height &&
                            (wanted.frameRate <= 0 || next.frameRate >= wanted.frameRate)) return@coroutineScope best
                        // A short grace chooses a higher healthy rung without
                        // holding playback for a slow or failing player type.
                        settleDeadline = minOf(settleDeadline, elapsedRealtime() + 200L)
                    }
                }
                if (best == null && elapsedRealtime() >= deadline && stats != null &&
                    stats.completedTypes.get() < types.size) stats.deadlineReached = true
                best
            } finally { jobs.forEach { it.cancel() }; results.close() }
        }
    }

    private suspend fun fetch(uri: Uri): HlsPlaylist = runInterruptible(Dispatchers.IO) {
        val source = network.createDataSource()
        try {
            source.open(DataSpec(uri))
            val bytes = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (!Thread.currentThread().isInterrupted) {
                val size = source.read(buffer, 0, buffer.size)
                if (size == C.RESULT_END_OF_INPUT) break
                bytes.write(buffer, 0, size)
                if (bytes.size() > 512 * 1024) throw IOException("Live playlist exceeds the capture limit")
            }
            TwitchHlsPlaylistParserFactory(lowLatencyEnabled = lowLatency).createPlaylistParser()
                .parse(source.uri ?: uri, ByteArrayInputStream(bytes.toByteArray()))
        } finally { runCatching { source.close() } }
    }
}
