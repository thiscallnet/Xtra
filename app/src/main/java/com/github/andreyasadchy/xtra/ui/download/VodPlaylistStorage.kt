package com.github.andreyasadchy.xtra.ui.download

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.core.net.toUri
import com.github.andreyasadchy.xtra.model.ui.OfflineVideo
import com.github.andreyasadchy.xtra.util.DownloadStorageException
import com.github.andreyasadchy.xtra.util.createOrFindDirectory
import com.github.andreyasadchy.xtra.util.m3u8.MediaPlaylist
import com.github.andreyasadchy.xtra.util.m3u8.PlaylistUtils
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Playlist and track storage shared by overlapping ranges. Caller supplies the network transport. */
internal class VodPlaylistStorage(context: Context) {
    private val staging = context.cacheDir
    private val pendingManifests = File(context.noBackupFilesDir, "vod-manifests")
    private val resolver = context.contentResolver
    private val store = VodSegmentStore(File(context.noBackupFilesDir, "vod-segments"))

    private companion object {
        // Providers may silently rename duplicate creations. Serialize discovery and creation
        // for overlapping jobs, leaving transfer and verification outside the lock.
        val prepareLocks = Array(16) { Mutex() }
    }

    suspend fun download(
        video: OfflineVideo,
        path: String,
        urlPath: String,
        playlist: MediaPlaylist,
        checkpoint: Int,
        onPrepared: suspend (String) -> Unit,
        fetch: suspend (String, OutputStream) -> Unit,
        onCommitted: suspend () -> Unit,
    ) {
        val folder = video.videoId?.takeIf { it.isNotBlank() }?.plus(video.quality.orEmpty())
            ?: video.downloadDate.toString()
        val shared = path.toUri().scheme == ContentResolver.SCHEME_CONTENT
        val manifest = "${video.downloadDate}.m3u8"
        val names = (playlist.segments.map { it.uri } + listOfNotNull(playlist.initSegmentUri)).distinct()
        val files = names.associateWith { if (shared) it.substringAfterLast("%2F").substringAfterLast("/") else it }
        if (files.values.toSet().size != files.size || (files.values + folder).any {
                it.isBlank() || it == "." || it == ".." || '/' in it || it.endsWith(".m3u8", true)
            }) throw DownloadStorageException("Invalid playlist file names")

        val directory = if (shared) null else File(path, folder).canonicalFile
        val (documents, playlistUrl) = try {
            prepareLocks[folder.hashCode() and (prepareLocks.size - 1)].withLock {
                val docs = if (directory == null) {
                    documents(path.toUri(), folder, files, manifest, playlist, checkpoint)
                } else {
                    if (directory.parentFile != File(path).canonicalFile ||
                        (!directory.isDirectory && !directory.mkdirs())) {
                        throw DownloadStorageException("Invalid download directory")
                    }
                    emptyMap()
                }
                fun reference(uri: String): String = if (shared) docs.getValue(files.getValue(uri)).toString() else uri
                val stored = if (!shared) playlist else playlist.copy(
                    initSegmentUri = playlist.initSegmentUri?.let(::reference),
                    segments = playlist.segments.map { it.copy(uri = reference(it.uri)) },
                )
                val bytes = ByteArrayOutputStream().also { PlaylistUtils.writeMediaPlaylist(stored, it) }.toByteArray()
                val url = if (shared) {
                    val target = docs.getValue(manifest)
                    // A provider can assign a different document ID when replacing a missing track.
                    if (resolver.openInputStream(target)?.use { it.matches(bytes) } != true) {
                        // Providers cannot atomically replace a document. Keep the complete
                        // intended mapping until readback succeeds, even across process death.
                        val pending = pendingManifest(target, manifest)
                        pendingManifests.mkdirs()
                        VodSegmentStore.writeAtomically(pending, bytes)
                        finishManifest(target, pending, bytes)
                    }
                    target.toString()
                } else {
                    val target = File(directory, manifest)
                    if (checkpoint > 0 && target.isFile) {
                        val saved = target.inputStream().use(PlaylistUtils::parseMediaPlaylist)
                        if (saved.initSegmentUri != playlist.initSegmentUri ||
                            saved.segments.size != playlist.segments.size ||
                            saved.segments.indices.any { index ->
                                val previous = saved.segments[index]
                                val requested = playlist.segments[index]
                                previous.uri != requested.uri || previous.duration != requested.duration
                            }
                        ) throw DownloadStorageException("Saved VOD range changed")
                    }
                    if (!target.isFile || target.length() != bytes.size.toLong() || !target.inputStream().use { it.matches(bytes) }) {
                        VodSegmentStore.writeAtomically(target, bytes)
                    }
                    target.path
                }
                docs to url
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw DownloadStorageException("Unable to prepare VOD playlist", e)
        }
        onPrepared(playlistUrl)

        val rendition = urlPath.toUri().encodedPath.orEmpty()
        suspend fun transfer(uri: String, legacyComplete: Boolean) {
            val name = files.getValue(uri)
            val file = directory?.let { File(it, name) }
            val document = documents[name]
            val destination = file?.path ?: requireNotNull(document).toString()
            val source = listOf(video.videoId, video.quality, rendition, uri).joinToString("\u0000")
            store.ensure(
                destination = file?.path ?: documentIdentity(requireNotNull(document)),
                source = source,
                legacyComplete = legacyComplete,
                open = {
                    if (file != null) file.takeIf { it.isFile }?.inputStream()
                    else resolver.openInputStream(requireNotNull(document))
                        ?: throw DownloadStorageException("Unable to read VOD segment")
                },
                publish = { temp ->
                    if (file != null) {
                        java.io.RandomAccessFile(temp, "rw").use { it.fd.sync() }
                        Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                    } else {
                        val output = resolver.openOutputStream(requireNotNull(document), "wt")
                            ?: throw DownloadStorageException("Unable to write VOD segment")
                        output.use { out -> temp.inputStream().use { it.copyTo(out, 64 * 1024) } }
                    }
                },
                verifyWrite = shared,
                staging = directory ?: staging,
                fetch = { fetch(uri, it) },
            )
            video.videoId?.let { VodPlaybackIndex.register(it, urlPath + uri, destination, source) }
        }
        playlist.initSegmentUri?.let { transfer(it, checkpoint > 0) }
        DownloadIo.forEachParallelOrdered(
            items = playlist.segments.withIndex(),
            concurrency = 10,
            fetch = { (index, segment) -> transfer(segment.uri, index < checkpoint) },
            consume = { (index, _), _ -> if (index >= checkpoint) onCommitted() },
        )
    }

    private fun java.io.InputStream.matches(bytes: ByteArray): Boolean {
        val buffer = ByteArray(8192)
        var offset = 0
        while (true) {
            val count = read(buffer)
            if (count < 0) return offset == bytes.size
            if (count > bytes.size - offset) return false
            for (i in 0 until count) if (buffer[i] != bytes[offset++]) return false
        }
    }

    private fun pendingManifest(uri: Uri, manifest: String): File {
        val key = "${documentIdentity(uri)}\u0000$manifest"
        return File(pendingManifests, java.security.MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).toHexString())
    }

    private fun finishManifest(uri: Uri, pending: File, bytes: ByteArray) {
        val output = resolver.openOutputStream(uri, "wt") ?: throw DownloadStorageException("Unable to open VOD output")
        output.use { it.write(bytes) }
        if (resolver.openInputStream(uri)?.use { it.matches(bytes) } != true) {
            throw DownloadStorageException("Incomplete VOD playlist write")
        }
        Files.deleteIfExists(pending.toPath())
    }

    // One listing per range instead of scanning the entire directory for each segment.
    private suspend fun documents(
        tree: Uri, folder: String, files: Map<String, String>, manifest: String,
        playlist: MediaPlaylist, checkpoint: Int,
    ): Map<String, Uri> {
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val parent = resolver.createOrFindDirectory(root, folder)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent))
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
        val docs = mutableMapOf<String, Uri>()
        val cursor = resolver.query(children, columns, null, null, null)
            ?: throw DownloadStorageException("Missing VOD folder")
        cursor.use {
            if (it.extras.getBoolean(DocumentsContract.EXTRA_LOADING) || it.extras.containsKey(DocumentsContract.EXTRA_ERROR)) {
                throw DownloadStorageException("Incomplete VOD folder listing")
            }
            val id = it.getColumnIndexOrThrow(columns[0])
            val name = it.getColumnIndexOrThrow(columns[1])
            val type = it.getColumnIndexOrThrow(columns[2])
            while (it.moveToNext()) {
                if (it.getString(type) != Document.MIME_TYPE_DIR) {
                    val displayName = it.getString(name)
                    if (displayName in docs) throw DownloadStorageException("Ambiguous VOD document name")
                    docs[displayName] = DocumentsContract.buildDocumentUriUsingTree(tree, it.getString(id))
                }
            }
        }
        docs[manifest]?.let { target ->
            val pending = pendingManifest(target, manifest)
            if (pending.isFile) {
                val bytes = pending.readBytes()
                if (resolver.openInputStream(target)?.use { it.matches(bytes) } == true) {
                    Files.deleteIfExists(pending.toPath())
                } else {
                    finishManifest(target, pending, bytes)
                }
            }
        }
        val names = files.values.toSet()
        val selected = mutableMapOf<String, Uri>()
        // Private receipts can disappear on restore. Only trust the documents actually
        // referenced by this playlist, resolved under the current tree grant.
        fun alternateName(name: String) = "xtra-${manifest.removeSuffix(".m3u8")}-$name"
        // Before the first successful manifest write all reserved targets are empty.
        // Rebuild a truncated manifest in that case instead of treating it as a checkpoint.
        fun needsSavedTarget(name: String): Boolean {
            val uri = docs[alternateName(name)] ?: return false
            return !store.hasReceipt(documentIdentity(uri)) &&
                resolver.openInputStream(uri)?.use { it.read() != -1 } != false
        }
        if (manifest in docs && (checkpoint > 0 || names.any(::needsSavedTarget))) {
            val saved = resolver.openInputStream(docs.getValue(manifest))?.use(PlaylistUtils::parseMediaPlaylist)
                ?: throw DownloadStorageException("Unable to read saved VOD playlist")
            if (saved.segments.size != playlist.segments.size ||
                (saved.initSegmentUri == null) != (playlist.initSegmentUri == null) ||
                saved.segments.indices.any { saved.segments[it].duration != playlist.segments[it].duration }
            ) throw DownloadStorageException("Saved VOD range changed")
            val childrenById = docs.filterKeys { !it.endsWith(".m3u8", true) }.values.associateBy(::documentIdentity)
            fun retain(source: String, reference: String, committed: Boolean) {
                val uri = childrenById[documentIdentity(reference.toUri())] ?: return
                val name = files.getValue(source)
                // A restored document ID establishes where the bytes live, not which
                // source they belong to. Check the entire range before changing its playlist.
                if (docs[name] != uri && docs[alternateName(name)] != uri) {
                    throw DownloadStorageException("Saved VOD track changed")
                }
                // Parallel writes can finish beyond the checkpoint. Reuse this range's
                // own target, but transfer() still requires verification or a fresh fetch.
                if (!committed && docs[alternateName(name)] != uri) return
                val previous = selected.put(name, uri)
                if (previous != null && previous != uri) throw DownloadStorageException("Ambiguous VOD checkpoint")
            }
            playlist.initSegmentUri?.let { retain(it, requireNotNull(saved.initSegmentUri), checkpoint > 0) }
            for (index in playlist.segments.indices) {
                retain(playlist.segments[index].uri, saved.segments[index].uri, index < checkpoint)
            }
            if (selected.values.toSet().size != selected.size) throw DownloadStorageException("Duplicate VOD checkpoint document")
        }
        for (name in names + manifest) {
            currentCoroutineContext().ensureActive()
            if (name in selected) continue
            // A legacy sibling may still play this document. Opening it with "wt" destroys
            // its bytes even if the replacement fails. Give this range its own stable target
            // before publishing the playlist, including when resuming an interrupted write.
            val existing = docs[name]
            val alternate = alternateName(name)
            val separate = docs[alternate]
            val target = when {
                name == manifest -> name
                separate != null && alternate !in names && store.hasReceipt(documentIdentity(separate)) -> alternate
                existing == null || store.hasReceipt(documentIdentity(existing)) -> name
                alternate in names || (separate != null &&
                    resolver.openInputStream(separate)?.use { it.read() == -1 } != true) ->
                    throw DownloadStorageException("Conflicting VOD document")
                else -> alternate
            }
            selected[name] = docs.getOrPut(target) {
                val mime = if (name.endsWith(".m3u8")) "application/vnd.apple.mpegurl" else "application/octet-stream"
                DocumentsContract.createDocument(resolver, parent, mime, target)
                    ?: throw DownloadStorageException("Unable to create VOD document")
            }
        }
        return selected
    }
}


// Tree grants can differ while identifying the same underlying provider document.
internal fun documentIdentity(uri: Uri): String =
    "document:${uri.authority}\u0000${DocumentsContract.getDocumentId(uri)}"
