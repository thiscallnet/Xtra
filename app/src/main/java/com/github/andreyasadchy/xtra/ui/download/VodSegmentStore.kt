package com.github.andreyasadchy.xtra.ui.download

import com.github.andreyasadchy.xtra.util.DownloadStorageException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.DigestOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One receipt per output, independent of any particular download's ordered progress.
 * A playlist is written before its tracks and cannot establish that a track is complete.
 * Call on an IO dispatcher. Only digests are retained in private storage.
 */
internal class VodSegmentStore(private val directory: File) {
    companion object {
        private val writers = Array(64) { Mutex() }

        fun writeAtomically(target: File, bytes: ByteArray) {
            val temp = File.createTempFile(".vod-", ".part", target.absoluteFile.parentFile)
            try {
                temp.outputStream().use {
                    it.write(bytes)
                    it.fd.sync()
                }
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } finally {
                temp.delete()
            }
        }
    }

    private fun receipt(destination: String): File {
        val key = sha256(destination.toByteArray()).toHexString()
        return File(File(directory, key.take(2)), key)
    }

    /** Return a verified snapshot so a concurrent delete or replacement cannot change the bytes served. */
    fun readVerified(destination: String, source: String, open: () -> InputStream?): ByteArray? {
        val file = receipt(destination)
        if (file.length() != 64L) return null
        val record = file.readBytes()
        if (record.size != 64 || !record.copyOfRange(0, 32).contentEquals(sha256(source.toByteArray()))) return null
        val bytes = open()?.use { input ->
            // File-backed inputs expose their size. Skip pipes and unusually large segments
            // rather than growing and copying an unbounded playback buffer.
            val size = (input as? java.io.FileInputStream)?.channel?.size() ?: return null
            if (size !in 1L..16L * 1024 * 1024) return null
            val data = ByteArray(size.toInt())
            java.io.DataInputStream(input).readFully(data)
            if (input.read() != -1) return null
            data
        } ?: return null
        return bytes.takeIf { record.copyOfRange(32, 64).contentEquals(sha256(it)) }
    }

    fun hasReceipt(destination: String): Boolean = receipt(destination).isFile

    fun forget(destination: String) {
        receipt(destination).delete()
    }

    suspend fun ensure(
        destination: String,
        source: String,
        legacyComplete: Boolean,
        open: () -> InputStream?,
        publish: (File) -> Unit,
        verifyWrite: Boolean,
        staging: File,
        fetch: suspend (OutputStream) -> Unit,
    ) {
        // Bound lock memory even for very long VODs. A cancelled writer never counts as a hit.
        writers[destination.hashCode() and (writers.size - 1)].withLock {
            val file = receipt(destination)
            // The same destination always owns the same staging file. Under the writer
            // lock it can only be left over from an interrupted attempt, even on a hit.
            val temp = File(staging, ".xtra-vod-${file.name}.part")
            storage { Files.deleteIfExists(temp.toPath()) }
            val identity = sha256(source.toByteArray())
            val hit = storage {
                if (file.isFile) {
                    val record = if (file.length() in 32L..64L) file.readBytes() else byteArrayOf()
                    if (record.size >= 32 && !record.copyOfRange(0, 32).contentEquals(identity)) {
                        throw DownloadStorageException("Conflicting VOD segment sources")
                    }
                    record.size == 64 && record.copyOfRange(32, 64).contentEquals(digest(open()))
                } else {
                    // Only the persisted prefix of a pre-upgrade job is trusted, never a sibling playlist.
                    legacyComplete && open()?.use { it.read() != -1 } == true
                }
            }
            if (hit) return
            storage { Files.createFile(temp.toPath()) }
            try {
                val hash = MessageDigest.getInstance("SHA-256")
                val stage = storage { DigestOutputStream(temp.outputStream(), hash) }
                // Only classify destination errors as storage failures. The fetch itself may fail offline.
                val output = object : OutputStream() {
                    override fun write(b: Int) = storage { stage.write(b) }
                    override fun write(b: ByteArray, off: Int, len: Int) = storage { stage.write(b, off, len) }
                    override fun flush() = storage { stage.flush() }
                    override fun close() = storage { stage.close() }
                }
                output.use { fetch(it) }
                if (temp.length() == 0L) throw IOException("Empty VOD segment")
                val checksum = hash.digest()
                currentCoroutineContext().ensureActive()
                storage {
                    file.parentFile!!.mkdirs()
                    // A nonempty partial provider write must never qualify as a legacy checkpoint.
                    writeAtomically(file, identity)
                    publish(temp)
                    if (verifyWrite && !checksum.contentEquals(digest(open()))) {
                        throw DownloadStorageException("Incomplete VOD segment write")
                    }
                    writeAtomically(file, identity + checksum)
                }
            } finally {
                temp.delete()
            }
        }
    }

    private inline fun <T> storage(block: () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: DownloadStorageException) {
        throw e
    } catch (e: Exception) {
        throw DownloadStorageException("Unable to store VOD segment", e)
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)

    private suspend fun digest(input: InputStream?): ByteArray? = input?.use {
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            currentCoroutineContext().ensureActive()
            val n = it.read(buffer)
            if (n < 0) break
            hash.update(buffer, 0, n)
        }
        hash.digest()
    }
}
