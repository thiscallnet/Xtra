package com.github.andreyasadchy.xtra.ui.download

import com.github.andreyasadchy.xtra.model.ui.OfflineVideo
import com.github.andreyasadchy.xtra.util.VodAvailability
import com.github.andreyasadchy.xtra.util.vodAvailability
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class VodRecoveryTest {
    private val saved = "https://old.example/v/720p60/index-dvr.m3u8?sig=expired"
    private val rotated = "https://cdn.example/v/720p60/index-dvr.m3u8?sig=new&b=2"
    private fun master(url: String) = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=2000\n$url\n"

    @Test fun onlyAdvertisedMatchingHttpsRenditionsAreEligible() {
        assertEquals(rotated, refreshedRendition(saved, master(rotated)))
        assertNull(refreshedRendition(saved, master(rotated.replace("720p60", "chunked"))))
        assertNull(refreshedRendition(saved, master(rotated.replace("/v/", "/other/"))))
        assertNull(refreshedRendition(saved, master(rotated.replace("https:", "http:"))))
        assertNull(refreshedRendition(saved, "#EXTM3U\n#EXT-X-SESSION-DATA:URI=\"$rotated\"\n$rotated"))
    }

    @Test fun resumesFromLastCommittedSegmentAfterExpiry() = runBlocking {
        val video = OfflineVideo(progress = 1, bytes = 12L, duration = 30000L, sourceStartPosition = 0, maxProgress = 3)
        val requests = mutableListOf<Pair<String, Int>>()
        downloadWithVodRefresh(saved, "42", { id ->
            assertEquals("42", id)
            master(rotated)
        }) { url ->
            validateVodRange(video, 3, 0, 30000)
            while (video.progress < 3) {
                requests += url to video.progress
                if (url == saved && video.progress == 2) checkVodResponse(403)
                video.progress++
                video.bytes += 12
            }
        }
        assertEquals(listOf(saved to 1, saved to 2, rotated to 2), requests)
        assertEquals(36L, video.bytes)
    }

    @Test fun secondRejectionIsTerminalAndUsesLatestReason() {
        var refreshes = 0
        val error = assertThrows(VodSourceFailure::class.java) {
            runBlocking {
                downloadWithVodRefresh(saved, "42", { refreshes++; master(rotated) }) {
                    checkVodResponse(if (it == saved) 401 else 410)
                }
            }
        }
        assertEquals(1, refreshes)
        assertEquals(VodAvailability.UNAVAILABLE, error.reason)
    }

    @Test fun noRefreshForCancellationTransientErrorsOrMissingId() {
        for (error in listOf(CancellationException(), IOException(), VodSourceFailure(VodAvailability.RESTRICTED))) {
            assertThrows(error.javaClass) {
                runBlocking {
                    val id = if (error is VodSourceFailure) null else "42"
                    downloadWithVodRefresh(saved, id, { error("unexpected refresh") }) { throw error }
                }
            }
        }
        assertEquals(VodAvailability.RESTRICTED, vodAvailability(403))
        assertEquals(VodAvailability.UNAVAILABLE, vodAvailability(404))
        assertNull(vodAvailability(503))
        assertThrows(IOException::class.java) { checkVodResponse(206) }
    }

    @Test fun rejectEmptyOrChangedRangesBeforeWriting() {
        val video = OfflineVideo(progress = 2, maxProgress = 3, sourceStartPosition = 10000, duration = 30000)
        assertThrows(IOException::class.java) { validateVodRange(OfflineVideo(), 0, -1, 0) }
        assertThrows(IOException::class.java) { validateVodRange(video, 3, 0, 30000) }
        assertThrows(IOException::class.java) { validateVodRange(video, 3, 10000, 29999) }
        assertThrows(IOException::class.java) { validateVodRange(video, 2, 10000, 30000) }
        assertEquals(2, video.progress)
    }
}
