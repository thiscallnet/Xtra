package com.github.andreyasadchy.xtra.ui.download

import android.util.Log
import com.github.andreyasadchy.xtra.model.chat.CheerEmote
import com.github.andreyasadchy.xtra.model.chat.Emote
import com.github.andreyasadchy.xtra.model.chat.TwitchBadge
import com.github.andreyasadchy.xtra.model.chat.TwitchEmote
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class ChatDownloadAssetsTest {
    @Test
    fun delayedFirstAssetRetainsGroupOrderMetadataAndByteOffset() = runBlocking {
        val output = ByteArrayOutputStream()
        val second = CompletableDeferred<Unit>()
        val written = withTimeout(5000) {
            appendChatAssets(
                listOf(TwitchEmote(id = "1", url4x = "first"), TwitchEmote(id = "2", url4x = "second")),
                listOf(TwitchBadge("badge", "1", url1x = "badge")),
                listOf(CheerEmote("cheer", url2x = "cheer", minBits = 5, color = "#abcdef")),
                listOf(Emote("雪", url3x = "third", isOverlayEmote = true)),
                "4",
                fetch = { url ->
                    when (url) {
                        "first" -> { second.await(); byteArrayOf(1) }
                        "second" -> { second.complete(Unit); byteArrayOf(2) }
                        "badge" -> byteArrayOf(3)
                        "cheer" -> byteArrayOf(4)
                        "third" -> byteArrayOf(5)
                        else -> error(url)
                    }
                },
                open = { output },
            )
        }
        val expected = ""","twitchEmotes":[{"data":"AQ","id":"1"},{"data":"Ag","id":"2"}]""" +
            ""","twitchBadges":[{"data":"Aw","setId":"badge","version":"1"}]""" +
            ""","cheerEmotes":[{"data":"BA","name":"cheer","minBits":5,"color":"#abcdef"}]""" +
            ""","emotes":[{"data":"BQ","name":"雪","isZeroWidth":true}]"""
        assertArrayEquals(expected.toByteArray(), output.toByteArray())
        assertEquals(expected.toByteArray().size.toLong(), written)
    }

    @Test
    fun failedFetchCancelsBlockedSiblingAndCloseFailurePropagates() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val failure = runCatching {
            withTimeout(5000) {
                appendChatAssets(
                    emptyList(), emptyList(), emptyList(),
                    listOf(Emote(url1x = "first"), Emote(url1x = "second")), "1",
                    fetch = {
                        if (it == "first") {
                            entered.complete(Unit)
                            try { awaitCancellation() } finally { stopped.complete(Unit) }
                        } else {
                            entered.await()
                            throw IOException("network")
                        }
                    },
                    open = { error("unexpected append") },
                )
            }
        }
        assertEquals("network", failure.exceptionOrNull()?.message)
        assertTrue(stopped.isCompleted)
        val close = runCatching {
            appendChatAssets(emptyList(), emptyList(), emptyList(), listOf(Emote(url1x = "url")), "1",
                fetch = { byteArrayOf(1) },
                open = { object : ByteArrayOutputStream() { override fun close() = throw IOException("close") } },
            )
        }
        assertEquals("close", close.exceptionOrNull()?.message)
    }

    @Test
    fun orderedWindowBoundAndUnicodeWorkload() = runBlocking {
        val active = AtomicInteger()
        val output = ByteArrayOutputStream()
        val firstTen = CompletableDeferred<Unit>()
        withTimeout(5000) {
            appendChatAssets(emptyList(), emptyList(), emptyList(),
                List(30) { Emote(name = "item$it", url1x = "$it") }, "1",
                fetch = {
                    val count = active.incrementAndGet()
                    check(count <= 10)
                    if (count == 10) firstTen.complete(Unit)
                    firstTen.await()
                    active.decrementAndGet()
                    byteArrayOf(1)
                },
                open = { output },
            )
        }
        assertEquals(0, active.get())
        val payloads = List(100) { ("雪 😀 abcdefghijklmnopqrstuvwxyz $it").repeat(4) }
        fun encode(single: Boolean): ByteArray {
            val stream = ByteArrayOutputStream()
            var bytes = 0
            if (single) stream.buffered().use { out ->
                payloads.forEach { bytes += out.writeChatText(it) }
            } else stream.bufferedWriter().use { writer ->
                payloads.forEach { bytes += it.toByteArray().size; writer.write(it) }
            }
            check(bytes == stream.size())
            return stream.toByteArray()
        }
        repeat(30) { round ->
            val single = round % 2 == 0
            val start = System.nanoTime()
            val one = encode(single)
            val mid = System.nanoTime()
            val two = encode(!single)
            val end = System.nanoTime()
            assertArrayEquals(one, two)
            val before = if (single) end - mid else mid - start
            val after = if (single) mid - start else end - mid
            if (round >= 10) Log.i("ChatEncoding", "$before $after")
        }
    }
}
