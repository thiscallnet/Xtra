package com.github.andreyasadchy.xtra.ui.player

import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.github.andreyasadchy.xtra.player.hls.SelectedLivePlaylist
import com.github.andreyasadchy.xtra.player.lowlatency.OkHttpDataSource
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import okhttp3.OkHttpClient

/** One explicitly selected rendition. Both arms use the same network stack and start clock. */
internal class LiveStartup(private val replay: LiveVideoReplay, private val early: Boolean) : AutoCloseable {
    private val scope = CoroutineScope(Dispatchers.IO)
    private val client = OkHttpClient()
    private val playlistNs = AtomicLong()
    private val responseNs = AtomicLong()
    private val segmentNs = AtomicLong()
    private val segmentResponseNs = AtomicLong()
    private val factory = OkHttpDataSource.Factory(client, null) { false }
    val source: DataSource.Factory

    init {
        val upstream = DataSource.Factory { observe(factory.createDataSource()) }
        source = if (early) {
            val selected = SelectedLivePlaylist()
            selected.start(scope, replay.uri.toString(), "benchmark") { register ->
                observe(OkHttpDataSource.Factory({ request ->
                    client.newCall(request).also(register)
                }, null) { false }.createDataSource())
            }
            selected.forSource(upstream, replay.uri, "benchmark")
        } else upstream
    }

    private fun observe(source: DataSource) = object : DataSource by source {
        override fun open(dataSpec: DataSpec): Long {
            val playlist = dataSpec.uri == replay.uri
            val start = if (playlist) playlistNs else segmentNs
            val response = if (playlist) responseNs else segmentResponseNs
            start.compareAndSet(0L, System.nanoTime())
            return source.open(dataSpec).also { response.compareAndSet(0L, System.nanoTime()) }
        }
    }

    fun report() = " earlyPlaylist=$early resolveNs=${replay.resolveNs} urlNs=${replay.urlNs}" +
        " variantNs=${replay.variantNs} playlistNs=$playlistNs responseNs=$responseNs" +
        " segmentNs=$segmentNs segmentResponseNs=$segmentResponseNs"

    override fun close() {
        scope.cancel()
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
    }
}
