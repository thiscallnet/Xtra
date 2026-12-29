package com.github.andreyasadchy.xtra.ui.download

import android.annotation.SuppressLint
import android.content.ContentResolver
import android.provider.DocumentsContract
import androidx.core.net.toUri
import com.github.andreyasadchy.xtra.XtraModule
import com.github.andreyasadchy.xtra.model.ui.DownloadProgress
import com.github.andreyasadchy.xtra.model.ui.OfflineVideo
import com.github.andreyasadchy.xtra.repository.OfflineVideosRepository
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.DownloadStorageException
import com.github.andreyasadchy.xtra.util.NetworkUtils
import com.github.andreyasadchy.xtra.util.NetworkUtils.executeAsync
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.UUID

// Whole-file downloads cannot resume a partial write. Never open a previous attempt
// or a completed copy for output, even when two rows have the same clip and quality.
internal suspend fun DownloadCheckpoints.saveClip(
    repository: OfflineVideosRepository,
    resolver: ContentResolver,
    video: OfflineVideo,
    progress: DownloadProgress,
    transfer: suspend (OutputStream) -> Long,
) {
    val directory = requireNotNull(video.downloadPath)
    val stem = video.clipId?.takeIf { it.isNotBlank() }?.let { it + video.quality.orEmpty() }
        ?: video.downloadDate.toString()
    require('/' !in stem)
    val tree = directory.toUri()
    val document = if (tree.scheme == ContentResolver.SCHEME_CONTENT) {
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        // Providers need not support rename. Request a fresh name and publish the returned URI only on success.
        DocumentsContract.createDocument(resolver, parent, "video/mp4", "$stem-${UUID.randomUUID()}.mp4")
            ?: throw DownloadStorageException("Unable to create clip")
    } else null
    val file = if (document == null) {
        val target = File(directory, "$stem.mp4")
        if (target.createNewFile()) target else File.createTempFile("$stem-clip-", ".mp4", File(directory))
    } else null
    try {
        val output = file?.outputStream() ?: resolver.openOutputStream(requireNotNull(document), "wt")
            ?: throw DownloadStorageException("Unable to open clip")
        val bytes = output.use { transfer(it) }
        if (bytes <= 0L || (file != null && file.length() != bytes)) throw IOException("Incomplete clip")
        publishClip(repository, video, progress, file?.path ?: document.toString(), bytes)
    } catch (error: Throwable) {
        try {
            if (file != null) file.delete() else DocumentsContract.deleteDocument(resolver, requireNotNull(document))
        } catch (cleanup: Exception) {
            error.addSuppressed(cleanup)
        }
        throw error
    }
}

private fun checkClipStatus(status: Int) {
    if (status != 200) throw IOException("Expected a complete clip, received HTTP $status")
}

@SuppressLint("NewApi")
internal suspend fun XtraModule.streamClip(
    url: String,
    networkLibrary: String?,
    client: Lazy<OkHttpClient>,
    output: OutputStream,
    timeoutMs: Long,
): Long {
    val engine = if (networkLibrary == C.HTTP_ENGINE) httpEngine.value else null
    if (engine == null) {
        return client.value.newCall(Request.Builder().url(url).build()).executeAsync().use { response ->
            checkClipStatus(response.code)
            val length = response.body.contentLength()
            if (length > NetworkUtils.MAX_STREAM_BYTES) throw IOException("Clip exceeds download limit")
            val bytes = NetworkUtils.copyToLimited(response.body.byteStream(), output)
            if (length >= 0 && bytes != length) throw IOException("Incomplete clip")
            bytes
        }
    }
    val response = suspendCancellableCoroutine { continuation ->
        val timeout = NetworkUtils.HttpEngineStreamTimeout(timeoutMs)
        val request = engine.newUrlRequestBuilder(
            url, httpExecutor.value,
            NetworkUtils.OutputStreamUrlCallback(continuation, timeout, output, validateStatus = ::checkClipStatus),
        ).build()
        timeout.start(request, continuation)
        request.start()
        continuation.invokeOnCancellation {
            request.cancel()
            timeout.stop()
        }
    }
    val headers = response.info.headers.asMap
    // HttpEngine reports the encoded length but hands us decoded bytes.
    val length = headers["Content-Length"]?.singleOrNull()?.toLongOrNull()
    if (length != null && headers["Content-Encoding"].isNullOrEmpty() && response.bytes != length) {
        throw IOException("Incomplete clip")
    }
    return response.bytes
}
