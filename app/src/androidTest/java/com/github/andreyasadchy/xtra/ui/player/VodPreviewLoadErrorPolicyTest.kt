package com.github.andreyasadchy.xtra.ui.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo
import java.io.IOException
import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(UnstableApi::class)
class VodPreviewLoadErrorPolicyTest {
    private val playlist = Uri.parse("https://cdn.example/video/720p60/index-dvr.m3u8")
    private val delegate = DefaultLoadErrorHandlingPolicy(6)
    private val policy = VodPreviewLoadErrorPolicy(delegate, playlist)

    @Test fun rejectedInitialGuessFallsBackWithoutRetrying() {
        for (code in listOf(401, 403, 404, 410)) {
            assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(failure(code)))
        }
    }

    @Test fun preservesNetworkRetriesAndOtherRequests() {
        for (error in listOf(
            failure(429), failure(503), failure(exception = SocketTimeoutException()),
            failure(403, type = C.DATA_TYPE_MEDIA),
            failure(404, uri = Uri.parse("https://cdn.example/master.m3u8")),
        )) {
            assertEquals(delegate.getRetryDelayMsFor(error), policy.getRetryDelayMsFor(error))
        }
    }

    @Test fun ongoingArchiveRefreshKeepsNormalRetriesEvenAtTheSameUrl() {
        policy.onPlaylistParsed()
        val error = failure(403)
        assertEquals(delegate.getRetryDelayMsFor(error), policy.getRetryDelayMsFor(error))
    }

    private fun failure(
        status: Int = 0,
        type: Int = C.DATA_TYPE_MANIFEST,
        uri: Uri = playlist,
        exception: IOException? = null,
    ): LoadErrorInfo {
        val spec = DataSpec(uri)
        return LoadErrorInfo(
            LoadEventInfo.Builder(1L, spec, 0L).build(),
            MediaLoadData(type),
            exception ?: HttpDataSource.InvalidResponseCodeException(status, null, null, emptyMap(), spec, byteArrayOf()),
            2,
        )
    }
}
