package com.github.andreyasadchy.xtra.ui.player

import com.github.andreyasadchy.xtra.model.VideoQuality
import com.github.andreyasadchy.xtra.repository.VodPlaybackSource
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

// Main-thread only. Initial loads can survive view recreation. A refresh belongs
// to one failed controller/item and must still match when the observer resumes.
internal class VodPlaylistRequests {
    class Request(val position: Long?, val refresh: Boolean)
    class Response(val request: Request, val result: Result<VodPlaybackSource>)

    val result = MutableStateFlow<Response?>(null)
    private var current: Request? = null
    private var stillFailed: (() -> Boolean)? = null
    var usingPreview = false
        private set

    // Only initial playback can use the storyboard. A guarded retry must go
    // straight to the regular master, even if its previous request failed.
    fun previewQualities(
        request: Request,
        source: VodPlaybackSource,
        preview: String?,
        type: String?,
    ): List<VideoQuality> {
        if (request !== current || request.refresh || !source.previewAllowed) return emptyList()
        return storyboardQualities(preview, type)
    }

    private fun storyboardQualities(preview: String?, type: String?): List<VideoQuality> {
        val url = preview?.toHttpUrlOrNull() ?: return emptyList()
        if (!url.isHttps || url.pathSegments.getOrNull(url.pathSize - 2) != "storyboards" ||
            url.pathSegments.last().isBlank()
        ) return emptyList()
        if (type.equals("highlight", true) && url.pathSegments.last().substringBefore('-').toLongOrNull() == null) {
            return emptyList()
        }
        val clean = url.newBuilder().query(null).fragment(null).build().toString()
        return TwitchApiHelper.getVideoUrlsFromPreview(clean, type, TwitchApiHelper.previewQualityList)
            .map { (name, url) -> VideoQuality(name, url = url) }
    }

    // The inferred catalog has no adaptive master. Never substitute its first
    // row for Auto or for a rendition we can't represent.
    fun selectPreview(
        qualities: List<VideoQuality>,
        preferred: String,
        restored: String?,
    ): VideoQuality? {
        val name = restored ?: preferred
        val resolution = name.removeSuffix("p").toIntOrNull()
        val rendition = when {
            name.equals("chunked", ignoreCase = true) -> PlaybackContract.SOURCE_QUALITY
            resolution != null -> "${resolution}p30"
            else -> name
        }
        val selected = qualities.firstOrNull { it.name.equals(rendition, ignoreCase = true) }
        if (selected != null) usingPreview = true
        return selected
    }

    // A replacement UI has no request history. Only adopt a direct rendition
    // belonging to this VOD, never a saved selection from another source.
    fun attachPreview(
        preview: String?,
        type: String?,
        source: String,
        saved: List<VideoQuality>?,
    ): VideoQuality? {
        if (current != null) return null
        val inferred = storyboardQualities(preview, type)
        val direct = inferred.firstOrNull { it.url == source }
        val selected = direct ?: saved.orEmpty().firstOrNull {
            it.name != PlaybackContract.AUTO_QUALITY && !it.url.isNullOrBlank() && it.url == source
        } ?: return null
        begin(null, null)
        usingPreview = true
        return selected
    }

    fun pickerRequest(): Request? = current?.takeIf { usingPreview && !it.refresh }

    private val recoveryQuality = SourceSwitchQualityState()

    fun masterStarted(selected: VideoQuality?): VideoQuality? {
        recoveryQuality.capture(selected)
        usingPreview = false
        return recoveryQuality.peek()?.toQuality()
    }

    val recoveringQuality get() = recoveryQuality.peek() != null

    fun consumeRecoveryQuality(catalog: List<VideoQuality>): VideoQuality? {
        val identity = recoveryQuality.consume() ?: return null
        return resolvePlaybackQuality(catalog, identity.toQuality()) ?: catalog.firstOrNull {
            identity.name == resolveTwitchDirectRendition(it.name, it.frameRate ?: 30f)
        }
    }

    fun begin(position: Long?, guard: (() -> Boolean)?): Request {
        if (guard == null) recoveryQuality.clear()
        result.value = null
        stillFailed = guard
        return Request(position, guard != null).also { current = it }
    }

    suspend fun load(request: Request, fetch: suspend () -> VodPlaybackSource) {
        val response = try {
            Result.success(fetch())
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Result.failure(e)
        }
        if (request === current) result.value = Response(request, response)
    }

    fun accepts(request: Request) = current === request && stillFailed?.invoke() != false

    fun retryGuard(request: Request) = stillFailed.takeIf { request === current }

    fun detach() {
        if (current?.refresh == true) {
            current = null
            stillFailed = null
            result.value = null
        }
    }
}
