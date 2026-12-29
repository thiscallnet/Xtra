package com.github.andreyasadchy.xtra.ui.chat.v2

import android.util.Log
import com.github.andreyasadchy.xtra.model.chat.Emote
import com.github.andreyasadchy.xtra.ui.chat.ChatViewModel.PickerCatalog
import com.github.andreyasadchy.xtra.ui.chat.v2.recommendations.ChatUserSuggestion
import com.github.andreyasadchy.xtra.ui.chat.v2.recommendations.UsernameRecommendationEngine
import com.github.andreyasadchy.xtra.ui.chat.v2.recommendations.FuzzySubsequenceMatcher
import com.github.andreyasadchy.xtra.ui.chat.v2.recommendations.UsernameRecommendation
import java.util.Locale
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ChatSelectionWorkloadTest {
    @Test
    fun mentionOrderingAndCatalogMembership() {
        val random = Random(42)
        val engine = UsernameRecommendationEngine()
        for (size in listOf(30, 600, 3000)) {
            val users = List(size) {
                val login = "user" + random.nextInt(size)
                ChatUserSuggestion(it.toString(), login, login, messageCount = random.nextInt(50))
            }
            for (query in listOf("@", "u", "99")) {
                paired("mentions-$size-$query", { reference(query, users) },
                    { engine.recommend(query, users) }) { full, selected ->
                    assertEquals(full, selected)
                }
            }
        }
        val varied = List(250) {
            ChatUserSuggestion(null, "user$it", if (it % 3 == 0) "?ser$it" else "Display$it", messageCount = it % 4)
        }
        for (query in listOf("@", "@us", "d2", "?", "12", "none", "@ D")) {
            for (limit in listOf(1, 4, 8, 9, 100)) {
                assertEquals(reference(query, varied, limit), UsernameRecommendationEngine(maxResults = limit).recommend(query, varied))
            }
        }
        val tied = List(100) { ChatUserSuggestion(it.toString(), "same", "Üser") }
        for (limit in listOf(0, 1, 4, 8, 9, 100)) {
            val result = UsernameRecommendationEngine(maxResults = limit).recommend("ü", tied)
            assertEquals(tied.take(limit), result.map { it.user })
        }

        val catalog = PickerCatalog(List(2000) { Emote(name = "Kappa$it", id = "$it") }, emptyList())
        val all = catalog.all
        assertEquals(2000, all.size)
        paired("names-2000", { all.mapNotNull { it.name }.toSet() }, { catalog.names }) { full, cached ->
            assertEquals(full, cached)
            assertSame(cached, catalog.names)
        }
        val replaced = catalog.copy(twitch = listOf(Emote(name = "kappa")))
        assertEquals(setOf("kappa"), replaced.names)
    }

    private val matcher = FuzzySubsequenceMatcher()

    // Full stable sort with eager match metadata, as used before bounded selection.
    private fun reference(query: String, users: List<ChatUserSuggestion>, limit: Int = 8): List<UsernameRecommendation> {
        val key = query.trim().removePrefix("@").lowercase(Locale.ROOT)
        return users.asSequence().mapNotNull { user ->
            val match = if (key.isBlank()) null else sequenceOf(user.login, user.displayName)
                .distinct()
                .mapNotNull { matcher.match(it, key) }
                .maxByOrNull { it.score } ?: return@mapNotNull null
            UsernameRecommendation(user, match)
        }.sortedWith(
            compareBy<UsernameRecommendation> { if ((it.match?.score ?: 0) >= 800_000) 0 else 1 }
                .thenByDescending { it.user.messageCount }
                .thenByDescending { it.match?.score ?: 0 }
                .thenByDescending { it.user.lastSeenAt }
                .thenBy { it.user.login.lowercase(Locale.ROOT) }
        ).take(limit).toList()
    }

    private fun <T> paired(label: String, before: () -> T, after: () -> T, verify: (T, T) -> Unit) {
        repeat(30) { round ->
            val reversed = round % 2 == 0
            val start = System.nanoTime()
            val one = if (reversed) after() else before()
            val middle = System.nanoTime()
            val two = if (reversed) before() else after()
            val end = System.nanoTime()
            if (reversed) verify(two, one) else verify(one, two)
            val baseline = if (reversed) end - middle else middle - start
            val candidate = if (reversed) middle - start else end - middle
            if (round >= 10) Log.i("ChatSelection", "$label $baseline $candidate")
        }
    }
}
