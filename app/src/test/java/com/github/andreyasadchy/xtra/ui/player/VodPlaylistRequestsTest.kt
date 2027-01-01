package com.github.andreyasadchy.xtra.ui.player

import com.github.andreyasadchy.xtra.model.VideoQuality
import com.github.andreyasadchy.xtra.repository.VodPlaybackSource
import com.github.andreyasadchy.xtra.repository.permitsVodPreview
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class VodPlaylistRequestsTest {
    private val authorized = VodPlaybackSource("master", emptyList(), previewAllowed = true)
    private val preview = "https://cdn.example/video/storyboards/123-preview.webm"

    @Test fun onlyAnExplicitUnrestrictedResponseForThisVodEnablesPreviewStartup() = runBlocking {
        fun access() = JSONObject("""{"vod_id":123,"authorization":{"forbidden":false},"chansub":{"restricted_bitrates":[]}}""")
        assertTrue(permitsVodPreview("123", "fixture", access()))
        assertFalse(permitsVodPreview("123", null, access()))
        for (denied in listOf(
            null,
            JSONObject(),
            access().put("vod_id", 124),
            access().put("authorization", JSONObject().put("forbidden", true)),
            access().put("authorization", JSONObject()),
            access().put("chansub", JSONObject()),
            access().put("chansub", JSONObject("""{"restricted_bitrates":["chunked"]}""")),
        )) {
            val requests = VodPlaylistRequests()
            val request = requests.begin(1234, null)
            requests.load(request) {
                VodPlaybackSource("master", emptyList(), permitsVodPreview("123", "fixture", denied))
            }
            val source = requireNotNull(requests.result.value).result.getOrThrow()
            val candidates = requests.previewQualities(request, source, preview, "archive")
            assertTrue(candidates.isEmpty())
            assertNull(requests.selectPreview(candidates, "1440p60", null))
            assertNull(requests.pickerRequest())
            assertFalse(requests.usingPreview)
        }
    }

    @Test fun attachmentRequiresCurrentSourceAndRestoresPickerAndRecovery() {
        val requests = VodPlaylistRequests()
        val source = "https://cdn.example/video/720p60/index-dvr.m3u8"
        assertNull(requests.attachPreview(preview, "archive", "other", null))
        assertNull(requests.pickerRequest())
        val attached = requireNotNull(requests.attachPreview(preview, "archive", source, null))
        assertEquals("720p60", attached.name)
        assertEquals(source, attached.url)
        assertTrue(requests.usingPreview)
        val picker = requireNotNull(requests.pickerRequest())
        requests.begin(1234) { true }
        assertFalse(requests.accepts(picker))
        assertNull(requests.attachPreview(preview, "archive", source, null))
    }

    @Test fun startupUsesStoryboardButFailureAndManualRetryUseMaster() = runBlocking {
        val requests = VodPlaylistRequests()
        val initial = requests.begin(1234, null)
        val qualities = requests.previewQualities(initial, authorized, "$preview?size=small", "archive")
        assertEquals("https://cdn.example/video/chunked/index-dvr.m3u8", qualities.first().url)
        assertEquals("https://cdn.example/video/audio_only/index-dvr.m3u8", qualities.last().url)
        assertEquals("720p60", requests.selectPreview(qualities, preferredStartupQuality("saved", "720p60"), null)?.name)
        assertTrue(requests.usingPreview)
        val fallback = requests.begin(initial.position) { true }
        assertTrue(requests.previewQualities(fallback, authorized, preview, "archive").isEmpty())
        assertNull(requests.pickerRequest())
        requests.load(fallback) { error("offline") }
        val retry = requests.begin(fallback.position, requests.retryGuard(fallback))
        assertTrue(requests.previewQualities(retry, authorized, preview, "archive").isEmpty())
        assertTrue(requests.previewQualities(initial, authorized, preview, "archive").isEmpty())
        assertEquals(initial.position, retry.position)
        requests.masterStarted(null)
        assertFalse(requests.usingPreview)
    }

    @Test fun restoringAnOlderCatalogOnlyAdoptsTheExactPlayingRendition() {
        val saved = listOf(
            VideoQuality("auto", url = "master"),
            VideoQuality("720p60", url = "current"),
            VideoQuality("1440p60", url = "unavailable"),
        )
        val requests = VodPlaylistRequests()
        assertNull(requests.attachPreview(null, null, "master", saved))
        assertNull(requests.attachPreview(null, null, "unknown", saved))
        assertSame(saved[1], requests.attachPreview(null, null, "current", saved))
        assertTrue(requests.usingPreview)
        assertTrue(requests.pickerRequest() != null)
    }

    @Test fun previewPickerCanSwitchToAutoAndRejectsLateCatalogAfterRefresh() {
        val requests = VodPlaylistRequests()
        val startup = requests.begin(1234, null)
        val inferred = requests.previewQualities(startup, authorized, preview, "archive")
        requests.selectPreview(inferred, "720p60", null)
        assertSame(startup, requests.pickerRequest())
        val catalog = playerQualityOptions(listOf(VideoQuality("720p60", url = "real")))
        assertEquals("auto", catalog.first().name)
        assertFalse(catalog.any { it.name == "1080p60" })
        requests.begin(5678) { true }
        assertNull(requests.pickerRequest())
    }

    @Test fun recoveryPreservesExplicitSelectionWithoutReusingFailedUrl() {
        for (name in listOf("480p30", "audio_only")) {
            val requests = VodPlaylistRequests()
            val inferred = requests.previewQualities(requests.begin(0, null), authorized, preview, "archive")
            requests.selectPreview(inferred, "720p60", null)
            val explicit = inferred.first { it.name == name }
            val pending = requests.masterStarted(explicit)
            assertEquals(name, pending?.name)
            assertNull(pending?.url)
            val fresh = VideoQuality(name.removeSuffix("30"), url = "fresh")
            val catalog = playerQualityOptions(listOf(VideoQuality("720p60"), fresh))
            assertEquals("fresh", requests.consumeRecoveryQuality(catalog)?.url)
            assertFalse(requests.recoveringQuality)
            requests.masterStarted(explicit)
            assertNull(requests.consumeRecoveryQuality(listOf(VideoQuality("720p60"))))
        }
    }

    @Test fun configuredSavedAndRestoredAutoNeedTheAdaptiveMaster() {
        val requests = VodPlaylistRequests()
        val qualities = requests.previewQualities(requests.begin(null, null), authorized, preview, "archive")
        assertNull(requests.selectPreview(qualities, preferredStartupQuality("auto", "720p60"), null))
        assertNull(requests.selectPreview(qualities, preferredStartupQuality("saved", "auto"), null))
        assertNull(requests.selectPreview(qualities, preferredStartupQuality("720p60", "source"), "auto"))
        assertNull(requests.selectPreview(qualities, preferredStartupQuality("720p60", "source"), "chat_only"))
        assertNull(requests.selectPreview(qualities, preferredStartupQuality("unknown", "source"), null))
        assertFalse(requests.usingPreview)
    }

    @Test fun fixedRenditionsAreCalculatedLocallyForArchiveAndHighlight() {
        val expected = listOf(
            "chunked", "1440p60", "1440p30", "1080p60", "1080p30", "720p60", "720p30",
            "480p60", "480p30", "360p30", "160p30", "144p30", "high", "medium", "low", "mobile", "audio_only",
        )
        for (type in listOf("archive", "highlight")) {
            val requests = VodPlaylistRequests()
            val root = "https://storyboards.example/channel_storyboards_123"
            val catalog = requests.previewQualities(
                requests.begin(0L, null), authorized, "$root/storyboards/123-preview.webm?size=small#frame", type,
            )
            val file = if (type == "archive") "index-dvr.m3u8" else "highlight-123.m3u8"
            assertEquals(expected.map { "$root/$it/$file" }, catalog.map { it.url })
            for (quality in expected) {
                val selected = requireNotNull(requests.selectPreview(catalog, quality, null))
                assertEquals(if (quality == "chunked") "source" else quality, selected.name)
                assertEquals("$root/$quality/$file", selected.url)
            }
        }
    }

    @Test fun fixedQualityUsesMatchingPreviewIncludingRestoredSelection() {
        val requests = VodPlaylistRequests()
        val qualities = requests.previewQualities(requests.begin(null, null), authorized, preview, "archive")
        assertEquals("source", requests.selectPreview(qualities, preferredStartupQuality("Source", "auto"), null)?.name)
        assertEquals("720p30", requests.selectPreview(qualities, preferredStartupQuality("720", "auto"), null)?.name)
        assertEquals("720p60", requests.selectPreview(qualities, preferredStartupQuality("auto", "auto"), "720p60")?.name)
        assertTrue(requests.usingPreview)
    }

    @Test fun highlightUsesVideoNumberFromStoryboard() {
        val requests = VodPlaylistRequests()
        val qualities = requests.previewQualities(requests.begin(null, null), authorized, preview, "HIGHLIGHT")
        assertEquals("https://cdn.example/video/chunked/highlight-123.m3u8", qualities.first().url)
    }

    @Test fun missingOrUnusablePreviewGoesStraightToMaster() {
        for (invalid in listOf(null, "", "invalid", "https://cdn.example/thumbnail.jpg",
            "https://cdn.example/video/storyboards/", "https://cdn.example/video/storyboards/preview.webm")
        ) {
            val requests = VodPlaylistRequests()
            assertTrue(requests.previewQualities(requests.begin(null, null), authorized, invalid, "highlight").isEmpty())
            assertFalse(requests.usingPreview)
        }
    }

    @Test fun lateSuccessOrErrorCannotReplaceNewerResult() = runBlocking {
        for (error in listOf(false, true)) {
            val requests = VodPlaylistRequests()
            val old = requests.begin(5) { true }
            val release = CompletableDeferred<Unit>()
            val pending = launch(start = CoroutineStart.UNDISPATCHED) {
                requests.load(old) {
                    release.await()
                    if (error) error("expired")
                    VodPlaybackSource("old", listOf("old quality"), false)
                }
            }
            val current = requests.begin(10, null)
            requests.load(current) { authorized }
            release.complete(Unit)
            pending.join()
            assertSame(current, requests.result.value!!.request)
            assertFalse(requests.accepts(old))
        }
    }

    @Test fun observerRechecksFailedItemEvenAfterResultIsBuffered() = runBlocking {
        for (error in listOf(false, true)) {
            val requests = VodPlaylistRequests()
            var generation = 1
            val request = requests.begin(15) { generation == 1 }
            requests.load(request) {
                if (error) error("expired")
                authorized
            }
            val response = requests.result.value!!
            assertTrue(requests.accepts(response.request))
            generation++
            assertFalse(requests.accepts(response.request))
            requests.detach()
            assertNull(requests.result.value)
        }
    }
}
