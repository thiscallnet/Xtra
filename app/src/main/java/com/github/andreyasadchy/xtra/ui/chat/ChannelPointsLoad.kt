package com.github.andreyasadchy.xtra.ui.chat

import android.widget.ImageView
import coil3.asDrawable
import coil3.imageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.github.andreyasadchy.xtra.model.ui.ChannelPoints
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal fun mergePointsSnapshot(current: ChannelPoints?, catalog: ChannelPoints?, balance: Int): ChannelPoints {
    val points = catalog ?: current ?: return ChannelPoints(balance)
    return if (points.balance == balance) points else points.copy(balance = balance)
}

internal suspend inline fun retryPointsLoad(load: () -> Boolean) {
    if (load()) return
    delay(1_000)
    if (load()) return
    delay(4_000)
    load()
}

internal fun CoroutineScope.loadPointsIcon(icon: ImageView, url: String?, onLoaded: () -> Unit): Job? {
    if (url.isNullOrBlank()) return null
    return launch {
        val request = ImageRequest.Builder(icon.context)
            .data(url)
            .size(icon.layoutParams.width, icon.layoutParams.height)
            .diskCachePolicy(CachePolicy.ENABLED)
            .build()
        retryPointsLoad {
            val result = icon.context.imageLoader.execute(request)
            ensureActive()
            if (result !is SuccessResult) return@retryPointsLoad false
            icon.setImageDrawable(result.image.asDrawable(icon.resources))
            onLoaded()
            true
        }
    }
}
