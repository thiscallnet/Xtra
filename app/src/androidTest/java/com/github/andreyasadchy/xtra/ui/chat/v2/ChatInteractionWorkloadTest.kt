package com.github.andreyasadchy.xtra.ui.chat.v2

import android.os.Process
import android.util.Log
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.*
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.*
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatRowCompiler
import com.github.andreyasadchy.xtra.ui.chat.v2.recommendations.EmoteRecommendationEngine
import com.github.andreyasadchy.xtra.ui.chat.v2.recommendations.EmoteRecommendationCatalog
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.system.measureNanoTime

class ChatInteractionWorkloadTest {
    @Test
    fun compileAndSuggest() {
        val asset = ChatAssetSpec(ChatAssetKey("emote"), 28, 28, 28)
        val emotes = List(2500) { i ->
            ChatCatalogEmote("Kappa${i * 7919 % 2500}", asset, ChatAssetProvider.SEVEN_TV, animated = true)
        }
        val catalog = ChatCatalogSnapshot(1, sevenTv = ScopedEmoteCatalog(channel = emotes.associateBy { it.name }))
        val suggestions = EmoteRecommendationCatalog(emotes)
        val engine = EmoteRecommendationEngine()
        val compiler = ChatRowCompiler()
        val user = ChatUser("1", "viewer", "Viewer", null)
        val messages = List(500) { i ->
            val body = "hello chat  Kappa$i this is message $i Kappa0!"
            ChatMessage(ChatMessageId("$i"), "2", i.toLong(), user, emptyList(),
                listOf(ChatSegment.Text(body)), body, ChatMessageKind.CHAT)
        }
        val queries = listOf("k", "ka", "kap", "kappa", "kappa1", "k1")
        repeat(7) { run ->
            var matches = 0
            val compile = measureNanoTime {
                for (message in messages) compiler.compile(message, catalog)
            }
            val search = measureNanoTime {
                for (query in queries) {
                    matches += engine.recommend(query, "2", suggestions, emptyList(), "1").size
                }
            }
            assertEquals(60, matches)
            Log.i("ChatWorkload", "pid=${Process.myPid()} run=$run compileUs=${compile / 1000} searchUs=${search / 1000}")
        }
    }
}
