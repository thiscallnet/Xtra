package com.github.andreyasadchy.xtra.ui.player

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsFormatter
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsLogger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlaybackVideoDiagnosticsBundleTest {
    @Test
    fun copiedReportDistinguishesProcessFromDeviceWithoutExposingEndpoints() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val report = PlaybackVideoInfo(
            currentPlaybackUrl = "https://private.example/stream.m3u8?token=private-value",
            appProxyRoute = "PROXY", appProxyServer = "private.example:8080",
            videoDecoderName = "fixture.decoder", videoDecoderHardwareAccelerated = true,
        ).toSanitizedText(PlaybackVideoViewMetrics(), context)
        val bits = if (android.os.Process.is64Bit()) 64 else 32
        assertTrue(report.contains("processBits=$bits "))
        assertTrue(report.contains("devicePreferredAbi=${android.os.Build.SUPPORTED_ABIS.first()}"))
        assertTrue(report.contains("processArch="))
        assertTrue(report.contains("nativeHlsRequested="))
        assertTrue(report.contains("javaHeapLimitMiB="))
        assertTrue(report.contains("nativeHeapAllocatedMiB="))
        assertTrue(report.contains("fixture.decoder"))
        assertFalse(report.contains("private.example"))
        assertFalse(report.contains("private-value"))
    }

    @Test
    fun missingSnapshotAndSettingsExportBothIdentifyTheRunningProcess() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val snapshot: PlaybackVideoInfo? = null
        val report = snapshot.toSanitizedText(PlaybackVideoViewMetrics(), context)
        val export = DiagnosticsFormatter.formatAll(emptyList(), DiagnosticsLogger(context).environment())
        val bits = if (android.os.Process.is64Bit()) 64 else 32
        assertTrue(report.contains(context.getString(R.string.playback_troubleshoot_details_unavailable)))
        assertTrue(report.contains("javaHeapLimitMiB="))
        for (text in listOf(report, export)) {
            assertTrue(text.contains("processBits=$bits "))
            assertTrue(text.contains("devicePreferredAbi=${android.os.Build.SUPPORTED_ABIS.first()}"))
            assertTrue(text.contains("build="))
        }
    }

    @Test
    fun videoInfoBundleRoundTripPreservesNullableAndScalarFields() {
        val original = PlaybackVideoInfo(
            vaftPlayerType = "mobile_web",
            selectedVideoWidth = 1920,
            selectedVideoHeight = 1080,
            renderedVideoWidth = 1920,
            renderedVideoHeight = 1080,
            videoFrameRate = 59.94f,
            videoBitrate = 4_489_000,
            bandwidthEstimateBitsPerSecond = 223_000_000L,
            videoCodec = "avc1.64002A",
            videoMimeType = "video/avc",
            audioCodec = "mp4a.40.2",
            audioMimeType = "audio/mp4",
            videoDecoderName = "c2.mtk.avc.decoder",
            videoDecoderHardwareAccelerated = true,
            droppedVideoFrames = 7L,
            bufferMs = 2_500L,
            liveOffsetMs = 1_750L,
            networkBackend = "Cronet",
            negotiatedProtocol = "h3",
            contentProtocol = "HLS",
            isLiveContent = true,
            hlsContainer = "MPEG-TS",
            lowLatencyRequested = true,
            twitchPrefetchPresent = true,
            twitchPrefetchActive = false,
            declaredTargetDurationMs = 6_000L,
            effectiveReloadTargetDurationMs = 2_000L,
            averageSegmentDurationMs = 2_001L,
            partTargetDurationMs = 2_001L,
            manifestLoadCount = 4L,
            manifestBytesLoaded = 3_000L,
            mediaLoadCount = 12L,
            mediaBytesLoaded = 9_000_000L,
            media3Version = "1.11.0",
        )

        assertEquals(original, PlaybackVideoInfo.fromBundle(original.toBundle()))
    }
}
