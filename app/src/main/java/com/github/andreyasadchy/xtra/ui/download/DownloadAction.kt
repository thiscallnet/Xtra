package com.github.andreyasadchy.xtra.ui.download

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent

// Android ignores extras when matching pending intents. The service and action
// distinguish operations, and the request code distinguishes concurrent files.
internal fun Context.downloadAction(service: Class<out Service>, videoId: Int, action: String): PendingIntent =
    PendingIntent.getService(
        this,
        videoId,
        Intent(this, service).setAction(action).putExtra(VideoDownloadService.KEY_VIDEO_ID, videoId),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
