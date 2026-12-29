package com.github.andreyasadchy.xtra.util.m3u8

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.Executors

class PlaylistUtilsTest {
    @Test
    fun concurrentPlaylistsKeepTheirOwnMetadataAndTimeline() {
        val workers = Executors.newFixedThreadPool(2)
        try {
            val parses = (1..16).map { id ->
                workers.submit<MediaPlaylist> {
                    val marker = if (id % 2 == 0) ",X-TV-TWITCH-AD-POD=\"$id\"" else ""
                    val manifest = """
                        #EXTM3U
                        #EXT-X-TARGETDURATION:$id
                        #EXT-X-MAP:URI="init-$id.mp4"
                        #EXTINF:invalid,ignored
                        invalid.ts
                        #EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:00Z
                        #EXT-X-DATERANGE:ID="range-$id",CLASS="class-$id",START-DATE="2026-01-01T00:00:00Z",PLANNED-DURATION=2$marker
                        #EXTINF:1.25,part $id,marker
                        first-$id.m4s
                        #EXT-X-DATERANGE:ID="range-$id",DURATION=1.25,END-DATE="2026-01-01T00:00:01.250Z"
                        #EXTINF:2,
                        second-$id.m4s
                        #EXT-X-ENDLIST
                    """.trimIndent()
                    PlaylistUtils.parseMediaPlaylist(manifest.byteInputStream())
                }
            }
            parses.forEachIndexed { index, future ->
                val id = index + 1
                val range = DateRange(
                    id = "range-$id",
                    rangeClass = "class-$id",
                    startDate = "2026-01-01T00:00:00Z",
                    endDate = "2026-01-01T00:00:01.250Z",
                    duration = 1.25f,
                    plannedDuration = 2f,
                    vaftMarker = id % 2 == 0,
                )
                val segments = listOf(
                    Segment("first-$id.m4s", 1.25f, "part $id,marker", "2026-01-01T00:00:00Z"),
                    Segment("second-$id.m4s", 2f, null, "2026-01-01T00:00:01.250Z"),
                )
                assertEquals(MediaPlaylist(id, listOf(range), "init-$id.mp4", segments, true), future.get())
            }
        } finally {
            workers.shutdownNow()
        }
    }
}
