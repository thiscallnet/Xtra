package com.github.andreyasadchy.xtra.ui.download

import com.github.andreyasadchy.xtra.util.NetworkUtils
import com.github.andreyasadchy.xtra.util.NetworkUtils.executeAsync
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.Call
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal const val MAX_VOD_SEGMENT_BYTES = 64L * 1024 * 1024

internal suspend fun streamVodSegment(client: Call.Factory, url: String, output: OutputStream) {
    client.newCall(Request.Builder().url(url).build()).executeAsync().use { response ->
        checkVodResponse(response.code)
        val expected = response.body.contentLength()
        if (expected > MAX_VOD_SEGMENT_BYTES) throw IOException("Oversized VOD segment")
        val copied = NetworkUtils.copyToLimited(response.body.byteStream(), output, MAX_VOD_SEGMENT_BYTES)
        if (copied == 0L || (expected >= 0 && copied != expected)) throw IOException("Incomplete VOD segment")
    }
}

// Keep only file handles in the ordered queue. A failed sibling can cancel
// consumption of already fetched segments, so cleanup belongs to the whole batch.
internal class VodSegmentTransfer(
    private val directory: File,
    private val fetch: suspend (String, OutputStream) -> Unit,
) {
    private fun newPart() = Files.createFile(directory.toPath().resolve("vod-${UUID.randomUUID()}.part")).toFile()

    suspend fun write(uri: String, open: () -> OutputStream): Long {
        val temp = newPart()
        try {
            temp.outputStream().use { fetch(uri, it) }
            return publish(temp, open)
        } finally {
            Files.deleteIfExists(temp.toPath())
        }
    }

    private suspend fun publish(file: File, open: () -> OutputStream): Long {
        currentCoroutineContext().ensureActive()
        if (file.length() !in 1..MAX_VOD_SEGMENT_BYTES) throw IOException("Invalid VOD segment size")
        return file.inputStream().use { input -> open().use { output -> input.copyTo(output) } }
    }

    suspend fun appendOrdered(uris: List<String>, open: () -> OutputStream, committed: suspend (Long) -> Unit) {
        val pending = ConcurrentHashMap.newKeySet<File>()
        try {
            DownloadIo.forEachParallelOrdered(
                items = uris,
                concurrency = 10,
                fetch = { uri ->
                    val file = newPart()
                    pending.add(file)
                    file.outputStream().use { fetch(uri, it) }
                    file
                },
                consume = { _, file ->
                    committed(publish(file, open))
                    Files.deleteIfExists(file.toPath())
                    pending.remove(file)
                },
            )
        } finally {
            pending.forEach { Files.deleteIfExists(it.toPath()) }
        }
    }
}
