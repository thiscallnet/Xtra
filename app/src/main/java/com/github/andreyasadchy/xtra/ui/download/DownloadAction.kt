package com.github.andreyasadchy.xtra.ui.download

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.github.andreyasadchy.xtra.model.ui.OfflineVideo
import com.github.andreyasadchy.xtra.ui.main.MainActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first

// Android ignores extras when matching pending intents. The service and action
// distinguish operations, and the request code distinguishes concurrent files.
internal fun Context.downloadAction(service: Class<out Service>, videoId: Int, action: String): PendingIntent =
    PendingIntent.getService(
        this,
        videoId,
        Intent(this, service).setAction(action).putExtra(VideoDownloadService.KEY_VIDEO_ID, videoId),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

internal fun Context.openDownloadIntent(videoId: Int): Intent =
    Intent(this, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_CLEAR_TOP
        action = MainActivity.INTENT_OPEN_DOWNLOADED_VIDEO
        putExtra(VideoDownloadService.KEY_VIDEO_ID, videoId)
    }

internal suspend fun Intent.resolveDownload(load: suspend (Int) -> OfflineVideo?): OfflineVideo? {
    if (hasExtra(VideoDownloadService.KEY_VIDEO_ID)) {
        val id = getIntExtra(VideoDownloadService.KEY_VIDEO_ID, 0)
        if (id == 0) return null
        return load(id)?.takeIf { it.status == OfflineVideo.STATUS_DOWNLOADED && !it.url.isNullOrBlank() }
    }
    // Notifications posted before the update carry only a snapshot with no row ID.
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        getParcelableExtra(MainActivity.KEY_VIDEO, OfflineVideo::class.java)
    } else {
        @Suppress("DEPRECATION")
        getParcelableExtra(MainActivity.KEY_VIDEO)
    }
}

// Owned by MainViewModel. Cancelling an activity collector leaves the request for its replacement.
internal class PendingDownloadLaunch {
    private val pending = MutableStateFlow<Intent?>(null)
    val hasRequest get() = pending.value != null

    fun request(intent: Intent) {
        pending.value = Intent(intent)
    }

    fun supersede() {
        pending.value = null
    }

    suspend fun awaitResolution() {
        pending.first { it == null }
    }

    suspend fun collect(load: suspend (Int) -> OfflineVideo?, open: (OfflineVideo) -> Unit) {
        pending.collectLatest { request ->
            if (request == null) return@collectLatest
            val video = try {
                request.resolveDownload(load)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w("PendingDownloadLaunch", "Unable to load completed download", error)
                null
            }
            currentCoroutineContext().ensureActive()
            if (pending.value !== request) return@collectLatest
            if (video != null) open(video)
            pending.compareAndSet(request, null)
        }
    }
}
