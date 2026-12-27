package com.github.andreyasadchy.xtra.ui.download

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.File
import java.io.IOException

/** Process-local addresses only. The download and its durable receipt remain owned by Downloads. */
@OptIn(UnstableApi::class)
internal object VodPlaybackIndex {
    private data class Key(val videoId: String, val path: String)
    private data class Track(val destination: String, val source: String)
    private val enabled = linkedSetOf<Key>()
    private val tracks = object : LinkedHashMap<Key, Track>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, Track>?) = size > 16_384
    }

    // StreamMedia3Runtime adds a configuration fingerprint and optional source instance suffix.
    fun videoId(mediaId: String): String? {
        val parts = mediaId.split(':', limit = 5)
        if (parts.first() == "xtra-vod") return parts.getOrNull(1)?.takeIf { it.toLongOrNull() != null }
        return parts.getOrNull(3)?.takeIf {
            parts.size == 5 && parts[0] == "xtra-live" && parts[2] == "vod" && it.toLongOrNull() != null
        }
    }

    private fun key(videoId: String, uri: Uri): Key? {
        val path = uri.encodedPath ?: return null
        if (uri.scheme != "https" || path.endsWith(".m3u8", true)) return null
        return Key(videoId, path)
    }

    @Synchronized
    fun enable(videoId: String, playlistUrl: String) {
        val path = playlistUrl.toUri().encodedPath ?: return
        val key = Key(videoId, path.substringBeforeLast('/'))
        enabled.remove(key)
        enabled.add(key)
        if (enabled.size > 64) enabled.remove(enabled.first())
    }

    @Synchronized
    fun register(videoId: String, url: String, destination: String, source: String) {
        val key = key(videoId, url.toUri()) ?: return
        if (Key(videoId, key.path.substringBeforeLast('/')) !in enabled) return
        synchronized(tracks) { tracks[key] = Track(destination, source) }
    }

    fun factory(context: Context, videoId: String, upstream: DataSource.Factory): DataSource.Factory {
        val store = VodSegmentStore(File(context.noBackupFilesDir, "vod-segments"))
        return DataSource.Factory {
            VodPlaybackDataSource(upstream.createDataSource()) { uri ->
                val key = key(videoId, uri) ?: return@VodPlaybackDataSource null
                val track = synchronized(tracks) { tracks[key] } ?: return@VodPlaybackDataSource null
                val bytes = try {
                    val destination = if (track.destination.startsWith("content://")) {
                        documentIdentity(track.destination.toUri())
                    } else track.destination
                    store.readVerified(destination, track.source) {
                        if (track.destination.startsWith("content://")) {
                            context.contentResolver.openInputStream(track.destination.toUri())
                        } else File(track.destination).inputStream()
                    }
                } catch (_: IOException) {
                    null
                } catch (_: RuntimeException) {
                    // Revoked access or a provider that disappeared must not break streaming.
                    null
                }
                if (bytes == null) synchronized(tracks) {
                    // A repair can publish an equal replacement while verification is in flight.
                    if (tracks[key] === track) tracks.remove(key)
                }
                bytes
            }
        }
    }
}

@OptIn(UnstableApi::class)
private class VodPlaybackDataSource(
    private val upstream: DataSource,
    private val lookup: (Uri) -> ByteArray?,
) : DataSource {
    private val listeners = mutableListOf<TransferListener>()
    private var active: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        listeners += transferListener
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val bytes = if (dataSpec.httpMethod == DataSpec.HTTP_METHOD_GET && dataSpec.httpBody == null) {
            lookup(dataSpec.uri)
        } else null
        val source = if (bytes != null && dataSpec.position < bytes.size &&
            (dataSpec.length < 0 || dataSpec.length <= bytes.size - dataSpec.position)) {
            ByteArrayDataSource(bytes).also { memory -> listeners.forEach(memory::addTransferListener) }
        } else upstream
        active = source
        return source.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        checkNotNull(active).read(buffer, offset, length)

    override fun getUri(): Uri? = active?.uri
    override fun getResponseHeaders(): Map<String, List<String>> = active?.responseHeaders.orEmpty()
    override fun close() {
        try { active?.close() } finally { active = null }
    }
}
