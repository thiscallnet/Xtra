package com.github.andreyasadchy.xtra.ui.download

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.core.net.toUri
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.model.ui.OfflineVideo
import com.github.andreyasadchy.xtra.ui.saved.downloads.DownloadTestProvider
import com.github.andreyasadchy.xtra.util.m3u8.MediaPlaylist
import com.github.andreyasadchy.xtra.util.m3u8.PlaylistUtils
import com.github.andreyasadchy.xtra.util.m3u8.Segment
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(UnstableApi::class)
class VodPlaylistStorageTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    @get:Rule val folder = TemporaryFolder(context.cacheDir)

    @Test @SdkSuppress(minSdkVersion = 29)
    fun aliasesShareAWriterAndRejectConflictingSources() = runBlocking {
        val provider = DownloadTestProvider(folder.root)
        val parent = folder.newFolder("tree")
        val track = File(parent, "init.mp4")
        val aliases = listOf(provider.uri(track), provider.uri(track, parent))
        val store = VodSegmentStore(folder.newFolder("receipts"))
        val requests = java.util.concurrent.atomic.AtomicInteger()
        suspend fun save(uri: android.net.Uri, source: String) {
            store.ensure(documentIdentity(uri), source, true,
                { track.takeIf { it.exists() }?.inputStream() },
                { it.copyTo(track, overwrite = true) }, true, folder.root,
            ) { output ->
                requests.incrementAndGet()
                kotlinx.coroutines.delay(30)
                output.write(byteArrayOf(1, 2, 3))
            }
        }
        aliases.map { async { save(it, "first") } }.forEach { it.await() }
        assertEquals(1, requests.get())
        assertEquals(true, runCatching { save(aliases.last(), "second") }.isFailure)
        store.forget(documentIdentity(aliases.last()))
        track.delete()
        save(aliases.first(), "second")
        assertEquals(2, requests.get())
    }

    @Test fun localRanges() = exercise(context, folder.root.path, null)

    @Test @SdkSuppress(minSdkVersion = 29)
    fun interruptedOverlapPreservesLegacyProviderPlaylist() = runBlocking {
        val provider = DownloadTestProvider(folder.root)
        val ctx = provider.wrap(context)
        val id = System.nanoTime().toString()
        val dir = folder.newFolder("${id}720p")
        val store = VodSegmentStore(File(ctx.noBackupFilesDir, "vod-segments"))
        val playlist = MediaPlaylist(10, emptyList(), "init.mp4", (1..2).map { Segment("$it.ts", 10f, null, null) }, true)
        val fetched = ConcurrentLinkedQueue<String>()
        suspend fun download(date: Long, body: String, checkpoint: Int = 0, requested: MediaPlaylist = playlist) {
            val video = OfflineVideo(videoId = id, quality = "720p", downloadDate = date)
            VodPlaylistStorage(ctx).download(video, provider.tree.toString(), "https://example.org/720p/", requested, checkpoint,
                onPrepared = { video.url = it },
                fetch = { uri, out ->
                    fetched.add(uri)
                    out.write((if (uri == "init.mp4") "$body-init" else body).toByteArray())
                },
                onCommitted = {},
            )
        }
        fun play(date: Long): String {
            val saved = File(dir, "$date.m3u8").inputStream().use(PlaylistUtils::parseMediaPlaylist)
            fun read(uri: String) = requireNotNull(ctx.contentResolver.openInputStream(android.net.Uri.parse(uri)))
                .bufferedReader().use { it.readText() }
            val body = read(saved.segments.first().uri)
            assertEquals(body, read(saved.segments.last().uri))
            assertEquals("$body-init", read(requireNotNull(saved.initSegmentUri)))
            return body
        }
        try {
            download(1, "original")
            dir.listFiles()!!.forEach { store.forget(documentIdentity(provider.uri(it))) }
            // Process death after document creation, before the first playlist was complete.
            File(dir, "xtra-2-init.mp4").createNewFile()
            File(dir, "2.m3u8").writeText("#EXTM3U\n#EXT-X-MAP:")
            provider.onRead = {
                // Simulate a provider returning only a prefix after accepting the whole write.
                dir.listFiles()!!.firstOrNull { it.extension == "mp4" && it.readText() == "replacement-init" }?.let {
                    provider.onRead = null
                    it.writeText("rep")
                }
            }
            val failure = runCatching { download(2, "replacement") }.exceptionOrNull()
            assertEquals(true, failure is com.github.andreyasadchy.xtra.util.DownloadStorageException)
            assertEquals("rep", File(dir, "xtra-2-init.mp4").readText())
            assertEquals("original", play(1))
            download(2, "replacement")
            download(2, "replacement", 2)
            assertEquals("replacement", play(2))
            assertEquals("original", play(1))
            val before = listOf("1.m3u8", "2.m3u8").associateWith { File(dir, it).readText() }
            dir.listFiles()!!.forEach { store.forget(documentIdentity(provider.uri(it))) }
            fetched.clear()
            val (first, last) = playlist.segments
            for (changed in listOf(
                playlist.copy(segments = listOf(first.copy(uri = "9.ts"), last)),
                playlist.copy(segments = listOf(first, last.copy(uri = "9.ts"))),
                playlist.copy(segments = listOf(first.copy(duration = 9f), last.copy(duration = 11f))),
                playlist.copy(initSegmentUri = "other.mp4"),
            )) {
                for (date in listOf(1L, 2L)) {
                    val error = runCatching { download(date, "wrong", 1, changed) }.exceptionOrNull()
                    assertEquals(true, error is com.github.andreyasadchy.xtra.util.DownloadStorageException)
                }
            }
            assertEquals(true, fetched.isEmpty())
            before.forEach { (name, contents) -> assertEquals(contents, File(dir, name).readText()) }
            assertEquals("original", play(1))
            assertEquals("replacement", play(2))
            download(2, "replacement", 1)
            assertEquals(listOf("2.ts"), fetched.toList())
            assertEquals("replacement", play(2))
            dir.listFiles()!!.forEach { store.forget(documentIdentity(provider.uri(it))) }
            fetched.clear()
            download(2, "replacement", 0)
            assertEquals(listOf("1.ts", "2.ts", "init.mp4"), fetched.sorted())
            assertEquals("replacement", play(2))
            assertEquals("original", play(1))
            before.forEach { (name, contents) -> assertEquals(contents, File(dir, name).readText()) }
            // A legacy prefix needs a new target for its unfinished second track.
            // Interrupt the manifest replacement and recreate storage on retry.
            val manifest = File(dir, "1.m3u8")
            provider.onRead = {
                if ("xtra-1-2.ts" in manifest.readText()) {
                    provider.onRead = null
                    manifest.writeText("#EXTM3U")
                }
            }
            val interrupted = runCatching { download(1, "original", 1) }.exceptionOrNull()
            assertEquals(true, interrupted is com.github.andreyasadchy.xtra.util.DownloadStorageException)
            assertEquals("#EXTM3U", manifest.readText())
            fetched.clear()
            download(1, "original", 1)
            assertEquals(listOf("2.ts"), fetched.toList())
            assertEquals("original", play(1))
            assertEquals("replacement", play(2))
        } finally {
            dir.listFiles()?.forEach { store.forget(documentIdentity(provider.uri(it))) }
        }
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    fun providerRanges() {
        val provider = DownloadTestProvider(folder.root)
        exercise(provider.wrap(context), provider.tree.toString(), provider)
    }

    private fun exercise(ctx: Context, path: String, provider: DownloadTestProvider?) = runBlocking {
        val id = System.nanoTime().toString()
        val dir = folder.newFolder("${id}720p")
        val fetched = ConcurrentLinkedQueue<String>()
        val store = VodSegmentStore(File(ctx.noBackupFilesDir, "vod-segments"))
        suspend fun download(date: Long, range: IntRange, checkpoint: Int = 0) {
            val video = OfflineVideo(videoId = id, quality = "720p", downloadDate = date)
            val tracks = range.map { Segment("$it.ts", 10f, null, null) }
            val playlist = MediaPlaylist(10, emptyList(), "init.mp4", tracks, true)
            var progress = checkpoint
            VodPlaylistStorage(ctx).download(video, path, "https://example.org/720p/", playlist, checkpoint,
                onPrepared = { video.url = it },
                fetch = { uri, out -> fetched.add(uri); out.write(uri.toByteArray()) },
                onCommitted = { progress++ },
            )
            assertEquals(range.count(), progress)
            val saved = File(dir, "$date.m3u8").inputStream().use(PlaylistUtils::parseMediaPlaylist)
            assertEquals(tracks.map { provider?.uri(File(dir, it.uri))?.toString() ?: it.uri }, saved.segments.map { it.uri })
        }
        fun play(videoId: String = id, path: String = "720p/2.ts", offset: Long = 0): String {
            val source = VodPlaybackIndex.factory(ctx, videoId, DataSource.Factory {
                ByteArrayDataSource("network".toByteArray())
            }).createDataSource()
            return try {
                val spec = DataSpec.Builder().setUri("https://example.org/$path".toUri()).setPosition(offset).build()
                val data = ByteArray(source.open(spec).toInt())
                assertEquals(data.size, source.read(data, 0, data.size))
                data.decodeToString()
            } finally { source.close() }
        }
        try {
            assertEquals(id, VodPlaybackIndex.videoId("xtra-live:config:vod:$id:hash:1:2"))
            assertEquals(null, VodPlaybackIndex.videoId("xtra-live:config:channel:hash:1:2"))
            val playlistUrl = "https://example.org/720p/index.m3u8"
            VodPlaybackIndex.enable(id, playlistUrl)
            assertEquals("network", play())
            download(1, 1..3)
            assertEquals("2.ts", play())
            assertEquals("ts", play(offset = 2))
            assertEquals("network", play(videoId = "other"))
            assertEquals("network", play(path = "480p/2.ts"))
            assertEquals("network", play(path = "720p/index.m3u8"))
            assertEquals(listOf("1.ts", "2.ts", "3.ts", "init.mp4"), fetched.sorted())
            fetched.clear()
            download(2, 2..4)
            assertEquals(listOf("4.ts"), fetched.toList())
            fetched.clear()
            if (provider != null) {
                // Finish a new registration before the original provider read reports failure.
                provider.onRead = {
                    provider.onRead = null
                    runBlocking { download(2, 2..4, 3) }
                    throw java.io.FileNotFoundException("stale handle")
                }
                assertEquals("network", play())
                assertEquals("2.ts", play())
                assertEquals(true, fetched.isEmpty())
            }
            val manifest = File(dir, "2.m3u8")
            val savedRange = manifest.readText()
            if (provider == null) {
                // An unchanged local resume should not replace the manifest.
                assertEquals(true, manifest.setLastModified(1_600_000_000_000L))
                val before = manifest.lastModified()
                download(2, 2..4, 3)
                assertEquals(before, manifest.lastModified())
                assertEquals(savedRange, manifest.readText())
            }
            val mismatch = runCatching { download(2, 1..3, 1) }.exceptionOrNull()
            assertEquals(true, mismatch is com.github.andreyasadchy.xtra.util.DownloadStorageException)
            assertEquals(savedRange, File(dir, "2.m3u8").readText())
            assertEquals(true, fetched.isEmpty())
            File(dir, "2.ts").writeText("oops")
            assertEquals("network", play())
            download(2, 2..4, 3)
            assertEquals("2.ts", play())
            assertEquals(listOf("2.ts"), fetched.toList())
            assertEquals("2.ts", File(dir, "2.ts").readText())
        } finally {
            dir.listFiles()?.forEach { store.forget(provider?.uri(it)?.let(::documentIdentity) ?: it.canonicalPath) }
        }
    }
}
