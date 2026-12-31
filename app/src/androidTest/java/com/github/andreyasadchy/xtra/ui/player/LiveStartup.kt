package com.github.andreyasadchy.xtra.ui.player

import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.hls.HlsDataSourceFactory
import com.github.andreyasadchy.xtra.player.hls.SelectedLivePlaylist
import com.github.andreyasadchy.xtra.player.lowlatency.OkHttpDataSource
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import okhttp3.OkHttpClient

/** One explicitly selected rendition. Both arms use the same network stack and start clock. */
internal class LiveStartup(
    private val replay: LiveVideoReplay,
    private val early: Boolean,
    private val waitMs: Long,
) : AutoCloseable {
    private val scope = CoroutineScope(Dispatchers.IO)
    private val client = OkHttpClient()
    private val playlistNs = AtomicLong()
    private val responseNs = AtomicLong()
    private val segmentNs = AtomicLong()
    private val segmentResponseNs = AtomicLong()
    private val factory = OkHttpDataSource.Factory(client, null) { false }
    val source: HlsDataSourceFactory
    private val handoff = HandoffObservation()

    init {
        val upstream = DataSource.Factory { observe(factory.createDataSource(), playlist = true) }
        val playlists = if (early) {
            val selected = SelectedLivePlaylist(waitMs) { handoff.timedOut = true }
            selected.start(scope, replay.uri.toString(), "benchmark") { register ->
                observe(OkHttpDataSource.Factory({ request ->
                    client.newCall(request).also(register)
                }, null) { false }.createDataSource(), playlist = true, prefetch = true)
            }
            selected.forSource(upstream, replay.uri, "benchmark")
        } else upstream
        source = HlsDataSourceFactory { type ->
            when (type) {
                C.DATA_TYPE_MANIFEST -> handoff.observe(playlists.createDataSource())
                C.DATA_TYPE_MEDIA -> observe(factory.createDataSource(), playlist = false)
                else -> factory.createDataSource()
            }
        }
    }

    private fun observe(source: DataSource, playlist: Boolean, prefetch: Boolean = false) = object : DataSource by source {
        override fun open(dataSpec: DataSpec): Long {
            if (playlist) handoff.request(prefetch)
            val start = if (playlist) playlistNs else segmentNs
            val response = if (playlist) responseNs else segmentResponseNs
            start.compareAndSet(0L, System.nanoTime())
            return source.open(dataSpec).also { response.compareAndSet(0L, System.nanoTime()) }
        }
    }

    fun report() = " earlyPlaylist=$early resolveNs=${replay.resolveNs} urlNs=${replay.urlNs}" +
        " variantNs=${replay.variantNs} playlistNs=$playlistNs responseNs=$responseNs" +
        " segmentNs=$segmentNs segmentResponseNs=$segmentResponseNs waitMs=$waitMs " + handoff.report()

    override fun close() {
        scope.cancel()
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
    }
}

/** Count only the initial manifest open. A later refresh cannot turn a hit into a miss. */
internal class HandoffObservation {
    private val loaderNs = AtomicLong()
    private val prefetchNs = AtomicLong()
    private val upstreamNs = AtomicLong()
    @Volatile var timedOut = false
    @Volatile private var openedNs = 0L

    fun request(prefetch: Boolean) {
        if (prefetch) prefetchNs.compareAndSet(0, System.nanoTime())
        else if (openedNs == 0L) upstreamNs.compareAndSet(0, System.nanoTime())
    }

    fun observe(source: DataSource) = object : DataSource by source {
        override fun open(dataSpec: DataSpec): Long {
            loaderNs.compareAndSet(0, System.nanoTime())
            return source.open(dataSpec).also {
                if (openedNs == 0L) openedNs = System.nanoTime()
            }
        }
    }

    fun report(): String {
        val status = when {
            openedNs == 0L -> "incomplete"
            timedOut -> "timeout"
            prefetchNs.get() == 0L -> "direct"
            upstreamNs.get() == 0L -> "reused"
            else -> "fallback"
        }
        return "handoff=$status loaderNs=$loaderNs openedNs=$openedNs prefetchNs=$prefetchNs upstreamNs=$upstreamNs"
    }
}
