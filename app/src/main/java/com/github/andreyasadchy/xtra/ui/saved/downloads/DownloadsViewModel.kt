package com.github.andreyasadchy.xtra.ui.saved.downloads

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.JsonReader
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.cachedIn
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.model.ui.OfflineVideo
import com.github.andreyasadchy.xtra.repository.OfflineVideosRepository
import com.github.andreyasadchy.xtra.ui.download.DownloadIo
import com.github.andreyasadchy.xtra.util.createOrFindDirectory
import com.github.andreyasadchy.xtra.util.createOrFindDocument
import com.github.andreyasadchy.xtra.util.findChildDocument
import com.github.andreyasadchy.xtra.util.m3u8.MediaPlaylist
import com.github.andreyasadchy.xtra.util.m3u8.PlaylistUtils
import com.github.andreyasadchy.xtra.util.m3u8.Segment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import com.github.andreyasadchy.xtra.ui.download.VodSegmentStore
import com.github.andreyasadchy.xtra.ui.download.documentIdentity
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import kotlin.math.max

class DownloadsViewModel(
    private val applicationContext: Context,
    private val offlineVideosRepository: OfflineVideosRepository,
) : ViewModel() {

    private fun openOutputStream(uri: Uri, mode: String = "w") =
        applicationContext.contentResolver.openOutputStream(uri, mode)
            ?: throw IOException("Unable to open download output")

    private fun openFileDescriptor(uri: Uri, mode: String) =
        applicationContext.contentResolver.openFileDescriptor(uri, mode)
            ?: throw IOException("Unable to open download file")

    var selectedVideo: OfflineVideo? = null
    private val videosInUse = offlineVideosRepository.videosInUse
    private var bulkDeleteJob: Job? = null
    private val _deleteFailed = MutableStateFlow(false)
    val deleteFailed = _deleteFailed.asStateFlow()
    fun acknowledgeDeleteFailure() { _deleteFailed.value = false }

    val flow = Pager(
        PagingConfig(pageSize = 30, prefetchDistance = 3, initialLoadSize = 30),
    ) {
        offlineVideosRepository.getAll()
    }.flow.cachedIn(viewModelScope)

    suspend fun getActiveDownloads(): List<OfflineVideo> {
        return offlineVideosRepository.getActiveDownloads()
    }

    fun updateDownloadStatus(video: OfflineVideo, waitForWifi: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            offlineVideosRepository.update(video.apply {
                status = if (waitForWifi) {
                    OfflineVideo.STATUS_WAITING_FOR_WIFI
                } else {
                    OfflineVideo.STATUS_PENDING
                }
            })
        }
    }

    fun finishDownload(video: OfflineVideo) = viewModelScope.launch(Dispatchers.IO) {
        offlineVideosRepository.deletionMutex.withLock {
            val current = offlineVideosRepository.getById(video.id) ?: return@withLock
            if (!current.live || current.status == OfflineVideo.STATUS_DOWNLOADED || current.chatUrl != video.chatUrl) return@withLock
            if (!videosInUse.add(video.id)) return@withLock
            try {
                current.chatUrl?.let { url ->
                    if (url.toUri().scheme == ContentResolver.SCHEME_CONTENT) {
                        openFileDescriptor(url.toUri(), "rw").use { descriptor ->
                            FileOutputStream(descriptor.fileDescriptor).channel.use {
                                DownloadIo.finishLiveChat(it, current.chatBytes, current.liveCommentsArrayStarted)
                            }
                        }
                    } else {
                        FileChannel.open(localFile(url).toPath(), StandardOpenOption.WRITE).use {
                            DownloadIo.finishLiveChat(it, current.chatBytes, current.liveCommentsArrayStarted)
                        }
                    }
                }
                current.status = OfflineVideo.STATUS_DOWNLOADED
                offlineVideosRepository.update(current)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                current.status = OfflineVideo.STATUS_FAILED
                offlineVideosRepository.update(current)
            } finally {
                videosInUse.remove(video.id)
            }
        }
    }

    private val _conversionFailed = MutableStateFlow(false)
    val conversionFailed = _conversionFailed.asStateFlow()
    fun acknowledgeConversionFailure() { _conversionFailed.value = false }

    fun convertToFile(video: OfflineVideo) = viewModelScope.launch(Dispatchers.IO) {
        offlineVideosRepository.deletionMutex.withLock {
            val source = video.url ?: return@withLock
            val current = offlineVideosRepository.getById(video.id) ?: return@withLock
            if (current.url != source || !source.endsWith(".m3u8", true)) return@withLock
            if (current.status != OfflineVideo.STATUS_DOWNLOADED && current.status != OfflineVideo.STATUS_CONVERTING) return@withLock
            if (!videosInUse.add(video.id)) return@withLock
            try {
                convertPlaylist(current, source)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _conversionFailed.value = true
            } finally {
                videosInUse.remove(video.id)
            }
        }
    }

    private suspend fun convertPlaylist(video: OfflineVideo, source: String) {
        val resolver = applicationContext.contentResolver
        val shared = source.toUri().scheme == ContentResolver.SCHEME_CONTENT
        val file = if (shared) null else localFile(source)
        fun readSource() = if (file != null) {
            file.inputStream().use(PlaylistUtils::parseMediaPlaylist)
        } else {
            resolver.openInputStream(source.toUri())?.use(PlaylistUtils::parseMediaPlaylist)
                ?: throw IOException("Unable to read playlist")
        }
        val playlist = readSource()
        val count = playlist.segments.size
        if (count == 0) throw IOException("Empty playlist")
        val extension = playlist.segments.first().uri.substringAfterLast('.')
        val name = "${video.videoId.orEmpty()}${video.quality.orEmpty()}${video.downloadDate}.$extension"
        if (File(name).name != name) throw IOException("Invalid output name")

        val target = if (file != null) {
            val parent = file.parentFile?.parentFile ?: throw IOException("Missing download directory")
            val output = File(parent, name)
            if (output.createNewFile()) output.path else File.createTempFile("video-", ".$extension", parent).path
        } else {
            val uri = source.toUri()
            val parent = DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri))
            // A retry must never append to a partial conversion or overwrite a different download.
            val freshName = if (resolver.findChildDocument(parent, name, "video/mp4") == null) {
                name
            } else {
                "${java.util.UUID.randomUUID()}.$extension"
            }
            DocumentsContract.createDocument(resolver, parent, "video/mp4", freshName)?.toString()
                ?: throw IOException("Unable to create converted download")
        }

        val converting = OfflineVideo.STATUS_CONVERTING
        var committed = false
        try {
            offlineVideosRepository.updateConversionProgress(video.id, source, video.status, 0, count, converting)
            val context = currentCoroutineContext()
            val output = if (shared) openOutputStream(target.toUri(), "wt") else FileOutputStream(target)
            var bytes = 0L
            output.use { stream ->
                fun append(uri: String) {
                    if (uri == source || uri == target) throw IOException("Recursive playlist path")
                    context.ensureActive()
                    val input = if (file != null) {
                        val track = localFile(uri, file.parentFile)
                        if (track.parentFile != file.parentFile || track == file || track.path == target) {
                            throw IOException("Unexpected playlist path")
                        }
                        track.inputStream()
                    } else {
                        resolver.openInputStream(uri.toUri()) ?: throw IOException("Missing playlist segment")
                    }
                    val copied = input.use { it.copyTo(stream) }
                    if (copied == 0L) throw IOException("Empty playlist segment")
                    bytes += copied
                }
                playlist.initSegmentUri?.let(::append)
                var lastWrite = SystemClock.elapsedRealtime()
                for ((index, segment) in playlist.segments.withIndex()) {
                    append(segment.uri)
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastWrite >= 250L) {
                        offlineVideosRepository.updateConversionProgress(video.id, source, converting, index + 1, count, converting)
                        lastWrite = now
                    }
                }
                if (stream is FileOutputStream && !shared) stream.fd.sync()
            }
            val written = if (shared) documentLength(target.toUri()) else File(target).length()
            if (written != bytes) throw IOException("Incomplete converted download")
            if (readSource() != playlist) throw IOException("Playlist changed during conversion")
            context.ensureActive()
            withContext(NonCancellable) {
                val thumbnail = video.thumbnail?.takeIf {
                    it != source && File(it).isFile && File(it).parentFile != file?.parentFile
                } ?: target
                offlineVideosRepository.completeConversion(video.id, source, target, thumbnail, count)
                committed = true
            }
        } finally {
            if (!committed) withContext(NonCancellable) {
                try {
                    if (shared) deleteDocument(target.toUri()) else deleteFile(File(target))
                } finally {
                    offlineVideosRepository.updateConversionProgress(video.id, source, converting, video.progress, video.maxProgress, video.status)
                }
            }
        }

        // Cleanup is best effort. A failure here must never roll back a published file.
        try {
            deleteUnsharedMedia(source, offlineVideosRepository.getMediaPaths(), converted = playlist)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            // Retain the source when sibling ownership cannot be established.
        }
    }

    private suspend fun documentLength(uri: Uri): Long {
        val descriptor = applicationContext.contentResolver.openAssetFileDescriptor(uri, "r")
            ?: throw IOException("Missing converted download")
        descriptor.use {
            val length = it.length
            if (length >= 0) return length
            // Some document providers expose a pipe without a size. Verify it before retiring the playlist.
            it.createInputStream().use { input ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var total = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) return total
                    total += read
                }
            }
        }
    }

    // A picker can return after conversion has committed a new URL and retired the playlist.
    private suspend fun moveIfCurrent(selected: OfflineVideo, move: suspend (OfflineVideo, String) -> Unit) {
        val source = selected.url ?: return
        if (!videosInUse.add(selected.id)) return
        try {
            val current = offlineVideosRepository.getById(selected.id) ?: return
            if (current.url != source) return
            offlineVideosRepository.updateMove(source, current.apply {
                progress = 0
                maxProgress = 100
                status = OfflineVideo.STATUS_MOVING
            })
            var status = OfflineVideo.STATUS_FAILED
            try {
                move(current, source)
                status = OfflineVideo.STATUS_DOWNLOADED
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            } finally {
                withContext(NonCancellable) { offlineVideosRepository.completeMove(current.id, status) }
            }
        } finally {
            videosInUse.remove(selected.id)
        }
    }

    fun moveToSharedStorage(newUri: Uri, selected: OfflineVideo) =
        viewModelScope.launch(Dispatchers.IO) {
            moveIfCurrent(selected) { video, videoUrl ->
                if (videoUrl.endsWith(".m3u8")) {
                    val oldPlaylistFile = File(videoUrl)
                    if (oldPlaylistFile.exists()) {
                        val oldVideoDirectory = oldPlaylistFile.parentFile
                        if (oldVideoDirectory != null) {
                            val documentId = DocumentsContract.getTreeDocumentId(newUri)
                            val newDirectoryUri = DocumentsContract.buildDocumentUriUsingTree(newUri, documentId)
                            val newVideoDirectoryUri = applicationContext.contentResolver.createOrFindDirectory(newDirectoryUri, oldVideoDirectory.name)
                            val oldPlaylist = FileInputStream(oldPlaylistFile).use {
                                PlaylistUtils.parseMediaPlaylist(it)
                            }
                            val segmentUris = oldPlaylist.segments.associate { segment ->
                                val fileName = segment.uri.substringAfterLast("%2F").substringAfterLast("/")
                                fileName to applicationContext.contentResolver.createOrFindDocument(
                                    newVideoDirectoryUri,
                                    "application/octet-stream",
                                    fileName,
                                )
                            }
                            val segments = oldPlaylist.segments.map { segment ->
                                val fileName = segment.uri.substringAfterLast("%2F").substringAfterLast("/")
                                segment.copy(uri = segmentUris.getValue(fileName).toString())
                            }
                            val initSegmentUri = oldPlaylist.initSegmentUri?.let { uri ->
                                val fileName = uri.substringAfterLast("%2F").substringAfterLast("/")
                                applicationContext.contentResolver.createOrFindDocument(
                                    newVideoDirectoryUri,
                                    "application/octet-stream",
                                    fileName,
                                )
                            }
                            val newPlaylistFileUri = applicationContext.contentResolver.createOrFindDocument(
                                newVideoDirectoryUri,
                                "application/vnd.apple.mpegurl",
                                oldPlaylistFile.name,
                            )
                            openOutputStream(newPlaylistFileUri, "wt").use {
                                PlaylistUtils.writeMediaPlaylist(oldPlaylist.copy(
                                    initSegmentUri = initSegmentUri?.toString(),
                                    segments = segments
                                ), it)
                            }
                            val tracksToDelete = mutableListOf<String>()
                            oldPlaylist.segments.forEach { tracksToDelete.add(it.uri.substringAfterLast("%2F").substringAfterLast("/")) }
                            val playlists = oldVideoDirectory.listFiles { it.extension == "m3u8" && it != oldPlaylistFile }
                            playlists?.forEach { file ->
                                val p = PlaylistUtils.parseMediaPlaylist(file.inputStream())
                                p.segments.forEach { tracksToDelete.remove(it.uri.substringAfterLast("%2F").substringAfterLast("/")) }
                            }
                            if (oldPlaylist.initSegmentUri != null) {
                                val oldFile = File(oldVideoDirectory.path + File.separator + oldPlaylist.initSegmentUri.substringAfterLast("%2F").substringAfterLast("/"))
                                if (oldFile.exists()) {
                                    openOutputStream(initSegmentUri!!, "wt").use { outputStream ->
                                        oldFile.inputStream().use { inputStream ->
                                            inputStream.copyTo(outputStream)
                                        }
                                    }
                                }
                            }
                            offlineVideosRepository.updateMove(videoUrl, video.apply {
                                maxProgress = tracksToDelete.count()
                            })
                            oldPlaylist.segments.forEach { track ->
                                val oldFile = File(oldVideoDirectory.path + File.separator + track.uri.substringAfterLast("%2F").substringAfterLast("/"))
                                if (oldFile.exists()) {
                                    openOutputStream(segmentUris.getValue(oldFile.name), "wt").use { outputStream ->
                                        oldFile.inputStream().use { inputStream ->
                                            inputStream.copyTo(outputStream)
                                        }
                                    }
                                    if (tracksToDelete.contains(oldFile.name)) {
                                        oldFile.delete()
                                    }
                                }
                                offlineVideosRepository.updateMove(videoUrl, video.apply {
                                    progress += 1
                                })
                            }
                            val oldChatFile = video.chatUrl?.let { uri -> File(uri).takeIf { it.exists() } }
                            val newChatFileUri = oldChatFile?.let {
                                applicationContext.contentResolver.createOrFindDocument(newDirectoryUri, "application/json", it.name)
                            }
                            if (newChatFileUri != null) {
                                openOutputStream(newChatFileUri, "wt").use { outputStream ->
                                    oldChatFile.inputStream().use { inputStream ->
                                        inputStream.copyTo(outputStream)
                                    }
                                }
                            }
                            offlineVideosRepository.updateMove(videoUrl, video.apply {
                                thumbnail.let {
                                    if (it == null || it == url || !File(it).exists()) {
                                        segments.getOrNull(
                                            max(0, (oldPlaylist.segments.size / 2) - 1)
                                        )?.uri?.let { trackUri ->
                                            thumbnail = trackUri
                                        }
                                    }
                                }
                                url = newPlaylistFileUri.toString()
                                chatUrl = newChatFileUri?.toString()
                            })
                            if (playlists?.isNotEmpty() == true) {
                                oldPlaylistFile.delete()
                            } else {
                                oldVideoDirectory.deleteRecursively()
                            }
                            oldChatFile?.delete()
                        }
                    }
                } else {
                    val oldFile = File(videoUrl)
                    if (oldFile.exists()) {
                        val documentId = DocumentsContract.getTreeDocumentId(newUri)
                        val newDirectoryUri = DocumentsContract.buildDocumentUriUsingTree(newUri, documentId)
                        val newFileUri = applicationContext.contentResolver.createOrFindDocument(
                            newDirectoryUri,
                            "video/mp4",
                            oldFile.name,
                        ).toString()
                        openOutputStream(newFileUri.toUri(), "wt").use { outputStream ->
                            oldFile.inputStream().use { inputStream ->
                                inputStream.copyTo(outputStream)
                            }
                        }
                        val oldChatFile = video.chatUrl?.let { uri -> File(uri).takeIf { it.exists() } }
                        val newChatFileUri = oldChatFile?.let {
                            applicationContext.contentResolver.createOrFindDocument(newDirectoryUri, "application/json", it.name).toString()
                        }
                        if (newChatFileUri != null) {
                            openOutputStream(newChatFileUri.toUri(), "wt").use { outputStream ->
                                oldChatFile.inputStream().use { inputStream ->
                                    inputStream.copyTo(outputStream)
                                }
                            }
                        }
                        offlineVideosRepository.updateMove(videoUrl, video.apply {
                            thumbnail.let {
                                if (it == null || it == url || !File(it).exists()) {
                                    thumbnail = newFileUri
                                }
                            }
                            url = newFileUri
                            chatUrl = newChatFileUri
                        })
                        oldFile.delete()
                        oldChatFile?.delete()
                    }
                }
            }
        }

    fun moveToAppStorage(path: String, selected: OfflineVideo) =
        viewModelScope.launch(Dispatchers.IO) {
            moveIfCurrent(selected) { video, videoUrl ->
                if (videoUrl.endsWith(".m3u8")) {
                    val oldPlaylistFileName = Uri.decode(videoUrl.substringAfterLast("%2F"))
                    val oldVideoDirectoryUri = videoUrl.substringBeforeLast("%2F")
                    val oldVideoDirectoryName = Uri.decode(oldVideoDirectoryUri.substringAfterLast("%2F").substringAfterLast("%3A"))
                    val newVideoDirectoryUri = path + File.separator + oldVideoDirectoryName
                    File(newVideoDirectoryUri).mkdir()
                    val newPlaylistFileUri = newVideoDirectoryUri + File.separator + oldPlaylistFileName
                    val oldPlaylist = applicationContext.contentResolver.openInputStream(videoUrl.toUri())!!.use {
                        PlaylistUtils.parseMediaPlaylist(it)
                    }
                    val segments = ArrayList<Segment>()
                    oldPlaylist.segments.forEach { segment ->
                        segments.add(segment.copy(uri = newVideoDirectoryUri + File.separator + Uri.decode(segment.uri.substringAfterLast("%2F").substringAfterLast("/"))))
                    }
                    FileOutputStream(newPlaylistFileUri).use {
                        PlaylistUtils.writeMediaPlaylist(oldPlaylist.copy(
                            initSegmentUri = oldPlaylist.initSegmentUri?.let { uri -> newVideoDirectoryUri + File.separator + Uri.decode(uri.substringAfterLast("%2F").substringAfterLast("/")) },
                            segments = segments
                        ), it)
                    }
                    val tracksToDelete = mutableListOf<String>()
                    oldPlaylist.segments.forEach { tracksToDelete.add(it.uri.substringAfterLast("%2F").substringAfterLast("/")) }
                    val playlists = offlineVideosRepository.getPlaylists().mapNotNull { video ->
                        video.url?.takeIf {
                            it.toUri().scheme == ContentResolver.SCHEME_CONTENT
                                    && it.substringBeforeLast("%2F") == oldVideoDirectoryUri
                                    && it != videoUrl
                        }
                    }
                    playlists.forEach { uri ->
                        try {
                            val p = applicationContext.contentResolver.openInputStream(uri.toUri())!!.use {
                                PlaylistUtils.parseMediaPlaylist(it)
                            }
                            p.segments.forEach { tracksToDelete.remove(Uri.decode(it.uri.substringAfterLast("%2F").substringAfterLast("/"))) }
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e

                        }
                    }
                    if (oldPlaylist.initSegmentUri != null) {
                        val oldFileName = oldPlaylist.initSegmentUri.substringAfterLast("%2F").substringAfterLast("/")
                        val oldFileUri = "$oldVideoDirectoryUri%2F$oldFileName"
                        val newFileUri = newVideoDirectoryUri + File.separator + Uri.decode(oldFileName)
                        FileOutputStream(newFileUri).use { outputStream ->
                            applicationContext.contentResolver.openInputStream(oldFileUri.toUri())!!.use { inputStream ->
                                inputStream.copyTo(outputStream)
                            }
                        }
                    }
                    offlineVideosRepository.updateMove(videoUrl, video.apply {
                        maxProgress = tracksToDelete.count()
                    })
                    oldPlaylist.segments.forEach { track ->
                        val oldFileName = track.uri.substringAfterLast("%2F").substringAfterLast("/")
                        val oldFileUri = "$oldVideoDirectoryUri%2F$oldFileName"
                        val newFileUri = newVideoDirectoryUri + File.separator + Uri.decode(oldFileName)
                        FileOutputStream(newFileUri).use { outputStream ->
                            applicationContext.contentResolver.openInputStream(oldFileUri.toUri())!!.use { inputStream ->
                                inputStream.copyTo(outputStream)
                            }
                        }
                        if (tracksToDelete.contains(Uri.decode(oldFileName))) {
                            try {
                                DocumentsContract.deleteDocument(applicationContext.contentResolver, oldFileUri.toUri())
                            } catch (e: Exception) {
                                if (e is CancellationException) throw e

                            }
                        }
                        offlineVideosRepository.updateMove(videoUrl, video.apply {
                            progress += 1
                        })
                    }
                    val oldChatUri = video.chatUrl
                    val oldChatFileName = oldChatUri?.substringAfterLast("%2F")?.substringAfterLast("/")?.substringAfterLast("%3A")?.let { Uri.decode(it) }
                    val newChatFileUri = oldChatFileName?.let { path + File.separator + it }
                    if (oldChatUri != null && newChatFileUri != null) {
                        FileOutputStream(newChatFileUri).use { outputStream ->
                            applicationContext.contentResolver.openInputStream(oldChatUri.toUri())!!.use { inputStream ->
                                inputStream.copyTo(outputStream)
                            }
                        }
                    }
                    offlineVideosRepository.updateMove(videoUrl, video.apply {
                        thumbnail.let {
                            if (it == null || it == url || !File(it).exists()) {
                                thumbnail = newVideoDirectoryUri + File.separator + oldPlaylist.segments.getOrNull(
                                    max(0, (oldPlaylist.segments.size / 2) - 1)
                                )?.uri?.substringAfterLast("%2F")?.substringAfterLast("/")?.let { Uri.decode(it) }
                            }
                        }
                        url = newPlaylistFileUri
                        chatUrl = newChatFileUri
                    })
                    if (playlists.isNotEmpty()) {
                        try {
                            DocumentsContract.deleteDocument(applicationContext.contentResolver, videoUrl.toUri())
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e

                        }
                    } else {
                        try {
                            DocumentsContract.deleteDocument(applicationContext.contentResolver, oldVideoDirectoryUri.toUri())
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e

                        }
                    }
                    if (oldChatUri != null) {
                        try {
                            DocumentsContract.deleteDocument(applicationContext.contentResolver, oldChatUri.toUri())
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e

                        }
                    }
                } else {
                    val oldFileName = Uri.decode(videoUrl.substringAfterLast("%2F").substringAfterLast("/").substringAfterLast("%3A"))
                    val newFileUri = path + File.separator + oldFileName
                    FileOutputStream(newFileUri).use { outputStream ->
                        applicationContext.contentResolver.openInputStream(videoUrl.toUri())!!.use { inputStream ->
                            inputStream.copyTo(outputStream)
                        }
                    }
                    val oldChatUri = video.chatUrl
                    val oldChatFileName = oldChatUri?.substringAfterLast("%2F")?.substringAfterLast("/")?.substringAfterLast("%3A")?.let { Uri.decode(it) }
                    val newChatFileUri = oldChatFileName?.let { path + File.separator + it }
                    if (oldChatUri != null && newChatFileUri != null) {
                        FileOutputStream(newChatFileUri).use { outputStream ->
                            applicationContext.contentResolver.openInputStream(oldChatUri.toUri())!!.use { inputStream ->
                                inputStream.copyTo(outputStream)
                            }
                        }
                    }
                    offlineVideosRepository.updateMove(videoUrl, video.apply {
                        thumbnail.let {
                            if (it == null || it == url || !File(it).exists()) {
                                thumbnail = newFileUri
                            }
                        }
                        url = newFileUri
                        chatUrl = newChatFileUri
                    })
                    try {
                        DocumentsContract.deleteDocument(applicationContext.contentResolver, videoUrl.toUri())
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e

                    }
                    if (oldChatUri != null) {
                        try {
                            DocumentsContract.deleteDocument(applicationContext.contentResolver, oldChatUri.toUri())
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e

                        }
                    }
                }
            }
        }

    fun updateChatUrl(newUri: Uri, selected: OfflineVideo) =
        viewModelScope.launch(Dispatchers.IO) {
            if (!videosInUse.add(selected.id)) return@launch
            try {
                var id: String? = null
                var title: String? = null
                var uploadDate: Long? = null
                var channelId: String? = null
                var channelLogin: String? = null
                var channelName: String? = null
                var gameId: String? = null
                var gameSlug: String? = null
                var gameName: String? = null
                try {
                    applicationContext.contentResolver.openInputStream(newUri)?.bufferedReader()?.use { fileReader ->
                        JsonReader(fileReader).use { reader ->
                            reader.beginObject()
                            while (reader.hasNext()) {
                                when (reader.nextName()) {
                                    "video" -> {
                                        reader.beginObject()
                                        while (reader.hasNext()) {
                                            when (reader.nextName()) {
                                                "id" -> id = reader.nextString()
                                                "title" -> title = reader.nextString()
                                                "uploadDate" -> uploadDate = reader.nextLong()
                                                "channelId" -> channelId = reader.nextString()
                                                "channelLogin" -> channelLogin = reader.nextString()
                                                "channelName" -> channelName = reader.nextString()
                                                "gameId" -> gameId = reader.nextString()
                                                "gameSlug" -> gameSlug = reader.nextString()
                                                "gameName" -> gameName = reader.nextString()
                                                else -> reader.skipValue()
                                            }
                                        }
                                        reader.endObject()
                                    }
                                    else -> reader.skipValue()
                                }
                            }
                            reader.endObject()
                        }
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e

                }
                val current = offlineVideosRepository.getById(selected.id) ?: return@launch
                offlineVideosRepository.attachChat(current.apply {
                    if (!title.isNullOrBlank()) this.name = title
                    if (!channelId.isNullOrBlank()) this.channelId = channelId
                    if (!channelLogin.isNullOrBlank()) this.channelLogin = channelLogin
                    if (!channelName.isNullOrBlank()) this.channelName = channelName
                    if (!gameId.isNullOrBlank()) this.gameId = gameId
                    if (!gameSlug.isNullOrBlank()) this.gameSlug = gameSlug
                    if (!gameName.isNullOrBlank()) this.gameName = gameName
                    if (uploadDate != null) this.uploadDate = uploadDate
                    if (!id.isNullOrBlank()) this.videoId = id
                    chatUrl = newUri.toString()
                })
            } finally {
                videosInUse.remove(selected.id)
            }
        }

    fun deleteSelected(ids: Set<String>, keepFiles: Boolean) {
        if (bulkDeleteJob?.isActive == true) return
        bulkDeleteJob = viewModelScope.launch {
            var failed = false
            try {
                for (id in ids) {
                    val videoId = id.toIntOrNull() ?: continue
                    if (!deleteById(videoId, keepFiles, reportFailure = false, eligibleOnly = true).await()) failed = true
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                failed = true
            }
            if (failed) _deleteFailed.value = true
        }
    }

    fun delete(video: OfflineVideo, keepFiles: Boolean, reportFailure: Boolean = true) =
        deleteById(video.id, keepFiles, reportFailure, eligibleOnly = false)

    private fun deleteById(id: Int, keepFiles: Boolean, reportFailure: Boolean, eligibleOnly: Boolean) = viewModelScope.async {
        offlineVideosRepository.deletionMutex.withLock {
            val video = try {
                offlineVideosRepository.getById(id) ?: return@withLock true
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                if (reportFailure) _deleteFailed.value = true
                return@withLock false
            }
            if (eligibleOnly && !canSelectForDeletion(video)) return@withLock false
            if (!videosInUse.add(video.id)) {
                if (reportFailure) _deleteFailed.value = true
                return@withLock false
            }
            val previousStatus = video.status
            val previousProgress = video.progress
            val previousMaximum = video.maxProgress
            try {
                withContext(Dispatchers.IO) {
                    offlineVideosRepository.update(video.apply {
                        progress = 0
                        maxProgress = 100
                        status = OfflineVideo.STATUS_DELETING
                    })
                    if (!keepFiles) deleteMediaFiles(video)
                    // A joined delete includes the database removal before another playlist is processed.
                    offlineVideosRepository.delete(video)
                }
                true
            } catch (error: Exception) {
                withContext(NonCancellable + Dispatchers.IO) {
                    try {
                        offlineVideosRepository.update(video.apply {
                            status = previousStatus
                            progress = previousProgress
                            maxProgress = previousMaximum
                        })
                    } catch (_: Exception) { /* The original database row still represents the item. */ }
                }
                if (error is CancellationException) throw error
                if (reportFailure) _deleteFailed.value = true
                false
            } finally {
                videosInUse.remove(video.id)
            }
        }
    }

    private suspend fun deleteMediaFiles(video: OfflineVideo) {
        val references = offlineVideosRepository.getMediaPaths(excluding = video.id)
        video.url?.let { deleteUnsharedMedia(it, references, progress = video) }
        video.chatUrl?.let { deleteUnsharedMedia(it, references, chat = true) }
    }

    private suspend fun deleteUnsharedMedia(
        url: String,
        references: List<String>,
        progress: OfflineVideo? = null,
        converted: MediaPlaylist? = null,
        chat: Boolean = false,
    ) {
        val uri = url.toUri()
        if (uri.scheme == ContentResolver.SCHEME_CONTENT) {
            val retained = references.mapNotNullTo(hashSetOf()) { path ->
                val other = path.toUri()
                if (other.scheme == ContentResolver.SCHEME_CONTENT && other.authority == uri.authority) {
                    documentKey(other)
                } else null
            }
            if (documentKey(uri) in retained) return
            if (chat) deleteDocument(uri) else deleteDocumentMedia(url, progress, converted, retained)
        } else {
            val file = localFile(url)
            val retained = references.mapNotNullTo(hashSetOf()) { path ->
                when (path.toUri().scheme) {
                    null, ContentResolver.SCHEME_FILE -> localFile(path)
                    else -> null
                }
            }
            if (file in retained) return
            if (chat) deleteFile(file) else deleteFileMedia(file, progress, converted, retained)
        }
    }

    // Tree grants control access. Overlapping grants can name the very same document.
    private data class DocumentKey(val authority: String, val id: String)

    private fun documentKey(uri: Uri): DocumentKey {
        val authority = uri.authority ?: throw IOException("Missing document provider")
        val id = DocumentsContract.getDocumentId(uri)
        if (id.isNullOrEmpty()) throw IOException("Missing document ID")
        return DocumentKey(authority, id)
    }

    // A playlist removed from Saved with Keep files still owns its segments. Only trust a
    // path-like document ID if the provider confirms the source in a complete child listing.
    private fun playlistFolder(source: Uri): Map<DocumentKey, String> {
        val key = documentKey(source)
        val parent = key.id.substringBeforeLast('/', "")
        if (parent.isEmpty()) throw IOException("Unknown playlist folder")
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(source, parent)
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
        val files = mutableMapOf<DocumentKey, String>()
        val listing = applicationContext.contentResolver.query(children, columns, null, null, null)
            ?: throw IOException("Missing playlist folder")
        listing.use { cursor ->
            if (cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING) || cursor.extras.containsKey(DocumentsContract.EXTRA_ERROR)) {
                throw IOException("Incomplete playlist folder")
            }
            val id = cursor.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)
            val name = cursor.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME)
            val type = cursor.getColumnIndexOrThrow(Document.COLUMN_MIME_TYPE)
            while (cursor.moveToNext()) {
                if (cursor.getString(type) == Document.MIME_TYPE_DIR) continue
                files[DocumentKey(key.authority, cursor.getString(id))] = cursor.getString(name)
            }
        }
        if (key !in files) throw IOException("Playlist missing from folder")
        return files
    }

    private fun readDocumentPlaylist(uri: Uri): MediaPlaylist? {
        val input = try {
            applicationContext.contentResolver.openInputStream(uri)
        } catch (_: FileNotFoundException) {
            return null
        } ?: throw IOException("Unable to open download playlist")
        return input.use(PlaylistUtils::parseMediaPlaylist)
    }

    private suspend fun deleteDocumentMedia(
        url: String,
        progress: OfflineVideo?,
        converted: MediaPlaylist?,
        retained: Set<DocumentKey>,
    ) {
        val uri = url.toUri()
        if (url.endsWith(".m3u8", true)) {
            val playlist = readDocumentPlaylist(uri) ?: run {
                if (converted != null || isDocumentMissing(uri)) return
                throw IOException("Unable to inspect download playlist")
            }
            if (converted != null && playlist != converted) return
            val tracks = playlist.segments.mapTo(linkedSetOf()) { it.uri }
            playlist.initSegmentUri?.let(tracks::add)
            val siblings = offlineVideosRepository.getPlaylists().mapNotNullTo(mutableSetOf()) {
                it.url?.takeIf { other -> other != url && other.toUri().scheme == ContentResolver.SCHEME_CONTENT }
            }
            val files = playlistFolder(uri)
            val owned = retained.toMutableSet()
            val relativeNames = mutableSetOf<String>()
            val source = documentKey(uri)
            files.forEach { (child, name) ->
                if (child != source && name.endsWith(".m3u8", true)) {
                    siblings.add(DocumentsContract.buildDocumentUriUsingTree(uri, child.id).toString())
                }
            }
            for (other in siblings) {
                val sibling = other.toUri()
                val shared = readDocumentPlaylist(sibling)
                if (shared == null) {
                    // A stale row must not block other deletes. Never assume an unreadable
                    // playlist has no shared tracks, or relax conversion's ownership checks.
                    if (converted == null && isDocumentMissing(sibling)) continue
                    throw IOException("Unable to inspect shared download playlist")
                }
                if (shared.segments.isEmpty()) throw IOException("Unable to verify shared playlist tracks")
                val inFolder = documentKey(other.toUri()) in files
                val used = shared.segments.asSequence().map { it.uri } + listOfNotNull(shared.initSegmentUri)
                for (path in used) {
                    val track = path.toUri()
                    when {
                        track.scheme == ContentResolver.SCHEME_CONTENT -> {
                            val key = documentKey(track)
                            if (key in files) owned.add(key)
                        }
                        track.scheme == null && inFolder -> relativeNames.add(
                            track.lastPathSegment ?: throw IOException("Missing shared track name"),
                        )
                        else -> throw IOException("Unable to resolve shared track")
                    }
                }
            }
            if (source in owned || files[source] in relativeNames) return
            tracks.removeAll {
                val track = it.toUri()
                if (track.scheme != ContentResolver.SCHEME_CONTENT) return@removeAll true
                val key = documentKey(track)
                key == source || key in owned || key !in files || files[key] in relativeNames
            }
            deleteTracks(progress, tracks) { deleteDocument(it.toUri()) }
        }
        deleteDocument(uri)
    }

    private suspend fun deleteFileMedia(
        file: File,
        progress: OfflineVideo?,
        converted: MediaPlaylist?,
        retained: Set<File>,
    ) {
        if (file.extension.equals("m3u8", true)) {
            if (Files.notExists(file.toPath())) return
            val directory = file.parentFile ?: throw IOException("Missing playlist directory")
            val playlist = file.inputStream().use(PlaylistUtils::parseMediaPlaylist)
            if (converted != null && playlist != converted) return
            val tracks = playlist.segments.mapTo(linkedSetOf()) { localFile(it.uri, directory) }
            playlist.initSegmentUri?.let { tracks.add(localFile(it, directory)) }
            val siblings = directory.listFiles { other -> other.extension.equals("m3u8", true) && other != file }
                ?.toMutableSet() ?: throw IOException("Unable to inspect shared download directory")
            // A saved playlist in a different folder can reference tracks here by absolute or relative path.
            retained.filterTo(siblings) { it.extension.equals("m3u8", true) }
            for (other in siblings) {
                if (converted == null && Files.notExists(other.toPath())) continue
                val shared = other.inputStream().use(PlaylistUtils::parseMediaPlaylist)
                if (shared.segments.isEmpty()) throw IOException("Unable to verify shared playlist tracks")
                val parent = other.parentFile ?: throw IOException("Missing playlist directory")
                tracks.removeAll(shared.segments.map { localFile(it.uri, parent) }.toSet())
                shared.initSegmentUri?.let { tracks.remove(localFile(it, parent)) }
            }
            tracks.removeAll { it.parentFile != directory || it == file || it in retained }
            deleteTracks(progress, tracks, ::deleteFile)
            deleteFile(file)
            // Only remove an empty directory, never unrelated files beside an imported playlist.
            if (directory.listFiles()?.isEmpty() == true) deleteFile(directory)
        } else deleteFile(file)
    }

    private suspend fun <T> deleteTracks(video: OfflineVideo?, tracks: Collection<T>, delete: (T) -> Unit) {
        val jobContext = currentCoroutineContext()
        if (video != null) {
            offlineVideosRepository.update(video.apply { progress = 0; maxProgress = tracks.size.coerceAtLeast(1) })
        }
        var lastWrite = SystemClock.elapsedRealtime()
        for (track in tracks) {
            jobContext.ensureActive()
            delete(track)
            if (video == null) continue
            video.progress += 1
            val now = SystemClock.elapsedRealtime()
            if (video.progress == tracks.size || now - lastWrite >= 250L) {
                offlineVideosRepository.update(video)
                lastWrite = now
            }
        }
    }

    private fun localFile(value: String, directory: File? = null): File {
        val uri = value.toUri()
        val file = when (uri.scheme) {
            null -> File(value)
            ContentResolver.SCHEME_FILE -> File(uri.path ?: throw IOException("Missing download path"))
            else -> throw IOException("Unsupported local download path")
        }
        return (if (file.isAbsolute || directory == null) file else File(directory, value)).canonicalFile
    }

    private val segmentStore by lazy { VodSegmentStore(File(applicationContext.noBackupFilesDir, "vod-segments")) }

    private fun deleteFile(file: File) {
        Files.deleteIfExists(file.toPath())
        segmentStore.forget(file.path)
    }

    // Some providers report a generic delete failure for an already removed document.
    // A null, loading or failed cursor does not establish that the document is gone.
    private fun isDocumentMissing(uri: Uri): Boolean {
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID)
        return applicationContext.contentResolver.query(uri, columns, null, null, null)?.use { cursor ->
            !cursor.moveToFirst() && !cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING) &&
                !cursor.extras.containsKey(DocumentsContract.EXTRA_ERROR)
        } == true
    }

    private fun deleteDocument(uri: Uri) {
        removeDocument(uri)
        if (DocumentsContract.isDocumentUri(applicationContext, uri)) segmentStore.forget(documentIdentity(uri))
    }

    private fun removeDocument(uri: Uri) {
        try {
            if (DocumentsContract.deleteDocument(applicationContext.contentResolver, uri)) return
        } catch (_: FileNotFoundException) {
            return
        } catch (error: IllegalStateException) {
            if (!isDocumentMissing(uri)) throw error
            return
        }
        if (!isDocumentMissing(uri)) throw IOException("Unable to delete download document")
    }

    companion object {
        fun canSelectForDeletion(video: OfflineVideo): Boolean =
            video.status == OfflineVideo.STATUS_DOWNLOADED || video.hasDownloadFailure()

        val DownloadsViewModelFactory = viewModelFactory {
            initializer {
                val application = (this[APPLICATION_KEY] as XtraApp)
                val xtraModule = application.xtraModule
                DownloadsViewModel(application.applicationContext, xtraModule.offlineVideosRepository)
            }
        }
    }
}
