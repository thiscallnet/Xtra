package com.github.andreyasadchy.xtra.player.hls

import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsFieldKey
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsSanitizer
import com.github.andreyasadchy.xtra.util.m3u8.TwitchVaftDetector
import com.github.andreyasadchy.xtra.util.m3u8.VaftBoundaryObservation
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class VaftDiagnosticsTest {
    @Test fun distinguishesEmptyPartialAndRejectedMedia() {
        assertEquals("empty", primaryPlaylistState(emptyList(), 0))
        assertEquals("parts_only", primaryPlaylistState(emptyList(), 2))
        assertEquals("all_blocked", primaryPlaylistState(listOf(true, true), 1))
        assertEquals("blocked_tail", primaryPlaylistState(listOf(false, true), 0))
        assertEquals("blocked_before_tail", primaryPlaylistState(listOf(true, false), 0))
        assertEquals("unmarked", primaryPlaylistState(listOf(false), 0))
    }

    @Test fun classifiesTitlesWithoutExposingTheirContents() {
        assertEquals("blank", TwitchVaftDetector.titleEvidence(" "))
        assertEquals("live", TwitchVaftDetector.titleEvidence(" Live "))
        assertEquals("stitched", TwitchVaftDetector.titleEvidence("stitched-123"))
        assertEquals("known_marker", TwitchVaftDetector.titleEvidence("Amazon-123"))
        assertEquals("other_non_live", TwitchVaftDetector.titleEvidence("https://private.invalid/?token=secret"))
    }

    @Test fun boundaryIsHalfOpenAndMayHaveNoEnd() {
        val range = VaftBoundaryObservation("date_range", "private", null, 100, epochEndTimeUs = 200)
        assertFalse(range.overlapsSegment(50, 50))
        assertTrue(range.overlapsSegment(50, 51))
        assertFalse(range.overlapsSegment(200, 1))
        assertTrue(range.copy(epochEndTimeUs = null).overlapsSegment(200, 1))
    }

    @Test fun aggregateIsBoundedAndNeverIncludesExceptionMessages() {
        val counts = ProbeCounts()
        repeat(34) { counts.count("media_" + probeFailure(IOException(UnknownHostException("secret")))) }
        counts.count("media_" + probeFailure(SocketTimeoutException("secret")))
        val field = counts.field(DiagnosticsFieldKey.CANDIDATE_FAILURES)!!
        assertEquals("media_dns:34,media_timeout:1", DiagnosticsSanitizer.field(field)?.value)
        assertNull(DiagnosticsSanitizer.field(field.copy(value = "https://private.invalid:2")))
        repeat(50) { counts.count("media_http_${400 + it}") }
        val bounded = counts.field(field.key)!!
        assertTrue(bounded.value.length <= DiagnosticsSanitizer.MAX_FIELD_LENGTH)
        assertEquals(bounded, DiagnosticsSanitizer.field(bounded))
    }
}
