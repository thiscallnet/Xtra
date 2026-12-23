package com.github.andreyasadchy.xtra.ui.player

import androidx.annotation.OptIn
import androidx.media3.cast.CastPlayer
import androidx.media3.cast.DefaultMediaItemConverter
import androidx.media3.cast.MediaItemConverter
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaQueueItem

internal fun loadCastItem(
    player: Player,
    item: MediaItem,
    positionMs: Long,
    autoplay: Boolean,
    sendLive: (MediaLoadRequestData) -> Boolean,
) {
    if (positionMs == C.TIME_UNSET && sendLiveAtEdge(item, autoplay, sendLive)) return
    // RemoteCastPlayer snapshots playWhenReady into LOAD. PLAY before the first status can be lost.
    player.playWhenReady = autoplay
    player.setMediaItem(item, positionMs)
}

// RemoteCastPlayer 1.11.1 turns TIME_UNSET into zero in both queue and LOAD.
// A single live LOAD without either timestamp lets the receiver choose its own live edge.
private fun sendLiveAtEdge(
    item: MediaItem,
    autoplay: Boolean,
    send: (MediaLoadRequestData) -> Boolean,
): Boolean {
    if (item.liveConfiguration == MediaItem.LiveConfiguration.UNSET || item.localConfiguration == null) return false
    val info = requireNotNull(TwitchCastMediaItemConverter().toMediaQueueItem(item).media)
    return send(MediaLoadRequestData.Builder().setMediaInfo(info).setAutoplay(autoplay).build())
}

@OptIn(UnstableApi::class)
internal fun transferCastPlayback(
    source: Player,
    target: Player,
    sendLive: (MediaLoadRequestData) -> Boolean,
    metadata: () -> MediaMetadata?,
) {
    val transferring = object : ForwardingPlayer(source) {
        override fun getMediaItemAt(index: Int): MediaItem {
            val item = super.getMediaItemAt(index)
            if (index != source.currentMediaItemIndex) return item
            val replacement = metadata() ?: return item
            return item.buildUpon().setMediaMetadata(replacement).build()
        }
    }
    val destination = if (target.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE) {
        object : ForwardingPlayer(target) {
            override fun setMediaItems(mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long) {
                val item = mediaItems.singleOrNull()
                if (item != null && sendLiveAtEdge(item, source.playWhenReady, sendLive)) return
                super.setMediaItems(mediaItems, startIndex, startPositionMs)
            }
        }
    } else target
    CastPlayer.TransferCallback.DEFAULT.transferState(transferring, destination)
}

@OptIn(UnstableApi::class)
internal class TwitchCastMediaItemConverter : MediaItemConverter {
    private val delegate = DefaultMediaItemConverter()

    override fun toMediaItem(item: MediaQueueItem): MediaItem = delegate.toMediaItem(item)

    override fun toMediaQueueItem(item: MediaItem): MediaQueueItem {
        val queueItem = delegate.toMediaQueueItem(item)
        val local = item.localConfiguration ?: return queueItem
        val uri = local.uri
        if (local.mimeType != MimeTypes.APPLICATION_M3U8 || uri.host != "usher.ttvnw.net" ||
            local.drmConfiguration != null
        ) return queueItem

        // The phone's AV1/HEVC support says nothing about the receiver. Only narrow an
        // existing codec offer. Keep the token, signature and other query bytes untouched.
        val codecs = uri.getQueryParameter("supported_codecs") ?: return queueItem
        if (codecs == "h264" || "h264" !in codecs.split(',')) return queueItem
        val query = uri.encodedQuery ?: return queueItem
        val castQuery = query.split('&').joinToString("&") {
            if (it.startsWith("supported_codecs=")) "supported_codecs=h264" else it
        }
        val original = requireNotNull(queueItem.media)
        // Keep Media3's original URI in customData for the transfer back to local playback.
        val media = MediaInfo.Builder(original.contentId)
            .setContentUrl(uri.buildUpon().encodedQuery(castQuery).build().toString())
            .setContentType(original.contentType)
            .setStreamType(original.streamType)
            .setMetadata(original.metadata)
            .setCustomData(original.customData)
            .build()
        return MediaQueueItem.Builder(media).build()
    }
}
