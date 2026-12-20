package com.github.andreyasadchy.xtra.ui.chat

import android.widget.ImageView
import coil3.Image
import coil3.asDrawable
import coil3.imageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.github.andreyasadchy.xtra.model.ui.ChannelPoints
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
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

private suspend fun <T : Any> loadPointsIconWithRetry(load: suspend () -> T?): T? {
    retryPointsLoad {
        load()?.let { return it }
        false
    }
    return null
}

private fun ImageView.pointsIconRequest(url: String): suspend () -> Image? {
    val request = ImageRequest.Builder(context)
        .data(url)
        .size(layoutParams.width, layoutParams.height)
        .diskCachePolicy(CachePolicy.ENABLED)
        .build()
    return { (context.imageLoader.execute(request) as? SuccessResult)?.image }
}

internal fun CoroutineScope.loadPointsIcon(icon: ImageView, url: String?, onLoaded: () -> Unit): Job? {
    if (url.isNullOrBlank()) return null
    return launch {
        val image = loadPointsIconWithRetry(icon.pointsIconRequest(url)) ?: return@launch
        ensureActive()
        icon.setImageDrawable(image.asDrawable(icon.resources))
        onLoaded()
    }
}

// Rebuilding the reward cards replaces the bindings without restarting the dialog's request.
internal class SharedPointsIcon<T : Any>(private val scope: CoroutineScope, load: suspend () -> T?) {
    private val result = scope.async { loadPointsIconWithRetry(load) }

    fun bind(display: (T) -> Unit): Job = scope.launch {
        result.await()?.let(display)
    }

    fun cancel() = result.cancel()
}

internal fun CoroutineScope.sharedPointsIcon(icon: ImageView, url: String?): SharedPointsIcon<Image>? =
    if (url.isNullOrBlank()) null else SharedPointsIcon(this, icon.pointsIconRequest(url))
