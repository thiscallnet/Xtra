package com.github.andreyasadchy.xtra.player.hls

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.github.andreyasadchy.xtra.BuildConfig
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** One-use handoff seeds, never a cache for ongoing live playlist refreshes. */
object ProbedPlaylists {
    data class Snapshot(val uri: Uri, val bytes: ByteArray, val elapsedMs: Long)
    private val snapshots = LinkedHashMap<String, Snapshot>()

    @Synchronized
    fun remember(requestUri: String, responseUri: String, text: String) {
        if (!text.startsWith("#EXTM3U") || text.length > 512 * 1024) return
        val now = SystemClock.elapsedRealtime()
        snapshots.entries.removeAll { now - it.value.elapsedMs > 2_000L }
        snapshots[requestUri] = Snapshot(Uri.parse(responseUri), text.toByteArray(Charsets.UTF_8), now)
        while (snapshots.size > 8) snapshots.remove(snapshots.keys.first())
    }

    @Synchronized
    fun take(uri: String): Snapshot? = snapshots.remove(uri)?.takeIf {
        SystemClock.elapsedRealtime() - it.elapsedMs <= 2_000L
    }
}

/** Owned by one HLS factory/configuration. Only the player can consume a preview master. */
internal class PreviewMasters(private val now: () -> Long = SystemClock::elapsedRealtime) {
    private val entries = LinkedHashMap<Uri, ProbedPlaylists.Snapshot>()

    private fun fresh(snapshot: ProbedPlaylists.Snapshot) = now() - snapshot.elapsedMs in 0L..2_000L

    @Synchronized
    fun hasFresh(uri: Uri): Boolean = entries[uri]?.let(::fresh) == true

    @Synchronized
    fun remember(uri: Uri, text: String) {
        if (!text.startsWith("#EXTM3U") || text.length > 512 * 1024) return
        val bytes = text.toByteArray()
        if (bytes.size > 512 * 1024) return
        entries.remove(uri)
        entries[uri] = ProbedPlaylists.Snapshot(uri, bytes, now())
        while (entries.size > 2) entries.remove(entries.keys.first())
    }

    @Synchronized
    fun forPlayback(uri: Uri, upstream: DataSource.Factory): DataSource.Factory {
        val snapshot = entries.remove(uri) ?: return upstream
        if (!fresh(snapshot)) return upstream
        val pending = AtomicReference<ProbedPlaylists.Snapshot?>(snapshot)
        return DataSource.Factory {
            ProbedPlaylistDataSource(upstream.createDataSource()) { url ->
                if (url != uri.toString()) return@ProbedPlaylistDataSource null
                val seed = pending.getAndSet(null)?.takeIf(::fresh)
                if (seed != null && BuildConfig.DEBUG) Log.d("StreamStartup", "preview master reused")
                seed
            }
        }
    }
}

/** One selected master only. The normal Media3 loader still owns parsing, variants and retries. */
internal class SelectedLivePlaylist @androidx.annotation.VisibleForTesting constructor(
    private val waitMs: Long,
    private val onTimeout: (() -> Unit)?,
) {
    constructor() : this(750, null)
    private class Pending(val url: String, val fingerprint: String, val task: PlaylistRequest<ProbedPlaylists.Snapshot?>)
    private val pending = AtomicReference<Pending?>()

    fun start(scope: CoroutineScope, url: String, fingerprint: String, source: ((okhttp3.Call) -> Unit) -> DataSource) {
        val task = PlaylistRequest { register -> readMaster(source(register), url) }
        val next = Pending(url, fingerprint, task)
        pending.getAndSet(next)?.task?.cancel()
        scope.launch(Dispatchers.IO) {
            task.run()
            delay(2_000)
            pending.compareAndSet(next, null)
        }
    }

    fun forSource(upstream: DataSource.Factory, uri: Uri?, fingerprint: String): DataSource.Factory {
        val entry = pending.get() ?: return upstream
        if (entry.url != uri?.toString() || entry.fingerprint != fingerprint) return upstream
        return DataSource.Factory {
            ProbedPlaylistDataSource(upstream.createDataSource()) { url -> take(url, fingerprint) }
        }
    }

    // Only the loader thread can wait, and only for the exact initial GET.
    private fun take(url: String, fingerprint: String): ProbedPlaylists.Snapshot? {
        val entry = pending.get() ?: return null
        if (entry.url != url || entry.fingerprint != fingerprint || !pending.compareAndSet(entry, null)) return null
        return entry.task.await(waitMs, onTimeout)?.takeIf { SystemClock.elapsedRealtime() - it.elapsedMs <= 2_000 }
    }

    private fun readMaster(source: DataSource, url: String): ProbedPlaylists.Snapshot? {
        val spec = DataSpec.Builder().setUri(url).setFlags(DataSpec.FLAG_ALLOW_GZIP).build()
        try {
            source.open(spec)
            val bytes = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = source.read(buffer, 0, buffer.size)
                if (count < 0) break
                if (count == 0 || bytes.size() + count > 512 * 1024) return null
                bytes.write(buffer, 0, count)
            }
            val payload = bytes.toByteArray()
            if (payload.size < 7 || payload.decodeToString(0, 7) != "#EXTM3U") return null
            return ProbedPlaylists.Snapshot(source.uri ?: spec.uri, payload, SystemClock.elapsedRealtime())
        } finally {
            source.close()
        }
    }
}

/** Uses a response from the selected stream or VAFT for the first load only. */
@OptIn(UnstableApi::class)
class ProbedPlaylistDataSource(
    private val upstream: DataSource,
    private val lookup: (String) -> ProbedPlaylists.Snapshot? = ProbedPlaylists::take,
) : DataSource {
    private var active: DataSource? = null
    private val listeners = mutableListOf<TransferListener>()

    override fun addTransferListener(transferListener: TransferListener) {
        listeners += transferListener
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val seed = if (dataSpec.httpMethod == DataSpec.HTTP_METHOD_GET && dataSpec.httpBody == null &&
            dataSpec.position == 0L && dataSpec.length == androidx.media3.common.C.LENGTH_UNSET.toLong()
        ) {
            lookup(dataSpec.uri.toString())
        } else null
        if (seed != null && BuildConfig.DEBUG) Log.d("StreamStartup", "handoff playlist seed reused ageMs=${SystemClock.elapsedRealtime() - seed.elapsedMs}")
        val source = if (seed != null) ByteArrayDataSource(seed.bytes).also { memory ->
            listeners.forEach(memory::addTransferListener)
        } else upstream
        active = source
        return source.open(if (seed != null) dataSpec.withUri(seed.uri) else dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        checkNotNull(active).read(buffer, offset, length)

    override fun getUri(): Uri? = active?.uri
    override fun getResponseHeaders(): Map<String, List<String>> = active?.responseHeaders.orEmpty()
    override fun close() {
        try { active?.close() } finally { active = null }
    }
}
