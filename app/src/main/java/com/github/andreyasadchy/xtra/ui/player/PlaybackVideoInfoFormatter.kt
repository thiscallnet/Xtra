package com.github.andreyasadchy.xtra.ui.player

import android.content.Context
import android.os.Build
import android.os.Process
import com.github.andreyasadchy.xtra.BuildConfig
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.util.BuildMetadata
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import java.util.Locale
import kotlin.math.roundToLong

data class PlaybackVideoViewMetrics(
    val viewportWidth: Int? = null,
    val viewportHeight: Int? = null,
    val renderSurface: String? = null,
)

internal data class VideoInfoRow(
    val name: String,
    val value: String,
    val copyValue: String? = null,
)

private fun MutableList<VideoInfoRow>.add(row: Pair<String, String>) {
    add(VideoInfoRow(row.first, row.second))
}

internal fun formatVideoResolution(width: Int?, height: Int?): String {
    return if (width != null && width > 0 && height != null && height > 0) {
        "$width × $height"
    } else {
        UNKNOWN_VALUE
    }
}

internal fun formatVideoFrameRate(frameRate: Float?): String {
    if (frameRate == null || !frameRate.isFinite() || frameRate <= 0f) {
        return UNKNOWN_VALUE
    }
    return "${formatDecimal(frameRate.toDouble(), 2)} fps"
}

internal fun formatBitrate(bitsPerSecond: Long?): String {
    if (bitsPerSecond == null || bitsPerSecond <= 0L) {
        return UNKNOWN_VALUE
    }
    return if (bitsPerSecond >= 10_000_000L) {
        "${formatDecimal(bitsPerSecond / 1_000_000.0, 1)} Mbps"
    } else {
        "${(bitsPerSecond / 1_000.0).roundToLong()} Kbps"
    }
}

internal fun firstPositiveBitrate(vararg bitrates: Int): Int? =
    bitrates.firstOrNull { it > 0 }

internal fun formatDurationMs(durationMs: Long?): String {
    if (durationMs == null || durationMs < 0L || durationMs == androidx.media3.common.C.TIME_UNSET) {
        return UNKNOWN_VALUE
    }
    return "${formatDecimal(durationMs / 1_000.0, 1)} s"
}

internal fun videoInfoRows(
    info: PlaybackVideoInfo,
    viewMetrics: PlaybackVideoViewMetrics,
    context: Context,
): List<VideoInfoRow> = buildList {
    add(context.getString(R.string.video_info_download_resolution) to formatVideoResolution(info.selectedVideoWidth, info.selectedVideoHeight))
    add(context.getString(R.string.video_info_render_resolution) to formatVideoResolution(info.renderedVideoWidth, info.renderedVideoHeight))
    add(context.getString(R.string.video_info_viewport_resolution) to formatVideoResolution(viewMetrics.viewportWidth, viewMetrics.viewportHeight))
    add(context.getString(R.string.video_info_download_bitrate) to formatBitrate(info.videoBitrate?.toLong()))
    add(context.getString(R.string.video_info_bandwidth_estimate) to formatBitrate(info.bandwidthEstimateBitsPerSecond))
    add(context.getString(R.string.video_info_fps) to formatVideoFrameRate(info.videoFrameRate))
    add(context.getString(R.string.video_info_skipped_frames) to info.droppedVideoFrames.toString())
    add(context.getString(R.string.video_info_buffer_size) to formatDurationMs(info.bufferMs))
    add(context.getString(R.string.video_info_latency_to_broadcaster) to formatDurationMs(info.liveOffsetMs))

    val codecs = listOfNotNull(info.videoCodec, info.audioCodec)
        .filter { it.isNotBlank() }
        .joinToString(", ")
    add(context.getString(R.string.video_info_codecs) to codecs.ifBlank { UNKNOWN_VALUE })
    add(context.getString(R.string.video_info_protocol) to info.contentProtocol.orUnknown())
    val source = when (info.vaftPlayerType) {
        "site" -> R.string.vaft_source_site
        "popout" -> R.string.vaft_source_popout
        "mobile_web" -> R.string.vaft_source_mobile
        "embed" -> R.string.vaft_source_embed
        "autoplay" -> R.string.vaft_source_autoplay
        else -> null
    }
    if (source != null) add(context.getString(R.string.video_info_vaft_source) to context.getString(source))
    val proxyRoute = formatAppProxyRoute(
        info.appProxyRoute,
        info.appProxyServer,
        info.lastStreamRequestType,
        context,
    )
    val proxyRouteForCopy = formatAppProxyRoute(
        info.appProxyRoute,
        proxyServer = null,
        requestType = info.lastStreamRequestType,
        context = context,
    )
    add(VideoInfoRow(context.getString(R.string.video_info_app_playlist_proxy_route), proxyRoute, proxyRouteForCopy))
    add(context.getString(R.string.video_info_current_playback_url) to info.currentPlaybackUrl.orUnknown())
    add(context.getString(R.string.video_info_latency_mode) to latencyMode(info, context))
    add(context.getString(R.string.video_info_render_surface) to viewMetrics.renderSurface.orUnknown())

    val decoder = info.videoDecoderName?.takeIf { it.isNotBlank() }?.let { name ->
        when (info.videoDecoderHardwareAccelerated) {
            true -> context.getString(R.string.video_info_hardware_decoder, name)
            false -> context.getString(R.string.video_info_software_decoder, name)
            null -> name
        }
    }
    add(context.getString(R.string.video_info_video_decoder) to decoder.orUnknown())
    add(context.getString(R.string.video_info_network_backend) to info.networkBackend.orUnknown())
    add(context.getString(R.string.video_info_http_transport) to info.negotiatedProtocol.orUnknown())
    add(context.getString(R.string.video_info_container) to info.hlsContainer.orUnknown())
    add(context.getString(R.string.video_info_media3_version) to info.media3Version.orUnknown())
    add(context.getString(R.string.video_info_hls_target_duration) to formatDurationMs(info.declaredTargetDurationMs))
    add(context.getString(R.string.video_info_effective_reload_target) to formatDurationMs(info.effectiveReloadTargetDurationMs))
    add(context.getString(R.string.video_info_average_segment_duration) to formatDurationMs(info.averageSegmentDurationMs))
    add(context.getString(R.string.video_info_part_target_duration) to formatDurationMs(info.partTargetDurationMs))
    add(context.getString(R.string.video_info_twitch_prefetch) to twitchPrefetchState(info, context))
    add(context.getString(R.string.video_info_manifest_requests) to info.manifestLoadCount.toString())
    add(context.getString(R.string.video_info_media_chunk_requests) to info.mediaLoadCount.toString())
    add(context.getString(R.string.video_info_last_video_request_error) to formatRecentLoadError(info, context))
}

internal fun formatRecentLoadError(info: PlaybackVideoInfo, context: Context): String {
    if (info.lastLoadErrorType == null && info.lastLoadErrorHttpStatus == null) return UNKNOWN_VALUE
    return buildList {
        info.lastLoadErrorHttpStatus?.let { add("HTTP $it") }
        info.lastLoadErrorType?.takeIf { it.isNotBlank() }?.let(::add)
        info.lastLoadErrorRequestType?.takeIf { it.isNotBlank() }?.let(::add)
        info.lastLoadErrorAgeMs?.let { ageMs ->
            if (ageMs >= 0L) add(context.getString(R.string.video_info_ago, formatDurationMs(ageMs)))
        }
    }.joinToString(" · ").ifBlank { UNKNOWN_VALUE }
}

internal fun formatAppProxyRoute(
    route: String?,
    proxyServer: String?,
    requestType: String?,
    context: Context,
): String {
    val routeValue = when (route) {
    "PROXY" -> proxyServer?.takeIf { it.isNotBlank() }
        ?.let { context.getString(R.string.video_info_proxy_confirmed_with_server, it) }
        ?: context.getString(R.string.video_info_proxy_confirmed)
    "DIRECT" -> context.getString(R.string.video_info_direct_confirmed)
    "NOT_TARGETED" -> context.getString(R.string.video_info_not_targeted_for_request)
    "UNKNOWN" -> context.getString(R.string.video_info_unknown_cached_unavailable)
    else -> context.getString(R.string.video_info_unknown_playlist_request)
    }
    return requestType?.takeIf { it.isNotBlank() }?.let { "$routeValue · $it" } ?: routeValue
}

internal fun latencyMode(info: PlaybackVideoInfo, context: Context): String {
    if (!info.isLiveContent) return UNKNOWN_VALUE
    return when {
        info.lowLatencyRequested && info.twitchPrefetchActive == true ->
            context.getString(R.string.video_info_low_latency_prefetch_active)
        info.lowLatencyRequested -> context.getString(R.string.video_info_low_latency)
        else -> context.getString(R.string.video_info_normal)
    }
}

internal fun twitchPrefetchState(info: PlaybackVideoInfo, context: Context): String = when {
    info.twitchPrefetchSuppressed == true -> context.getString(R.string.video_info_prefetch_suppressed)
    info.twitchPrefetchActive == true -> context.getString(R.string.video_info_active)
    info.twitchPrefetchPresent == true -> context.getString(R.string.video_info_present)
    info.twitchPrefetchPresent == false -> context.getString(R.string.video_info_not_present)
    else -> UNKNOWN_VALUE
}

internal fun PlaybackVideoInfo.toSanitizedText(
    viewMetrics: PlaybackVideoViewMetrics,
    context: Context,
): String = videoInfoRows(this, viewMetrics, context).joinToString("\n") { row ->
    val value = row.copyValue ?: row.value
    "${row.name}: ${sanitizeVideoInfoValue(value)}"
} + "\n" + context.playbackRuntimeDetails()

// Collect only when a report is copied. A 64-bit phone may run the 32-bit APK.
internal fun Context.playbackRuntimeDetails(): String {
    val runtime = Runtime.getRuntime()
    val used = runtime.totalMemory() - runtime.freeMemory()
    val mib = 1024L * 1024L
    val bits = if (Process.is64Bit()) 64 else 32
    val arch = System.getProperty("os.arch")?.takeIf { it.matches(Regex("[A-Za-z0-9_.-]+")) } ?: "unknown"
    val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"
    return "app=${BuildConfig.VERSION_NAME} build=${BuildMetadata.ciBuildNumber} Android API=${Build.VERSION.SDK_INT}\n" +
        "processBits=$bits processArch=$arch devicePreferredAbi=$abi\n" +
        "nativeHlsRequested=${prefs().getBoolean(C.PLAYER_NATIVE_HLS, false)} " +
        "javaHeapUsedMiB=${used / mib} javaHeapLimitMiB=${runtime.maxMemory() / mib} " +
        "nativeHeapAllocatedMiB=${android.os.Debug.getNativeHeapAllocatedSize() / mib}"
}

internal fun sanitizeVideoInfoValue(value: String): String {
    return value
        .replace(SENSITIVE_URL_PATTERN, "<redacted>")
        .replace(SENSITIVE_PARAMETER_PATTERN, "<redacted>")
}

private fun String?.orUnknown(): String = this?.takeIf { it.isNotBlank() } ?: UNKNOWN_VALUE

private fun formatDecimal(value: Double, maxFractionDigits: Int): String {
    return String.format(Locale.US, "%.${maxFractionDigits}f", value)
        .trimEnd('0')
        .trimEnd('.')
}

private const val UNKNOWN_VALUE = "—"
private val SENSITIVE_URL_PATTERN = Regex("(?i)\\b(?:https?|wss?)://\\S+")
private val SENSITIVE_PARAMETER_PATTERN = Regex(
    "(?i)\\b(?:access[_-]?token|token|sig|cookie|authorization)\\s*[:=]\\s*[^\\s,;]+",
)
