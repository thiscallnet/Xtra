package com.github.andreyasadchy.xtra.player.lowlatency

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.hls.HlsDataSourceFactory

/** Only Media3 knows whether a URL is media, a playlist or an encryption key. */
@UnstableApi
internal object NativeSegment {
    fun factory(upstream: DataSource.Factory) = HlsDataSourceFactory { type ->
        val source = upstream.createDataSource()
        if (type != C.DATA_TYPE_MEDIA) source else ResolvingDataSource(source) { spec ->
            if (spec.customData != null) spec else spec.buildUpon().setCustomData(this).build()
        }
    }
}
