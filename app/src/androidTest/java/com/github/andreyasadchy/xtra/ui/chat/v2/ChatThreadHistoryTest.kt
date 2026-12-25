package com.github.andreyasadchy.xtra.ui.chat.v2

import androidx.test.core.app.ActivityScenario
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.databinding.FragmentChatBinding
import com.github.andreyasadchy.xtra.model.chat.ChatMessage as LegacyMessage
import com.github.andreyasadchy.xtra.model.chat.Reply
import com.github.andreyasadchy.xtra.ui.chat.ChatThreadDock
import com.github.andreyasadchy.xtra.ui.chat.ReplyClickedChatAdapter
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogRepository
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogSource
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.*
import com.github.andreyasadchy.xtra.ui.chat.v2.session.ActiveChatSession
import com.github.andreyasadchy.xtra.ui.chat.v2.session.ChatSession
import com.github.andreyasadchy.xtra.ui.chat.v2.session.LiveChatSessionSpec
import com.github.andreyasadchy.xtra.ui.chat.v2.session.TimelineOperation
import com.github.andreyasadchy.xtra.ui.chat.v2.transport.ChatTransport
import com.github.andreyasadchy.xtra.ui.chat.v2.ui.ChatV2RendererController
import com.github.andreyasadchy.xtra.ui.chat.v2.ui.ChatViewportAnchor
import com.github.andreyasadchy.xtra.ui.chat.v2.ui.ChatViewportState
import com.github.andreyasadchy.xtra.ui.chat.v2.ui.FollowMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class ChatThreadHistoryTest {
    @Test
    fun hidingSelectedArchivedReplyRefreshesDockWithoutLiveTraffic() = runBlocking<Unit> {
        val scope = CoroutineScope(Dispatchers.Default)
        val session = ChatSession(scope, object : ChatTransport {
            override fun events(session: ChatSessionKey) = emptyFlow<ChatEvent>()
        }, maxTimelineSize = 40, scrollbackLimit = 240)
        val active = ActiveChatSession(
            LiveChatSessionSpec("room", "room"), ChatSessionKey("room", 1), session,
            ChatCatalogRepository(scope, ChatCatalogSource { error("No network in this fixture") }),
        )
        val input = List(240) { index ->
            ChatMessage(
                ChatMessageId("$index"), "room", index.toLong(), ChatUser("1", "river", "River", null),
                emptyList(), listOf(ChatSegment.Text("Message $index")), kind = ChatMessageKind.CHAT,
                reply = if (index == 15 || index == 235) ChatReply(
                    ChatMessageId("10"), "Message 10", "1", "River", "river", null, null, null, null,
                ) else null,
            )
        }
        try {
            session.timeline.apply(TimelineOperation.Append(input))
            val tail = session.snapshot()
            val commits = Channel<Unit>(Channel.UNLIMITED)
            ActivityScenario.launch(ChatEventFixtureActivity::class.java).use { scenario ->
                lateinit var renderer: ChatV2RendererController
                lateinit var dock: ChatThreadDock
                lateinit var binding: FragmentChatBinding
                scenario.onActivity { activity ->
                    binding = FragmentChatBinding.inflate(activity.layoutInflater)
                    activity.setContentView(binding.root)
                    val assets = (activity.application as XtraApp).xtraModule.chatAssetRepository
                    dock = ChatThreadDock(binding, {}, { fail("Unexpected reply") })
                    renderer = ChatV2RendererController(
                        binding.recyclerView, flowOf(active), assets, "room", "room",
                        initialState = ChatViewportState(
                            FollowMode.USER_SCROLLED_UP, anchor = ChatViewportAnchor(input[15].id, 0),
                        ),
                        onHistoryChanged = {
                            val thread = renderer.replyThread("10")
                            val rows = thread.map { it.row }
                            val messages = thread.map { entry ->
                                LegacyMessage(
                                    type = LegacyMessage.USER_MESSAGE, id = entry.message.id.value, userId = "1",
                                    reply = entry.message.reply?.let { Reply(it.parentMessageId.value) },
                                )
                            }
                            if (!dock.isOpen) {
                                dock.show(ReplyClickedChatAdapter(
                                    messages, 14f, false, messages.single { it.id == "15" }, rows, assets, null, null,
                                ), focus = false, messaging = true)
                            } else {
                                dock.update(messages, rows)
                            }
                            commits.trySend(Unit)
                        },
                    )
                    renderer.attach(activity)
                }
                withTimeout(10_000) { commits.receive() }
                scenario.onActivity {
                    assertEquals(listOf("10", "15", "235"), dock.adapter!!.messages.map { it.id })
                    assertTrue(binding.threadDock.threadReply.isShown)
                }
                session.timeline.apply(TimelineOperation.Delete(input[15].id, 300, ChatModerationDisplayMode.HIDE))
                assertEquals(tail, session.snapshot())
                withTimeout(10_000) { commits.receive() }
                scenario.onActivity {
                    assertFalse(renderer.currentMessages().any { it.id == input[15].id })
                    assertEquals(listOf("10", "235"), dock.adapter!!.messages.map { it.id })
                    assertNull(dock.adapter!!.selectedMessage)
                    assertFalse(binding.threadDock.threadReply.isShown)
                    dock.close()
                    renderer.detach()
                }
            }
        } finally {
            scope.cancel()
        }
    }
}
