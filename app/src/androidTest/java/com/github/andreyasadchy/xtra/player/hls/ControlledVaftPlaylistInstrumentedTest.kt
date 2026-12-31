package com.github.andreyasadchy.xtra.player.hls

import android.net.Uri
import android.os.SystemClock
import androidx.core.content.edit
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsEntry
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsFormatter
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsLogger
import com.github.andreyasadchy.xtra.ui.player.TwitchVaftController
import com.github.andreyasadchy.xtra.util.C as XtraC
import com.github.andreyasadchy.xtra.util.rawPrefs
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Rare network boundaries exercised on Android with the production playlist parser. */
@RunWith(AndroidJUnit4::class)
@androidx.media3.common.util.UnstableApi
class ControlledVaftPlaylistInstrumentedTest {
    private val uri = Uri.parse("https://fixture.invalid/primary.m3u8")
    private val epoch = 1_704_067_200_000_000L

    private fun box(kind: String, body: ByteArray): ByteArray = java.nio.ByteBuffer.allocate(body.size + 8)
        .putInt(body.size + 8).put(kind.toByteArray(Charsets.US_ASCII)).put(body).array()

    @Test fun fragmentClockNormalizesTimebasesAndRejectsIncompleteMetadata() {
        fun initialization(scale: Int): ByteArray {
            val tkhd = java.nio.ByteBuffer.allocate(20).putInt(0).putLong(0).putInt(1).putInt(0).array()
            val mdhd = java.nio.ByteBuffer.allocate(20).putInt(0).putLong(0).putInt(scale).putInt(0).array()
            val hdlr = java.nio.ByteBuffer.allocate(12).putLong(0).put("vide".toByteArray()).array()
            return box("moov", box("trak", box("tkhd", tkhd) + box("mdia", box("mdhd", mdhd) + box("hdlr", hdlr))))
        }
        fun fragment(ticks: Long): ByteArray = box("moof", box("traf",
            box("tfhd", java.nio.ByteBuffer.allocate(8).putInt(0).putInt(1).array()) +
                box("tfdt", java.nio.ByteBuffer.allocate(12).putInt(0x01000000).putLong(ticks).array())))
        val first = FragmentedMp4Clock.signature(fragment(90_000_000), FragmentedMp4Clock.tracks(initialization(90_000)))
        val second = FragmentedMp4Clock.signature(fragment(1_000_000_000), FragmentedMp4Clock.tracks(initialization(1_000_000)))
        assertEquals("mp4:vide=1000000000", first)
        assertEquals(first, second)
        assertNull(FragmentedMp4Clock.signature(fragment(1).copyOf(18), FragmentedMp4Clock.tracks(initialization(90_000))))
        assertTrue(FragmentedMp4Clock.tracks(initialization(0)).isEmpty())
        assertNull(FragmentedMp4Clock.signature(fragment(-1), FragmentedMp4Clock.tracks(initialization(90_000))))
    }

    private fun parse(text: String, url: Uri = uri) = TwitchHlsPlaylistParserFactory(lowLatencyEnabled = true)
        .createPlaylistParser().parse(url, ByteArrayInputStream(text.toByteArray()))

    private fun media(indices: IntRange, marked: Set<Int> = emptySet(), part: Boolean = false): String = buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-TARGETDURATION:2")
        appendLine("#EXT-X-MEDIA-SEQUENCE:${indices.first}")
        appendLine("#EXT-X-PROGRAM-DATE-TIME:${java.time.Instant.ofEpochMilli((epoch + indices.first * 2_000_000L) / 1000)}")
        indices.forEach { index ->
            appendLine("#EXTINF:2,${if (index in marked) "Amazon" else ""}")
            appendLine("${if (index in marked) "vaft" else "s"}$index.ts")
        }
        if (part) {
            appendLine("#EXT-X-PART-INF:PART-TARGET=0.5")
            appendLine("#EXT-X-PART:DURATION=0.5,URI=\"prefetch.ts\",INDEPENDENT=YES")
        }
    }

    private class Network : DataSource.Factory {
        @Volatile var response = ""
        @Volatile var delayMs = 0L
        @Volatile var transportClocks = false
        val opens = AtomicInteger()
        val segmentReads = AtomicInteger()
        val highReads = AtomicInteger()
        val responses = ConcurrentHashMap<String, String>()
        val delays = ConcurrentHashMap<String, Long>()
        val failures = ConcurrentHashMap.newKeySet<String>()
        override fun createDataSource(): DataSource = object : DataSource {
            private var opened: Uri? = null
            private var bytes = byteArrayOf()
            private var offset = 0
            override fun addTransferListener(listener: TransferListener) = Unit
            override fun getUri(): Uri? = opened
            override fun open(spec: DataSpec): Long {
                opens.incrementAndGet()
                if (spec.uri.lastPathSegment == "high.m3u8") highReads.incrementAndGet()
                if (spec.uri.lastPathSegment?.endsWith(".ts") == true) segmentReads.incrementAndGet()
                if (spec.uri.lastPathSegment?.let(failures::contains) == true) throw java.io.IOException("Fixture rendition unavailable")
                Thread.sleep(delays[spec.uri.lastPathSegment] ?: delayMs)
                opened = spec.uri
                bytes = if (spec.uri.toString().endsWith(".m3u8")) (responses[spec.uri.lastPathSegment] ?: response).toByteArray()
                    else if (transportClocks) clockSegment(spec.uri.lastPathSegment.orEmpty())
                    else ByteArray(65_536) { (spec.uri.lastPathSegment.hashCode() + it).toByte() }
                offset = 0
                return bytes.size.toLong()
            }
            override fun read(buffer: ByteArray, start: Int, length: Int): Int {
                if (offset == bytes.size) return C.RESULT_END_OF_INPUT
                val size = minOf(length, bytes.size - offset)
                bytes.copyInto(buffer, start, offset, offset + size)
                offset += size
                return size
            }
            override fun close() = Unit
        }

        private fun clockSegment(path: String): ByteArray {
            val ticks = Regex("\\d+").find(path)!!.value.toLong() * 180_000L
            return ByteArray(188 * 3) { path.hashCode().toByte() }.apply {
                for (packet in 0 until 3) {
                    val start = packet * 188
                    this[start] = 0x47
                    this[start + 1] = if (packet == 0) 0x40 else 0
                    this[start + 2] = 0
                    this[start + 3] = 0x10
                }
                val header = byteArrayOf(0, 0, 1, 0xe0.toByte(), 0, 0, 0x80.toByte(), 0x80.toByte(), 5)
                header.copyInto(this, 4)
                this[13] = (0x21 or (((ticks shr 30) and 7).toInt() shl 1)).toByte()
                this[14] = (ticks shr 22).toByte()
                this[15] = (((ticks shr 15) and 127).toInt() shl 1 or 1).toByte()
                this[16] = (ticks shr 7).toByte()
                this[17] = ((ticks and 127).toInt() shl 1 or 1).toByte()
            }
        }
    }

    private fun cacheMaster(controlled: ControlledVaftPlaylist, master: HlsMultivariantPlaylist) {
        val field = ControlledVaftPlaylist::class.java.getDeclaredField("candidateMasters").apply { isAccessible = true }
        val cachedClass = ControlledVaftPlaylist::class.java.declaredClasses.single { it.simpleName == "CachedMaster" }
        val constructor = cachedClass.declaredConstructors.single().apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val masters = field.get(controlled) as ConcurrentHashMap<String, Any>
        TwitchVaftController.PLAYER_TYPES.forEach {
            masters[it] = constructor.newInstance(master, SystemClock.elapsedRealtime())
        }
    }

    @Test fun standaloneProxyAcceptsCleanMediaButNeverPublishesMarkedSegments() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as XtraApp
        val controlled = ControlledVaftPlaylist(
            app, app.xtraModule, Network(), "fixture", ConcurrentHashMap(), true, customProxy = true,
        )
        try {
            val clean = parse(media(0..2))
            assertSame(clean, controlled.transform(uri, clean))
            val mixed = parse(media(0..2, setOf(1)))
            assertThrows(java.io.IOException::class.java) { controlled.transform(uri, mixed) }
            controlled.transform(uri, parse("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000000\nother.m3u8\n"))
            assertThrows(java.io.IOException::class.java) { controlled.transform(uri, clean) }
        } finally {
            controlled.close()
        }
    }

    private fun controlled(
        network: Network,
        includeRequestedRung: Boolean = false,
        resolutionTimeoutMs: Long = 8_000L,
        elapsedRealtime: () -> Long = SystemClock::elapsedRealtime,
    ): ControlledVaftPlaylist {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as XtraApp
        val formats = ConcurrentHashMap<String, Format>().apply {
            put(uri.toString(), Format.Builder().setHeight(1080).setWidth(1920).setFrameRate(60f)
                .setCodecs("avc1.640028").setAverageBitrate(6_000_000).build())
        }
        return ControlledVaftPlaylist(app, app.xtraModule, network, "fixture", formats, true, resolutionTimeoutMs, elapsedRealtime).also { controlled ->
            val requestedRung = if (includeRequestedRung) "#EXT-X-STREAM-INF:BANDWIDTH=6000000,RESOLUTION=1920x1080,FRAME-RATE=60,CODECS=\"avc1.640028\"\nrequested.m3u8\n" else ""
            val master = parse("""
                #EXTM3U
                $requestedRung
                #EXT-X-STREAM-INF:BANDWIDTH=3000000,RESOLUTION=1280x720,FRAME-RATE=30,CODECS="avc1.4d401f"
                replacement.m3u8
            """.trimIndent()) as HlsMultivariantPlaylist
            // Avoid token requests: these tests only exercise publication and replacement media.
            cacheMaster(controlled, master)
        }
    }

    private fun <T> withPlaybackPriority(priority: String?, block: () -> T): T {
        val preferences = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext.rawPrefs()
        val key = XtraC.PLAYER_VAFT_PLAYBACK_PRIORITY
        val hadSavedValue = preferences.contains(key)
        val previousValue = preferences.getString(key, null)
        val hadVaftEnabledValue = preferences.contains(XtraC.PLAYER_VAFT_ENABLED)
        val previousVaftEnabledValue = preferences.getBoolean(XtraC.PLAYER_VAFT_ENABLED, true)
        preferences.edit {
            putBoolean(XtraC.PLAYER_VAFT_ENABLED, true)
            if (priority == null) remove(key) else putString(key, priority)
        }
        return try {
            block()
        } finally {
            preferences.edit {
                if (hadSavedValue) putString(key, previousValue) else remove(key)
                if (hadVaftEnabledValue) putBoolean(XtraC.PLAYER_VAFT_ENABLED, previousVaftEnabledValue)
                else remove(XtraC.PLAYER_VAFT_ENABLED)
            }
        }
    }

    @Test fun matchingLiveSequenceAndClockAvoidFingerprintReadsAcrossSignedPaths() {
        fun tagged(raw: String) = raw.replace("#EXTM3U", "#EXTM3U\n#EXT-X-TWITCH-LIVE-SEQUENCE:0")
        val network = Network().apply {
            response = tagged(media(0..4)).replace(".ts", "-backup.ts")
        }
        val controlled = controlled(network)
        try {
            publish(controlled, tagged(media(0..2)))
            val result = awaitPublication(controlled, tagged(media(0..4, setOf(3, 4)))) { it.segments.size == 5 }
            assertTrue(result.segments.last().url.endsWith("s4-backup.ts"))
            assertEquals(0, network.segmentReads.get())
        } finally { controlled.close() }
    }

    @Test fun liveSequenceCannotUseAGapOnEitherSideAsAnOverlap() {
        fun tagged(raw: String, gap: Boolean): String {
            val playlist = raw.replace("#EXTM3U", "#EXTM3U\n#EXT-X-TWITCH-LIVE-SEQUENCE:0")
            return if (gap) playlist.replace("s2.ts", "#EXT-X-GAP\ns2.ts") else playlist
        }
        // Only sequence 2 overlaps the last three incoming segments. Without a usable
        // anchor we must fall back to inspecting media even when the clocks agree.
        for (incomingGap in listOf(true, false)) {
            val network = Network().apply {
                response = tagged(media(0..4), incomingGap).replace(".ts", "-backup.ts")
            }
            val controlled = controlled(network)
            try {
                publish(controlled, tagged(media(0..2), !incomingGap))
                val primary = tagged(media(0..4, setOf(3, 4)), !incomingGap)
                awaitPublication(controlled, primary) { it.segments.size == 5 }
                assertTrue(network.segmentReads.get() > 0)
            } finally { controlled.close() }
        }
    }

    @Test fun audioFirstCodecListRejectsAv1AndFindsAvc() {
        val network = Network().apply { response = media(0..4) }
        val controlled = controlled(network)
        try {
            cacheMaster(controlled, parse("""
                #EXTM3U
                #EXT-X-STREAM-INF:BANDWIDTH=6000000,RESOLUTION=1920x1080,CODECS="mp4a.40.2,av01.0.08M.08"
                incompatible.m3u8
                #EXT-X-STREAM-INF:BANDWIDTH=3000000,RESOLUTION=1280x720,CODECS="mp4a.40.2,avc1.4d401f"
                compatible.m3u8
            """.trimIndent()) as HlsMultivariantPlaylist)
            publish(controlled, media(0..2))
            awaitPublication(controlled, media(0..4, setOf(3, 4))) { it.segments.size == 5 }
            assertEquals(720, controlled.formatAt(epoch + 7_000_000)?.height)
        } finally { controlled.close() }
    }

    @Test fun warmRouteRefreshesMediaEvenAfterTheMasterChanges() {
        val network = Network().apply { response = media(0..4) }
        val controlled = controlled(network)
        try {
            publish(controlled, media(0..2))
            awaitPublication(controlled, media(0..4, setOf(3, 4))) { it.segments.size == 5 }
            awaitPublication(controlled, media(0..6)) { it.segments.size == 7 }
            cacheMaster(controlled, parse("""
                #EXTM3U
                #EXT-X-STREAM-INF:BANDWIDTH=1000000,RESOLUTION=1280x720,CODECS="avc1.4d401f"
                offline.m3u8
            """.trimIndent()) as HlsMultivariantPlaylist)
            network.failures += "offline.m3u8"
            network.responses["replacement.m3u8"] = media(0..8)
            val result = awaitPublication(controlled, media(0..8, setOf(7, 8))) { it.segments.size == 9 }
            assertTrue(result.segments.last().url.endsWith("s8.ts"))
        } finally { controlled.close() }
    }

    @Test fun blocked1440RenditionIsNotImmediatelyRetriedByQualityRefresh() {
        val network = Network().apply {
            response = media(0..4)
            responses["high.m3u8"] = media(0..4, (0..4).toSet())
        }
        val controlled = controlled(network)
        try {
            controlled.setAlternateQualityLimit(1440, 60f)
            cacheMaster(controlled, parse("""
                #EXTM3U
                #EXT-X-STREAM-INF:BANDWIDTH=9000000,RESOLUTION=2560x1440,FRAME-RATE=60,CODECS="avc1.640032"
                high.m3u8
                #EXT-X-STREAM-INF:BANDWIDTH=6000000,RESOLUTION=1920x1080,FRAME-RATE=60,CODECS="avc1.640028"
                lower.m3u8
            """.trimIndent()) as HlsMultivariantPlaylist)
            publish(controlled, media(0..2))
            awaitPublication(controlled, media(0..4, setOf(3, 4))) { it.segments.size == 5 }
            assertEquals(1080, controlled.formatAt(epoch + 7_000_000)?.height)
            val reads = network.highReads.get()
            assertTrue(reads > 0)
            network.response = media(0..6)
            awaitPublication(controlled, media(0..6, (3..6).toSet())) { it.segments.size == 7 }
            // Each player type can try once, including delayed extra profiles.
            assertTrue(network.highReads.get() <= TwitchVaftController.PLAYER_TYPES.size - 1)
        } finally { controlled.close() }
    }

    @Test fun markedOrFailedRequestedRungDoesNotHideCleanLowerRung() {
        checkLowerRung { responses["requested.m3u8"] = media(0..4, (0..4).toSet()) }
        checkLowerRung { failures += "requested.m3u8" }
    }

    private fun checkLowerRung(configure: Network.() -> Unit) {
        val network = Network().apply { response = media(0..4) }.apply(configure)
        val controlled = controlled(network, includeRequestedRung = true)
        try {
            publish(controlled, media(0..2))
            val result = awaitPublication(controlled, media(0..4, setOf(3, 4))) { it.segments.size == 5 }
            assertTrue(result.segments.none { it.url.contains("vaft") })
            assertEquals(720, controlled.formatAt(epoch + 7_000_000)?.height)
        } finally { controlled.close() }
    }

    private fun publish(controlled: ControlledVaftPlaylist, raw: String): HlsMediaPlaylist =
        controlled.transform(uri, parse(raw)) as HlsMediaPlaylist

    private fun awaitPublication(controlled: ControlledVaftPlaylist, raw: String, predicate: (HlsMediaPlaylist) -> Boolean): HlsMediaPlaylist {
        val deadline = SystemClock.elapsedRealtime() + 8_000
        while (SystemClock.elapsedRealtime() < deadline) {
            val result = try { publish(controlled, raw) } catch (_: ControlledVaftPlaylist.WaitingForVerifiedMediaException) { null }
            if (result != null && predicate(result)) return result
            Thread.sleep(50)
        }
        error("Verified replacement was not published")
    }

    @Test fun lowerTransportRenditionUpgradesAndReturnsToPrimaryDespiteDifferentDateTimes() {
        val network = Network().apply { transportClocks = true }
        val controlled = controlled(network)
        fun backup(indices: IntRange, name: String) = media(indices)
            .replace(Regex("(?m)^s(\\d+)\\.ts$"), "$name$1.ts")
            .replace("00:00:00Z", "00:00:01.235Z")
        fun master(height: Int, name: String) = parse("""
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=${height * 3000},RESOLUTION=${height * 16 / 9}x$height,FRAME-RATE=60,CODECS="avc1.42c01f"
            $name.m3u8
        """.trimIndent()) as HlsMultivariantPlaylist
        try {
            controlled.setAlternateQualityLimit(1080, 60f)
            cacheMaster(controlled, master(160, "low"))
            network.responses["low.m3u8"] = backup(0..4, "low")
            publish(controlled, media(0..2))
            awaitPublication(controlled, media(0..4, setOf(3, 4))) { it.segments.size == 5 }
            assertEquals(160, controlled.formatAt(epoch + 7_000_000)?.height)
            val higherMaster = parse("""
                #EXTM3U
                #EXT-X-STREAM-INF:BANDWIDTH=6000000,RESOLUTION=1920x1080,FRAME-RATE=60,CODECS="avc1.640028"
                broken.m3u8
                #EXT-X-STREAM-INF:BANDWIDTH=1080000,RESOLUTION=640x360,FRAME-RATE=60,CODECS="avc1.42c01f"
                higher.m3u8
            """.trimIndent()) as HlsMultivariantPlaylist
            network.failures += "broken.m3u8"
            cacheMaster(controlled, higherMaster)
            network.responses["higher.m3u8"] = backup(0..6, "higher")
            awaitPublication(controlled, media(0..6, (3..6).toSet())) {
                controlled.formatAt(epoch + 11_000_000)?.height == 360
            }
            val returned = awaitPublication(controlled, media(5..8)) {
                it.segments.last().url.endsWith("s8.ts")
            }
            assertFalse(controlled.isAlternateAt(epoch + 17_000_000))
            assertTrue(returned.segments.none { it.url.contains("vaft") })
            assertTrue(returned.discontinuitySequence + returned.segments.last().relativeDiscontinuitySequence > 0)
            assertEquals(epoch, returned.startTimeUs)
        } finally { controlled.close() }
    }

    @Test fun shortMiddleWindowResolvesAndUsesCompatibleLowerRung() {
        val network = Network().apply { response = media(0..4) }
        val controlled = controlled(network)
        try {
            publish(controlled, media(0..2))
            val raw = media(0..4, setOf(3))
            val start = SystemClock.elapsedRealtime()
            val prefix = publish(controlled, raw)
            assertTrue("Parser must not wait for discovery", SystemClock.elapsedRealtime() - start < 100)
            assertEquals(3, prefix.segments.size)
            val result = awaitPublication(controlled, raw) { it.segments.size == 5 }
            assertTrue(result.segments.none { it.url.contains("vaft") })
            assertEquals(720, controlled.formatAt(epoch + 7_000_000)?.height)
        } finally { controlled.close() }
    }

    @Test fun parsingAudioDoesNotReplaceActiveVideoFeed() {
        val network = Network().apply { response = media(0..4) }
        val controlled = controlled(network)
        try {
            val master = parse("""
                #EXTM3U
                #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio",NAME="audio",URI="audio.m3u8"
                #EXT-X-STREAM-INF:BANDWIDTH=6000000,RESOLUTION=1920x1080,FRAME-RATE=60,CODECS="avc1.640028,mp4a.40.2",AUDIO="audio"
                primary.m3u8
            """.trimIndent()) as HlsMultivariantPlaylist
            controlled.transform(uri, master)
            publish(controlled, media(0..2))
            controlled.selectFormat(master.variants.single().format.buildUpon().setCodecs("avc1.640028").build())
            awaitPublication(controlled, media(0..4, setOf(3, 4))) { it.segments.size == 5 }
            assertEquals(720, controlled.formatAt(epoch + 7_000_000)?.height)
            val audioUri = master.audios.single().url!!
            controlled.transform(audioUri, parse(media(0..2), audioUri))
            assertEquals(720, controlled.formatAt(epoch + 7_000_000)?.height)
            assertEquals(listOf(720), controlled.availableFormatsAt(epoch + 7_000_000)?.map { it.height })
        } finally { controlled.close() }
    }

    @Test fun alignedPrimaryStillDiscoversShortMiddleWindow() {
        val network = Network().apply { response = media(0..4) }
        val controlled = controlled(network)
        try {
            val initial = media(0..2).replace("2024-01-01T00:00:00Z", "2024-01-01T00:00:01.235Z")
            publish(controlled, initial)
            val result = awaitPublication(controlled, media(0..4, setOf(3))) { it.segments.size == 5 }
            assertEquals(epoch + 1_235_000L, result.startTimeUs)
            assertTrue(result.segments.none { it.url.contains("vaft") })
        } finally { controlled.close() }
    }

    @Test fun expiredWindowRecoversOntoCleanReplacementWhilePrimaryRemainsMarked() =
        withPlaybackPriority(XtraC.VAFT_PRIORITY_CONTINUITY) {
            val network = Network().apply { response = media(100..104) }
            val offset = java.util.concurrent.atomic.AtomicLong()
            val controlled = controlled(network) { SystemClock.elapsedRealtime() + offset.get() }
            try {
                val before = publish(controlled, media(0..2))
                offset.addAndGet(8_100L)
                val after = awaitPublication(controlled, media(100..104, (100..104).toSet())) {
                    it.startTimeUs >= epoch + 200_000_000L
                }
                assertTrue(after.mediaSequence > before.mediaSequence)
                assertEquals(before.discontinuitySequence + 1, after.discontinuitySequence)
                assertTrue(after.segments.none { it.url.contains("vaft") })
                assertEquals(ControlledVaftPlaylist.Recovery(prioritizeLive = false),
                    controlled.consumeRecovery(after.startTimeUs, after.endTimeUs, after.durationUs / 1_000L - 2_000L, 2_000L))
                assertNull(controlled.consumeRecovery(after.startTimeUs, after.endTimeUs, after.durationUs / 1_000L - 2_000L, 2_000L))
                assertEquals(720, controlled.formatAt(after.startTimeUs)?.height)
            } finally { controlled.close() }
        }

    private fun withDiagnostics(block: (DiagnosticsLogger) -> Unit) =
        withPlaybackPriority(null) {
            val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as XtraApp
            val logger = app.xtraModule.diagnosticsLogger
            val wasEnabled = logger.isEnabled
            val hadSetting = app.rawPrefs().contains(XtraC.DIAGNOSTICS_ENABLED)
            try {
                logger.setEnabled(true)
                block(logger)
            } finally {
                logger.setEnabled(wasEnabled)
                if (!hadSetting) app.rawPrefs().edit { remove(XtraC.DIAGNOSTICS_ENABLED) }
            }
        }

    @Test fun exportedDiagnosticsDistinguishEmptyAndPartialPlaylists() = withDiagnostics { logger ->
        val ids = mutableSetOf<String?>()
        for ((part, expected) in listOf(false to "empty", true to "parts_only")) {
            val controlled = controlled(Network())
            try {
                try { publish(controlled, media(0..-1, part = part)); fail("Expected a wait") }
                catch (_: ControlledVaftPlaylist.WaitingForVerifiedMediaException) { }
                val entry = logger.snapshot().first { it.event == "resolution_wait_started" }
                assertNotNull(entry.parentCorrelationId)
                assertTrue(ids.add(entry.correlationId))
                val text = DiagnosticsFormatter.formatEntry(entry)
                assertTrue(text, text.contains("primary_playlist=$expected"))
                assertTrue(text, text.contains("segment_count=0"))
                assertFalse(text.contains("tail_title="))
            } finally { controlled.close() }
        }
    }

    private fun DiagnosticsLogger.awaitExport(
        start: DiagnosticsEntry,
        ready: (List<DiagnosticsEntry>) -> Boolean,
    ): String {
        requireNotNull(start.correlationId)
        val deadline = SystemClock.elapsedRealtime() + 6_000
        while (true) {
            val entries = snapshot().filter { it.correlationId == start.correlationId }
            if (ready(entries)) return DiagnosticsFormatter.formatAll(entries)
            if (SystemClock.elapsedRealtime() >= deadline) {
                error("Missing VAFT diagnostics: " + DiagnosticsFormatter.formatAll(entries))
            }
            Thread.sleep(25)
        }
    }

    @Test fun outerTimeoutReportsPartialCandidateSearch() = withDiagnostics { logger ->
        val network = Network().apply { delayMs = 3_000 }
        val controlled = controlled(network, resolutionTimeoutMs = 1_000L)
        try {
            try { publish(controlled, media(0..2, (0..2).toSet())); fail("Expected a wait") }
            catch (_: ControlledVaftPlaylist.WaitingForVerifiedMediaException) { }
            val start = logger.snapshot().first { it.event == "resolution_wait_started" }
            val report = logger.awaitExport(start) { entries -> entries.any { it.code == "timed_out" } }
            assertTrue(report, report.contains("candidate_outcome=resolution_timeout"))
            assertTrue(report, Regex("candidate_rendition_count=[1-9]").containsMatchIn(report))
            assertTrue(report, report.contains("candidate_completed_type_count=0"))
            assertTrue(report, report.contains("search_deadline_reached=false"))
        } finally {
            controlled.close()
        }
    }

    @Test fun exportedDiagnosticsExplainRejectedAlternatesAndRecovery() = withDiagnostics { logger ->
        val network = Network().apply {
            response = media(0..2, (0..2).toSet()).replace("Amazon", "private-title")
        }
        val controlled = controlled(network)
        try {
            val raw = media(0..2, (0..2).toSet())
            try { publish(controlled, raw); fail("Expected a wait") }
            catch (_: ControlledVaftPlaylist.WaitingForVerifiedMediaException) { }
            val start = logger.snapshot().first { it.event == "resolution_wait_started" }
            val failure = logger.awaitExport(start) { entries -> entries.any { it.code == "no_media" } }
            assertTrue(failure, failure.contains("primary_playlist=all_blocked"))
            assertTrue(failure, failure.contains("tail_title=known_marker"))
            assertTrue(failure, failure.contains("candidate_outcome=all_candidate_tails_blocked"))
            assertTrue(failure, failure.contains("candidate_tail_signals=other_non_live:"))
            assertFalse(failure.contains("private-title"))
            assertFalse(failure.contains("fixture.invalid"))
            network.response = media(0..4)
            awaitPublication(controlled, raw) { it.segments.isNotEmpty() }
            val recovered = logger.awaitExport(start) { entries ->
                entries.any { it.event == "resolution_wait_ready" } &&
                    entries.any { it.event == "resolution_completed" && it.code == "replacement_media" }
            }
            assertTrue(recovered, recovered.contains("resolution_wait_ready"))
            assertTrue(recovered, recovered.contains("selected_height=720"))
        } finally {
            controlled.close()
        }
    }

    @Test fun coldMarkedEntryRetriesWithoutBlockingParser() {
        val network = Network().apply { response = media(0..4); delayMs = 1_000 }
        val controlled = controlled(network)
        try {
            val raw = media(0..4, (0..4).toSet())
            val start = SystemClock.elapsedRealtime()
            try { publish(controlled, raw); fail("Cold marked media must wait") }
            catch (_: ControlledVaftPlaylist.WaitingForVerifiedMediaException) { }
            assertTrue(SystemClock.elapsedRealtime() - start < 100)
            val result = awaitPublication(controlled, raw) { it.segments.isNotEmpty() }
            assertTrue(result.segments.none { it.url.contains("vaft") })
        } finally { controlled.close() }
    }

    @Test fun slowKnownReplacementDoesNotBlockAnotherPlayerType() {
        val network = Network().apply { response = media(0..4) }
        val controlled = controlled(network)
        try {
            publish(controlled, media(0..2))
            awaitPublication(controlled, media(0..4, setOf(3, 4))) { it.segments.size == 5 }
            val freshMaster = parse("""
                #EXTM3U
                #EXT-X-STREAM-INF:BANDWIDTH=3000000,RESOLUTION=1280x720,FRAME-RATE=30,CODECS="avc1.4d401f"
                fresh.m3u8
            """.trimIndent()) as HlsMultivariantPlaylist
            cacheMaster(controlled, freshMaster)
            network.delays["replacement.m3u8"] = 2_500L
            network.responses["fresh.m3u8"] = media(0..6)
            Thread.sleep(550)
            val start = SystemClock.elapsedRealtime()
            val result = awaitPublication(controlled, media(0..6, (3..6).toSet())) { it.segments.size == 7 }
            assertTrue("Other player types must beat the slow cached refresh", SystemClock.elapsedRealtime() - start < 1_500L)
            assertTrue(result.segments.none { it.url.contains("vaft") })
        } finally { controlled.close() }
    }

    @Test fun publishedTwitchPartSurvivesControlledFeedRebuilds() {
        val controlled = controlled(Network())
        try {
            val factory = TwitchHlsPlaylistParserFactory(lowLatencyEnabled = true, transform = controlled::transform)
            val master = HlsMultivariantPlaylist.createSingleVariantMultivariantPlaylist(uri.toString())
            fun refresh(last: Int, prior: HlsMediaPlaylist?, hint: Boolean = true): HlsMediaPlaylist {
                val raw = media(0..last) + if (hint) "#EXT-X-TWITCH-PREFETCH:s${last + 1}.ts\n" else ""
                return factory.createPlaylistParser(master, prior)
                    .parse(uri, ByteArrayInputStream(raw.toByteArray())) as HlsMediaPlaylist
            }
            val first = refresh(2, null)
            val second = refresh(3, first)
            val third = refresh(4, second, hint = false)
            assertEquals(first.trailingParts.single().url, second.segments[3].parts.single().url)
            assertEquals(first.trailingParts.single().url, third.segments[3].parts.single().url)
            assertEquals(second.trailingParts.single().url, third.segments[4].parts.single().url)
            assertEquals(6_000_000L, third.segments[3].parts.single().relativeStartTimeUs)
            assertTrue(third.trailingParts.isEmpty())
        } finally {
            controlled.close()
        }
    }

    @Test fun freshKnownRouteKeepsVerifiedPartsBeforeNextFullSegment() {
        val network = Network().apply { response = media(0..4) }
        val controlled = controlled(network)
        try {
            val previous = publish(controlled, media(0..2))
            val partial = publish(controlled, media(0..2, part = true))
            assertEquals(previous.segments, partial.segments)
            assertTrue(partial.trailingParts.single().url.endsWith("prefetch.ts"))
            assertTrue(publish(controlled, media(0..2)).trailingParts.isEmpty())
            val primary = media(0..4, setOf(3, 4))
            awaitPublication(controlled, primary) { it.segments.size == 5 }
            network.response = media(0..4, part = true)
            val result = awaitPublication(controlled, primary) { it.trailingParts.isNotEmpty() }
            assertEquals(5, result.segments.size)
            assertEquals(1, result.trailingParts.size)
            assertTrue(result.segments.none { it.url.contains("vaft") })
        } finally { controlled.close() }
    }

    @Test fun fullyMarkedPrimaryDoesNotWaitForUnneededFingerprints() {
        val network = Network().apply {
            response = media(0..4)
            (0..2).forEach { delays["s$it.ts"] = 2_500L }
        }
        val controlled = controlled(network)
        try {
            publish(controlled, media(0..2))
            val start = SystemClock.elapsedRealtime()
            val result = awaitPublication(controlled, media(0..4, (0..4).toSet())) { it.segments.size == 5 }
            assertTrue("No clean inputs means there is nothing to fingerprint", SystemClock.elapsedRealtime() - start < 1_500L)
            assertTrue(result.segments.none { it.url.contains("vaft") })
        } finally { controlled.close() }
    }

    @Test fun rejectedReplacementDropsPrefetchAndReleaseCancelsWork() {
        val network = Network().apply { response = media(0..4, part = true) }
        val controlled = controlled(network)
        try {
            publish(controlled, media(0..2))
            val raw = media(0..4, setOf(3, 4))
            awaitPublication(controlled, raw) { it.segments.size == 5 }
            network.response = media(0..4, setOf(4), part = true)
            Thread.sleep(650)
            publish(controlled, raw)
            Thread.sleep(650)
            val result = publish(controlled, raw)
            assertTrue("Rejected replacement must not expose cached prefetch", result.trailingParts.isEmpty())
            network.delayMs = 3_000
            Thread.sleep(650)
            publish(controlled, raw)
            controlled.close()
            Thread.sleep(200)
            val count = network.opens.get()
            Thread.sleep(800)
            assertEquals("Release must cancel remaining discovery", count, network.opens.get())
        } finally { controlled.close() }
    }

    @Test fun revisitingExpiredRenditionRecoversOnceThenFollowsSourceClock() = withPlaybackPriority(null) {
        val controlled = controlled(Network())
        try {
            val factory = TwitchHlsPlaylistParserFactory(lowLatencyEnabled = true, transform = controlled::transform)
            val master = parse("""
                #EXTM3U
                #EXT-X-STREAM-INF:BANDWIDTH=6000000,RESOLUTION=1920x1080,FRAME-RATE=60,CODECS="avc1.640028"
                $uri
            """.trimIndent()) as HlsMultivariantPlaylist
            var previous: HlsMediaPlaylist? = null
            fun refresh(indices: IntRange): HlsMediaPlaylist {
                val parser = factory.createPlaylistParser(master, previous)
                val result = parser.parse(uri, ByteArrayInputStream(media(indices).toByteArray())) as HlsMediaPlaylist
                previous = result
                return result
            }
            refresh(0..29)
            val resumed = refresh(34..46)
            val staleDefaultMs = 58_000L
            assertNull(controlled.consumeRecovery(resumed.startTimeUs, epoch + 88_000_000L, staleDefaultMs, 2_000L))
            assertNull(controlled.consumeRecovery(epoch + 32_000_000L, resumed.endTimeUs, staleDefaultMs, 2_000L))
            val recovery = controlled.consumeRecovery(resumed.startTimeUs, resumed.endTimeUs, staleDefaultMs, 2_000L, readyPositionMs = 58_000L)
            assertEquals(ControlledVaftPlaylist.Recovery(true, (epoch + 92_000_000L - resumed.startTimeUs) / 1_000L),
                recovery)
            for (step in 1..5) {
                val next = refresh(34 + step..46 + step)
                assertEquals(resumed.endTimeUs + step * 2_000_000L, next.endTimeUs)
                assertNull(controlled.consumeRecovery(next.startTimeUs, next.endTimeUs, staleDefaultMs, 2_000L))
            }
        } finally { controlled.close() }
    }

    @Test fun alreadyPlayingFreshSegmentsConsumesRecoveryWithoutRebuffering() = withPlaybackPriority(null) {
        val controlled = controlled(Network())
        try {
            publish(controlled, media(0..29))
            val resumed = publish(controlled, media(34..46))
            val readyMs = (epoch + 91_000_000L - resumed.startTimeUs) / 1_000L
            assertNull(controlled.consumeRecovery(resumed.startTimeUs, resumed.endTimeUs, 58_000L, 2_000L, readyMs))
            assertNull(controlled.consumeRecovery(resumed.startTimeUs, resumed.endTimeUs, 58_000L, 2_000L))
        } finally { controlled.close() }
    }

    @Test fun expiredWindowDefaultsToLivePriorityWithoutDiscardingCurrentWindow() = withPlaybackPriority(null) {
        val offset = java.util.concurrent.atomic.AtomicLong()
        val controlled = controlled(Network()) { SystemClock.elapsedRealtime() + offset.get() }
        try {
            val before = publish(controlled, media(0..2))
            offset.addAndGet(8_100L)
            val after = publish(controlled, media(100..104))
            assertEquals(before.mediaSequence, after.mediaSequence)
            assertEquals(before.discontinuitySequence, after.discontinuitySequence)
            assertEquals(epoch, after.startTimeUs)
            assertNull(controlled.consumeRecovery(before.startTimeUs, before.endTimeUs, 0L, 2_000L))
            assertEquals(ControlledVaftPlaylist.Recovery(prioritizeLive = true),
                controlled.consumeRecovery(after.startTimeUs, after.endTimeUs, after.durationUs / 1_000L - 2_000L, 2_000L))
            assertNull(controlled.consumeRecovery(after.startTimeUs, after.endTimeUs, after.durationUs / 1_000L - 2_000L, 2_000L))
        } finally { controlled.close() }
    }
}
