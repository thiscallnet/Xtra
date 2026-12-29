package com.github.andreyasadchy.xtra.ui.download

import android.annotation.SuppressLint
import android.util.Base64
import com.github.andreyasadchy.xtra.XtraModule
import com.github.andreyasadchy.xtra.model.chat.CheerEmote
import com.github.andreyasadchy.xtra.model.chat.Emote
import com.github.andreyasadchy.xtra.model.chat.TwitchBadge
import com.github.andreyasadchy.xtra.model.chat.TwitchEmote
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.NetworkUtils
import com.github.andreyasadchy.xtra.util.NetworkUtils.executeAsync
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.OutputStream

internal fun OutputStream.writeChatText(text: String): Int {
    val bytes = text.toByteArray()
    write(bytes)
    return bytes.size
}

private class ChatAsset(
    val group: String,
    val url: String,
    val metadata: JsonObjectBuilder.() -> Unit,
)

internal suspend fun appendChatAssets(
    twitchEmotes: List<TwitchEmote>,
    twitchBadges: List<TwitchBadge>,
    cheerEmotes: List<CheerEmote>,
    emotes: List<Emote>,
    quality: String,
    fetch: suspend (String) -> ByteArray,
    open: () -> OutputStream,
): Long {
    if (twitchEmotes.isEmpty() && twitchBadges.isEmpty() && cheerEmotes.isEmpty() && emotes.isEmpty()) return 0L
    fun url(one: String?, two: String?, three: String?, four: String?) = requireNotNull(when (quality) {
        "4" -> four ?: three ?: two ?: one
        "3" -> three ?: two ?: one
        "2" -> two ?: one
        else -> one
    })

    val assets = buildList {
        for (item in twitchEmotes) add(ChatAsset("twitchEmotes", url(item.url1x, item.url2x, item.url3x, item.url4x)) {
            put("id", item.id)
        })
        for (item in twitchBadges) add(ChatAsset("twitchBadges", url(item.url1x, item.url2x, item.url3x, item.url4x)) {
            put("setId", item.setId)
            put("version", item.version)
        })
        for (item in cheerEmotes) add(ChatAsset("cheerEmotes", url(item.url1x, item.url2x, item.url3x, item.url4x)) {
            put("name", item.name)
            put("minBits", item.minBits)
            item.color?.let { put("color", it) }
        })
        for (item in emotes) add(ChatAsset("emotes", url(item.url1x, item.url2x, item.url3x, item.url4x)) {
            put("name", item.name)
            put("isZeroWidth", item.isOverlayEmote)
        })
    }

    var written = 0L
    DownloadIo.forEachParallelOrdered(
        items = assets.withIndex(),
        concurrency = 10,
        fetch = { fetch(it.value.url) },
        consume = { (index, asset), response ->
            val json = buildJsonObject {
                put("data", Base64.encodeToString(response, Base64.NO_WRAP or Base64.NO_PADDING))
                asset.metadata(this)
            }
            // Keep each append closed before the next asset, including for document providers.
            open().buffered().use { output ->
                written += output.writeChatText(if (assets.getOrNull(index - 1)?.group == asset.group) "," else ",\"${asset.group}\":[")
                written += output.writeChatText(json.toString())
                if (assets.getOrNull(index + 1)?.group != asset.group) written += output.writeChatText("]")
            }
        },
    )
    return written
}

internal suspend fun XtraModule.fetchChatAsset(
    url: String,
    networkLibrary: String?,
    client: Lazy<OkHttpClient>,
    timeoutMs: Long,
): ByteArray = when {
    networkLibrary == C.HTTP_ENGINE && httpEngine.value != null -> @SuppressLint("NewApi") {
        val response = suspendCancellableCoroutine { continuation ->
            val timeout = NetworkUtils.HttpEngineTimeout(timeoutMs)
            val request = httpEngine.value!!.newUrlRequestBuilder(
                url,
                httpExecutor.value,
                NetworkUtils.ByteArrayUrlCallback(continuation, timeout)
            ).build()
            timeout.start(request, continuation)
            request.start()
            continuation.invokeOnCancellation {
                request.cancel()
                timeout.stop()
            }
        }
        response.body
    }
    else -> {
        client.value.newCall(Request.Builder().url(url).build()).executeAsync().use { response ->
            response.body.source().readByteArray()
        }
    }
}
