package com.github.andreyasadchy.xtra.util.m3u8

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.Executors

class PlaylistUtilsTest {
    @Test
    fun concurrentPlaylistsKeepTheirOwnMapTitlesAndTimeline() {
        val workers = Executors.newFixedThreadPool(2)
        try {
            val parses = (1..16).map { id ->
                workers.submit<MediaPlaylist> {
                    val manifest = """
                        #EXTM3U
                        #EXT-X-TARGETDURATION:$id
                        #EXT-X-MAP:URI="init-$id.mp4"
                        #EXTINF:invalid,ignored
                        invalid.ts
                        #EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:00Z
                        #EXTINF:1.25,part $id,marker
                        first-$id.m4s
                        #EXTINF:2,
                        second-$id.m4s
                        #EXT-X-ENDLIST
                    """.trimIndent()
                    PlaylistUtils.parseMediaPlaylist(manifest.byteInputStream())
                }
            }
            parses.forEachIndexed { index, future ->
                val id = index + 1
                val segments = listOf(
                    Segment("first-$id.m4s", 1.25f, "part $id,marker", "2026-01-01T00:00:00Z"),
                    Segment("second-$id.m4s", 2f, null, "2026-01-01T00:00:01.250Z"),
                )
                assertEquals(MediaPlaylist(id, emptyList(), "init-$id.mp4", segments, true), future.get())
            }
        } finally {
            workers.shutdownNow()
        }
    }
}
