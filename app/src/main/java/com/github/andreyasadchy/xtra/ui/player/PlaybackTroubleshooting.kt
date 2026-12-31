package com.github.andreyasadchy.xtra.ui.player

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.media3.common.PlaybackException
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsCategory
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsFilter
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsFormatter
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsLogger
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.httpProxyEnabled
import com.github.andreyasadchy.xtra.util.prefs

internal enum class PlaybackTroubleshooterAction {
    TRY_AUTO,
    CHOOSE_QUALITY,
    RETRY_STREAM,
}

internal data class PlaybackTroubleshootingAssessment(
    val title: String,
    val message: String,
    val action: PlaybackTroubleshooterAction,
)

private const val PLAYBACK_TROUBLESHOOTER_RECENT_ERROR_MAX_AGE_MS = 45_000L
private const val PLAYBACK_TROUBLESHOOTER_BANDWIDTH_RATIO = 0.9

internal fun Context.assessPlaybackTroubleshooting(
    viewModel: Media3PlayerViewModel,
    info: PlaybackVideoInfo?,
    playerError: PlaybackException?,
): PlaybackTroubleshootingAssessment {
    val connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    val activeNetwork = connectivityManager?.activeNetwork
    val networkCapabilities = if (connectivityManager != null && activeNetwork != null) {
        connectivityManager.getNetworkCapabilities(activeNetwork)
    } else {
        null
    }
    if (connectivityManager != null && activeNetwork == null) {
        return PlaybackTroubleshootingAssessment(
            title = getString(R.string.playback_troubleshoot_no_network_title),
            message = getString(R.string.playback_troubleshoot_no_network),
            action = PlaybackTroubleshooterAction.RETRY_STREAM,
        )
    }
    if (connectivityManager != null && (networkCapabilities == null ||
        !networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
        !networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    )) {
        return PlaybackTroubleshootingAssessment(
            title = getString(R.string.playback_troubleshoot_unvalidated_network_title),
            message = getString(R.string.playback_troubleshoot_unvalidated_network),
            action = PlaybackTroubleshooterAction.RETRY_STREAM,
        )
    }

    val errorCode = playerError?.errorCodeName.orEmpty().uppercase()
    if (errorCode.contains("DECODING")) {
        return PlaybackTroubleshootingAssessment(
            title = getString(R.string.playback_troubleshoot_decoder_error_title),
            message = getString(R.string.playback_troubleshoot_decoder_error),
            action = PlaybackTroubleshooterAction.CHOOSE_QUALITY,
        )
    }

    val recentLoadError = info?.takeIf {
        it.lastLoadErrorAgeMs != null && it.lastLoadErrorAgeMs in 0L..PLAYBACK_TROUBLESHOOTER_RECENT_ERROR_MAX_AGE_MS
    }
    val httpStatus = recentLoadError?.lastLoadErrorHttpStatus
    if (httpStatus != null) {
        return PlaybackTroubleshootingAssessment(
            title = getString(R.string.playback_troubleshoot_http_error_title),
            message = getString(R.string.playback_troubleshoot_http_error, httpStatus),
            action = PlaybackTroubleshooterAction.RETRY_STREAM,
        )
    }

    val loadErrorType = recentLoadError?.lastLoadErrorType
    val playerErrorTypes = generateSequence<Throwable>(playerError) { it.cause }
        .map { it.javaClass.simpleName }
        .toSet()
    if (loadErrorType == "FileSystemException" || "FileSystemException" in playerErrorTypes) {
        return PlaybackTroubleshootingAssessment(
            title = getString(R.string.playback_troubleshoot_file_io_error_title),
            message = getString(R.string.playback_troubleshoot_file_io_error),
            action = PlaybackTroubleshooterAction.RETRY_STREAM,
        )
    }
    if (loadErrorType?.endsWith("WaitingForVerifiedMediaException") == true) {
        return PlaybackTroubleshootingAssessment(
            title = getString(R.string.playback_troubleshoot_verified_media_title),
            message = getString(
                if (info.lowLatencyRequested) {
                    R.string.playback_troubleshoot_verified_media_low_latency
                } else {
                    R.string.playback_troubleshoot_verified_media
                },
            ),
            action = PlaybackTroubleshooterAction.RETRY_STREAM,
        )
    }
    val networkErrorMessage = when {
        loadErrorType == "UnknownHostException" -> getString(R.string.playback_troubleshoot_dns_error)
        loadErrorType == "SocketTimeoutException" || errorCode.contains("NETWORK_CONNECTION_TIMEOUT") ->
            getString(R.string.playback_troubleshoot_timeout_error)
        loadErrorType == "ConnectException" || errorCode.contains("NETWORK_CONNECTION_FAILED") ->
            getString(R.string.playback_troubleshoot_connect_error)
        loadErrorType == "SSLException" || loadErrorType == "SSLHandshakeException" ->
            getString(R.string.playback_troubleshoot_tls_error)
        else -> null
    }
    if (networkErrorMessage != null) {
        return PlaybackTroubleshootingAssessment(
            title = getString(R.string.playback_troubleshoot_network_error_title),
            message = getString(R.string.playback_troubleshoot_network_error, networkErrorMessage),
            action = PlaybackTroubleshooterAction.RETRY_STREAM,
        )
    }
    if (loadErrorType != null) {
        return PlaybackTroubleshootingAssessment(
            title = getString(R.string.playback_troubleshoot_request_error_title),
            message = getString(R.string.playback_troubleshoot_request_error),
            action = PlaybackTroubleshooterAction.RETRY_STREAM,
        )
    }

    val estimatedBandwidth = info?.bandwidthEstimateBitsPerSecond?.takeIf { it > 0L }
    val selectedBitrate = info?.videoBitrate?.toLong()?.takeIf { it > 0L }
        ?: viewModel.confirmedVideoQuality?.bitrate?.toLong()?.takeIf { it > 0L }
        ?: viewModel.quality?.bitrate?.toLong()?.takeIf { it > 0L }
    if (estimatedBandwidth != null && selectedBitrate != null &&
        estimatedBandwidth.toDouble() < selectedBitrate.toDouble() * PLAYBACK_TROUBLESHOOTER_BANDWIDTH_RATIO
    ) {
        return PlaybackTroubleshootingAssessment(
            title = getString(R.string.playback_troubleshoot_low_bandwidth_title),
            message = getString(
                R.string.playback_troubleshoot_low_bandwidth,
            ),
            action = PlaybackTroubleshooterAction.TRY_AUTO,
        )
    }

    return PlaybackTroubleshootingAssessment(
        title = getString(R.string.playback_troubleshoot_unknown_cause_title),
        message = getString(R.string.playback_troubleshoot_unknown_cause),
        action = PlaybackTroubleshooterAction.RETRY_STREAM,
    )
}

internal fun Context.playbackTroubleshooterRouteLabel(route: String?): String = when (route?.uppercase()) {
    "PROXY" -> getString(R.string.playback_troubleshoot_proxy_route)
    "DIRECT" -> getString(R.string.playback_troubleshoot_direct_route)
    "NOT_TARGETED" -> getString(R.string.playback_troubleshoot_not_targeted_route)
    else -> getString(R.string.playback_troubleshoot_unknown_value)
}

internal fun Context.playbackTroubleshootingReport(
    viewModel: Media3PlayerViewModel,
    diagnosticsLogger: DiagnosticsLogger,
    trigger: String,
    assessment: PlaybackTroubleshootingAssessment,
    playerError: PlaybackException?,
    info: PlaybackVideoInfo?,
    viewMetrics: PlaybackVideoViewMetrics,
): String = buildString {
    val playerErrorCauses = generateSequence<Throwable>(playerError) { it.cause }
        .map { it.javaClass.simpleName }
        .take(6)
        .joinToString(">")
    val environment = diagnosticsLogger.environment()
    appendLine(getString(R.string.playback_troubleshoot_copy_header))
    appendLine("trigger=$trigger")
    appendLine("assessment=${assessment.message}")
    appendLine("playerError=${playerError?.errorCodeName ?: "unknown"} causeChain=${playerErrorCauses.ifBlank { "unknown" }}")
    appendLine("app=${environment.appVersion} build=${environment.appBuild} Android API=${environment.androidApi}")
    appendLine("device=${environment.deviceModel}")
    appendLine("directConnectionTest=${viewModel.directConnectionTest}")
    appendLine("httpProxyEnabled=${prefs().httpProxyEnabled()}")
    appendLine("streamProxyConfigured=${prefs().getBoolean(C.PLAYER_STREAM_PROXY, false)}")
    appendLine("customStreamProxyEnabled=${viewModel.useCustomProxy}")
    appendLine("fallbackPlaylistProxyActive=${viewModel.usingProxy}")
    appendLine(
        "proxyPlaybackAccessTokenEnabled=" +
            prefs().getBoolean(C.PROXY_PLAYBACK_ACCESS_TOKEN, false),
    )
    appendLine("customStreamProxyIndex=${if (viewModel.useCustomProxy) viewModel.customStreamProxyIndex else "none"}")
    appendLine(
        "lastPlaylistRequestRoute=${info?.appProxyRoute ?: "unknown"} " +
            "requestType=${info?.lastStreamRequestType ?: "unknown"}",
    )
    appendLine(info?.toSanitizedText(viewMetrics, this@playbackTroubleshootingReport) ?: getString(R.string.playback_troubleshoot_details_unavailable))
    appendLine()
    appendLine(getString(R.string.playback_troubleshoot_recent_logs))
    val playbackLogs = diagnosticsLogger.snapshot(
        DiagnosticsFilter(categories = setOf(DiagnosticsCategory.PLAYBACK)),
    ).take(80).asReversed()
    if (playbackLogs.isEmpty()) {
        append(getString(R.string.playback_troubleshoot_logs_not_captured))
    } else {
        playbackLogs.forEach { appendLine(DiagnosticsFormatter.formatEntry(it)) }
    }
}
