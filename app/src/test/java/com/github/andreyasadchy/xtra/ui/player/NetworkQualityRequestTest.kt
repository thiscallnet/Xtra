package com.github.andreyasadchy.xtra.ui.player

import com.github.andreyasadchy.xtra.ui.player.PlayerQualityNetworkProfile.CELLULAR
import com.github.andreyasadchy.xtra.ui.player.PlayerQualityNetworkProfile.WIFI
import com.github.andreyasadchy.xtra.model.VideoQuality
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkQualityRequestTest {
    private val request = NetworkQualityRequest()

    private val master = StreamQualityCatalogIdentity("live", "live.m3u8", true, "master.m3u8")
    private val tracks = master.copy(trackRows = setOf(LiveTrackRow("720p60", null, null, 60f)))
    private val rewind = directRewindCatalog("rewind", "720p60.m3u8")

    @Test
    fun manualChoiceWinsEvenWhenCancelledValidationReturnsPlayable() = runBlocking {
        val validation = RewindQualityValidation()
        val result = CompletableDeferred<Boolean>()
        var selected = "720p60"
        val automatic = launch(start = CoroutineStart.UNDISPATCHED) {
            if (validation.validate { withContext(NonCancellable) { result.await() } }) {
                selected = "360p"
            }
        }
        val cancelled = validation.cancelIfValidating(automatic)
        selected = "480p"
        result.complete(true)
        automatic.join()
        assertTrue(cancelled)
        assertEquals("480p", selected)
    }

    @Test
    fun completedValidationCannotCancelAnAlreadySentSwitch() = runBlocking {
        val validation = RewindQualityValidation()
        val response = CompletableDeferred<Unit>()
        val switch = launch(start = CoroutineStart.UNDISPATCHED) {
            if (validation.validate { true }) response.await()
        }
        assertFalse(validation.cancelIfValidating(switch))
        response.complete(Unit)
        switch.join()
        assertFalse(switch.isCancelled)
    }

    @Test
    fun cellularDuringDirectRewindReevaluatesTheFallbackOnReturnToLive() {
        val partial = listOf(VideoQuality("720p60"))
        val live = partial + VideoQuality("360p")
        fun resolve(catalog: StreamQualityCatalogIdentity, rows: List<VideoQuality>) =
            request.takeFor(catalog)?.let { rows.networkVideoQuality(if (it == CELLULAR) "360" else "720p60")?.name }

        request.request(WIFI)
        assertEquals("720p60", resolve(tracks, partial))
        request.request(CELLULAR)
        assertEquals("720p60", resolve(rewind, partial))
        assertNull(resolve(rewind, partial))
        assertEquals("360p", resolve(master, live))
        assertNull(resolve(master, live))
    }

    @Test
    fun temporaryTracksAllowPlaybackWithoutLosingTheTarget() {
        request.request(CELLULAR)
        assertEquals(CELLULAR, request.takeFor(tracks))
        assertEquals(CELLULAR, request.takeFor(master))
        assertNull(request.takeFor(master))
    }

    @Test
    fun latestNetworkWinsDuringSourceSwitch() {
        request.request(CELLULAR)
        assertEquals(CELLULAR, request.takeFor(rewind))
        request.request(WIFI)
        assertEquals(WIFI, request.takeFor(rewind))
        assertEquals(WIFI, request.takeFor(master))
    }

    @Test
    fun manualChoiceCancelsDeferredDefault() {
        request.request(CELLULAR)
        request.takeFor(rewind)
        request.cancel()
        assertNull(request.takeFor(master))
    }
}
