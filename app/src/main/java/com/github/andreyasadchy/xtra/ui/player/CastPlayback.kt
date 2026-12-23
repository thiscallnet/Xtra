package com.github.andreyasadchy.xtra.ui.player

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
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaQueueItem

internal fun loadCastItem(player: Player, item: MediaItem, positionMs: Long, autoplay: Boolean) {
    // RemoteCastPlayer snapshots playWhenReady into LOAD. PLAY before the first status can be lost.
    player.playWhenReady = autoplay
    player.setMediaItem(item, positionMs)
}

internal fun transferCastPlayback(source: Player, target: Player, metadata: () -> MediaMetadata?) {
    val transferring = object : ForwardingPlayer(source) {
        override fun getCurrentPosition(): Long {
            // A phone position is relative to a different sliding window than the TV's.
            val live = source.currentMediaItem?.liveConfiguration
            return if (target.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE &&
                live != null && live != MediaItem.LiveConfiguration.UNSET
            ) C.TIME_UNSET else super.getCurrentPosition()
        }

        override fun getMediaItemAt(index: Int): MediaItem {
            val item = super.getMediaItemAt(index)
            if (index != source.currentMediaItemIndex) return item
            val replacement = metadata() ?: return item
            return item.buildUpon().setMediaMetadata(replacement).build()
        }
    }
    CastPlayer.TransferCallback.DEFAULT.transferState(transferring, target)
}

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
