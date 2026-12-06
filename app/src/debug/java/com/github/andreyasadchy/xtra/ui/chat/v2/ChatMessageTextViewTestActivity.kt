package com.github.andreyasadchy.xtra.ui.chat.v2

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.ChatAssetLoader
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.ChatAssetRepository
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.CoilChatAssetLoader
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetKey
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetSpec
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessageId
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatPiece
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatRowBackground
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatRowUiModel
import com.github.andreyasadchy.xtra.ui.chat.v2.ui.ChatMessageTextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay

/** A debug-only host used by renderer instrumentation tests. */
class ChatMessageTextViewTestActivity : Activity() {
    lateinit var root: FrameLayout
        private set
    private val fixtureScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val fixtureRows = ArrayList<ChatMessageTextView>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = FrameLayout(this)
        setContentView(root)
        if (intent.getBooleanExtra(EXTRA_EMOTE_CACHE_FIXTURE, false)) showEmoteCacheFixture()
    }

    private fun showEmoteCacheFixture() {
        root.setBackgroundColor(Color.rgb(17, 17, 17))
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(12), dp(8), dp(8))
        }
        root.addView(
            content,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP),
        )
        val imageLoader = CoilChatAssetLoader(applicationContext)
        val assets = ChatAssetRepository(
            scope = fixtureScope,
            loader = ChatAssetLoader { key ->
                // Hold requests long enough to inspect the cold-cache state on a device.
                delay(8_000L)
                imageLoader.load(key)
            },
        )
        val messages = listOf(
            fixtureRow("jacob", "JacobErMig", emptyList(), "Natural"),
            fixtureRow("tafkar", "tafkar__", listOf("LUL"), "performance review"),
            fixtureRow("trash", "trashbaggalore", listOf("Kappa"), "Perfect"),
            fixtureRow("party", "PartyCityAppreciator", listOf("LUL", "Kappa"), "boss interaction"),
        )
        messages.forEach { row ->
            ChatMessageTextView(this, assets).also { view ->
                view.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 18f)
                view.setEdgePaddingDp(0)
                view.bind(row)
                content.addView(
                    view,
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
                )
                fixtureRows += view
            }
        }
    }

    private fun fixtureRow(id: String, login: String, emoteNames: List<String>, text: String) = ChatRowUiModel(
        id = ChatMessageId(id),
        channelId = "emote-cache-fixture",
        timestampText = "3:35 p.m.",
        pieces = buildList {
            add(ChatPiece.Username(login, Color.rgb(118, 190, 255)))
            emoteNames.forEach { name ->
                add(ChatPiece.Emote(emoteSpec(name), fallback = name, animated = false))
                add(ChatPiece.Text(" "))
            }
            add(ChatPiece.Text(text))
        },
        background = Color.TRANSPARENT,
        backgroundStyle = ChatRowBackground.NORMAL,
        accessibilityText = "$login ${emoteNames.joinToString(" ")} $text".trim(),
        reply = null,
        source = null,
        isAction = false,
    )

    private fun emoteSpec(name: String): ChatAssetSpec {
        val (id, dimensions) = when (name) {
            "LUL" -> "425618" to 28
            else -> "25" to 28 // Kappa
        }
        return ChatAssetSpec(
            key = ChatAssetKey("https://static-cdn.jtvnw.net/emoticons/v2/$id/default/dark/3.0"),
            sourceWidth = dimensions,
            sourceHeight = dimensions,
            targetHeight = dp(28),
        )
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        fixtureRows.forEach(ChatMessageTextView::recycle)
        fixtureRows.clear()
        fixtureScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_EMOTE_CACHE_FIXTURE = "emote_cache_fixture"
    }
}
