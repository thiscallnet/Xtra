package com.github.andreyasadchy.xtra.player.hls

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.exoplayer.hls.HlsDataSourceFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@UnstableApi
class HlsLoadTraceTest {
    @Test
    fun splitsWallTimeAndAccumulatesSubMillisecondReadsBeforeRounding() {
        val load = HlsLoadTiming(1_000_000)
        load.opened(11_000_000, success = true)
        load.read(12_000_000, 12_500_000, 100)
        load.read(15_500_000, 16_000_000, 200)
        load.read(18_000_000, 25_000_000, C.RESULT_END_OF_INPUT)
        assertEquals(
            "bytes=300 totalMs=31 openMs=10 readMs=8 gapMs=11 closeMs=2 " +
                "maxReadMs=7 maxGapMs=5 firstPayloadMs=11 reads=3 eof=true failed=false",
            load.summary(30_000_000, 32_000_000, closed = true),
        )
    }

    @Test
    fun distinguishesFailureFromAnEarlyClose() {
        val load = HlsLoadTiming(0)
        load.opened(1_000_000, success = true)
        assertTrue(load.summary(2_000_000, 2_000_000, true).endsWith("reads=0 eof=false failed=false"))
        assertTrue(load.summary(2_000_000, 2_000_000, false).endsWith("failed=true"))
        load.read(4_000_000, 12_000_000, Int.MIN_VALUE)
        assertEquals(
            "bytes=0 totalMs=12 openMs=1 readMs=8 gapMs=3 closeMs=0 " +
                "maxReadMs=8 maxGapMs=3 firstPayloadMs=-1 reads=1 eof=false failed=true",
            load.summary(12_000_000, 12_000_000, closed = true),
        )
    }

    @Test
    fun firstPayloadIncludesOpenAndSkipsEmptyReads() {
        val load = HlsLoadTiming(1_000_000)
        load.opened(11_000_000, success = true)
        load.read(11_000_000, 12_000_000, 0)
        load.read(13_000_000, 15_000_000, 128)
        load.read(16_000_000, 20_000_000, 1024)
        assertTrue(load.summary(20_000_000, 20_000_000, true).contains("firstPayloadMs=14 "))
    }

    @Test
    fun tracesOnlyMedia() {
        val source = ByteArrayDataSource(byteArrayOf(1))
        val factory = HlsLoadTrace.factory(HlsDataSourceFactory { source }, native = false)
        assertSame(source, factory.createDataSource(C.DATA_TYPE_MANIFEST))
        assertSame(source, factory.createDataSource(C.DATA_TYPE_DRM))
        assertTrue(factory.createDataSource(C.DATA_TYPE_MEDIA) is HlsLoadTrace)
    }
}
