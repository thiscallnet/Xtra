package com.github.andreyasadchy.xtra.ui.player

import androidx.media3.cast.DefaultMediaItemConverter
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import org.junit.Assert.assertEquals
import org.junit.Test

class CastPlaybackTest {
    private val url = "https://usher.ttvnw.net/api/v2/channel/hls/test.m3u8?" +
        "sig=ABC%2B%3D&supported_codecs=av1%2Ch265%2Ch264&token=%7B%22t%22%3A%22a%26b%22%7D"
    private val live = MediaItem.Builder().setUri(url).setMediaId("stream:1")
        .setMimeType(MimeTypes.APPLICATION_M3U8)
        .setLiveConfiguration(MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(3000).build())
        .build()

    @Test
    fun receiverGetsCompatiblePlaylistAndPhoneGetsOriginalBack() {
        val converter = TwitchCastMediaItemConverter()
        val queue = converter.toMediaQueueItem(live)
        val info = requireNotNull(queue.media)
        assertEquals(url.replace("av1%2Ch265%2C", ""), info.contentUrl)
        assertEquals(MediaInfo.STREAM_TYPE_LIVE, info.streamType)
        assertEquals(live.mediaId, info.contentId)
        assertEquals(MimeTypes.APPLICATION_M3U8, info.contentType)
        val restored = converter.toMediaItem(queue)
        assertEquals(url, restored.localConfiguration?.uri.toString())
        assertEquals(live.liveConfiguration, restored.liveConfiguration)
    }

    @Test
    fun vodQueueKeepsMetadataAndDoesNotBecomeLive() {
        val vod = MediaItem.Builder().setUri(url.replace("api/v2/channel/hls/test", "vod/v2/123"))
            .setMediaId("vod:123").setMimeType(MimeTypes.APPLICATION_M3U8)
            .setMediaMetadata(MediaMetadata.Builder().setTitle("Replay").build())
            .build()
        val converter = TwitchCastMediaItemConverter()
        val queue = converter.toMediaQueueItem(vod)
        val info = requireNotNull(queue.media)
        assertEquals("vod:123", info.contentId)
        // Media3 leaves the stream type unset for the receiver to infer on VOD.
        assertEquals(DefaultMediaItemConverter().toMediaQueueItem(vod).media?.streamType, info.streamType)
        assertEquals("Replay", converter.toMediaItem(queue).mediaMetadata.title)
    }

    @Test
    fun unrelatedUrlsAndExplicitCodecChoicesStayIntact() {
        val converter = TwitchCastMediaItemConverter()
        for (uri in listOf(url.replace("usher.ttvnw.net", "other.invalid"), url.replace("%2Ch264", ""))) {
            assertEquals(uri, converter.toMediaQueueItem(live.buildUpon().setUri(uri).build()).media?.contentUrl)
        }
    }

    @Test
    fun transferStartsLiveAtReceiverDefaultAndPreservesVodPosition() = withPlayers { source, receiver ->
        source.playWhenReady = true
        source.setMediaItem(live, 42000)
        transferCastPlayback(source, receiver, receiver::sendLive) { MediaMetadata.Builder().setTitle("Channel").build() }
        assertEquals(null, receiver.load)
        val request = requireNotNull(receiver.request)
        assertEquals(MediaLoadRequestData.PLAY_POSITION_UNASSIGNED, request.currentTime)
        assertEquals(null, request.queueData)
        assertEquals(true, request.autoplay)
        assertEquals(MediaInfo.STREAM_TYPE_LIVE, request.mediaInfo?.streamType)
        assertEquals("Channel", request.mediaInfo?.metadata?.getString(com.google.android.gms.cast.MediaMetadata.KEY_TITLE))
        source.playWhenReady = false
        source.setMediaItem(MediaItem.fromUri("https://example.org/vod.m3u8"), 25000)
        transferCastPlayback(source, receiver, receiver::sendLive) { null }
        assertEquals(Load(false, 25000, null), receiver.load)
    }

    @Test
    fun connectedReceiverSeesAutoplayAtLoadEvenWithoutMediaStatus() = withPlayers { _, receiver ->
        // Reproduce the old ordering. A later PLAY can't change the already sent LOAD.
        receiver.setMediaItem(live, C.TIME_UNSET)
        receiver.playWhenReady = true
        assertEquals(false, receiver.load?.autoplay)
        receiver.playWhenReady = false
        loadCastItem(receiver, live, C.TIME_UNSET, true) { false }
        assertEquals(Load(true, C.TIME_UNSET, null), receiver.load)
        loadCastItem(receiver, MediaItem.fromUri("https://example.org/clip.mp4"), 8000, false, receiver::sendLive)
        assertEquals(Load(false, 8000, null), receiver.load)
    }

    @Test
    fun connectedLiveLoadOmitsQueueAndSeekEvenWhenPaused() = withPlayers { _, receiver ->
        loadCastItem(receiver, live, C.TIME_UNSET, false, receiver::sendLive)
        val request = requireNotNull(receiver.request)
        assertEquals(false, request.autoplay)
        assertEquals(null, request.queueData)
        assertEquals(MediaLoadRequestData.PLAY_POSITION_UNASSIGNED, request.currentTime)
        assertEquals(null, receiver.load)
    }

    private fun withPlayers(block: (ExoPlayer, RecordingReceiver) -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val player = ExoPlayer.Builder(instrumentation.targetContext).build()
            try {
                block(player, RecordingReceiver(player))
            } finally {
                player.release()
            }
        }
    }

    private data class Load(val autoplay: Boolean, val position: Long, val title: String?)

    private class RecordingReceiver(player: ExoPlayer) : ForwardingPlayer(player) {
        var request: MediaLoadRequestData? = null
        fun sendLive(data: MediaLoadRequestData): Boolean {
            request = data
            return true
        }

        private var autoplay = false
        var load: Load? = null
        override fun getDeviceInfo() = DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).build()
        override fun setPlayWhenReady(playWhenReady: Boolean) { autoplay = playWhenReady }
        override fun setMediaItem(mediaItem: MediaItem, startPositionMs: Long) {
            load = Load(autoplay, startPositionMs, mediaItem.mediaMetadata.title?.toString())
        }
        override fun setMediaItems(mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long) {
            setMediaItem(mediaItems[startIndex], startPositionMs)
        }
    }
}
