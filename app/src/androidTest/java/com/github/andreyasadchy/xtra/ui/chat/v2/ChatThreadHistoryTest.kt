package com.github.andreyasadchy.xtra.ui.chat.v2

import androidx.core.view.doOnPreDraw
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.test.core.app.ActivityScenario
import com.github.andreyasadchy.xtra.R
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class ChatThreadHistoryTest {
    @Test
    fun newGenerationRestoresIdenticalLiveTailBeforeTranslating() = runBlocking<Unit> {
        val scope = CoroutineScope(Dispatchers.Default)
        val session = ChatSession(scope, object : ChatTransport {
            override fun events(session: ChatSessionKey) = emptyFlow<ChatEvent>()
        }, maxTimelineSize = 40, scrollbackLimit = 240)
        val active = ActiveChatSession(
            LiveChatSessionSpec("room", "room"), ChatSessionKey("room", 1), session,
            ChatCatalogRepository(scope, ChatCatalogSource { error("No network in this fixture") }),
        )
        val sessions = MutableStateFlow(active)
        val input = List(120) { i ->
            ChatMessage(
                ChatMessageId("$i"), "room", i.toLong(), ChatUser("1", "river", "River", null),
                emptyList(), listOf(ChatSegment.Text("Message $i")), kind = ChatMessageKind.CHAT,
            )
        }
        try {
            session.timeline.apply(TimelineOperation.Append(input))
            val tail = session.snapshot()
            val archived = CompletableDeferred<Unit>()
            val restored = CompletableDeferred<Unit>()
            val translated = CompletableDeferred<Unit>()
            val translations = java.util.concurrent.ConcurrentHashMap<String, String>()
            ActivityScenario.launch(ChatEventFixtureActivity::class.java).use { scenario ->
                lateinit var renderer: ChatV2RendererController
                scenario.onActivity { activity ->
                    val binding = FragmentChatBinding.inflate(activity.layoutInflater)
                    activity.setContentView(binding.root)
                    renderer = ChatV2RendererController(
                        binding.recyclerView, sessions, (activity.application as XtraApp).xtraModule.chatAssetRepository,
                        "room", "room", translation = { translations[it.id.value] },
                        initialState = ChatViewportState(
                            FollowMode.USER_SCROLLED_UP, anchor = ChatViewportAnchor(input[15].id, 0),
                        ),
                        onDisplayedRowsChanged = { _, rows ->
                            if (rows.any { it.id == input[15].id }) archived.complete(Unit)
                            if (archived.isCompleted && rows.map { it.id } == tail.map { it.id }) restored.complete(Unit)
                            if (rows.lastOrNull()?.translatedText == "new") translated.complete(Unit)
                        },
                    )
                    renderer.attach(activity)
                }
                withTimeout(5_000) { archived.await() }
                sessions.value = active.copy(key = ChatSessionKey("room", 2))
                assertNotNull("New session did not replace scrollback", kotlinx.coroutines.withTimeoutOrNull(5_000) { restored.await() })
                scenario.onActivity {
                    translations[tail.last().id.value] = "new"
                    renderer.invalidateTranslation(tail.last().id.value)
                }
                withTimeout(5_000) { translated.await() }
                scenario.onActivity {
                    assertEquals(tail.map { it.id }, renderer.currentRows().map { it.id })
                    assertEquals("new", renderer.currentRows().last().translatedText)
                    renderer.detach()
                }
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun translationOnlyReplacesMatchingRowsAndSurvivesReconciliation() = runBlocking<Unit> {
        val translations = java.util.concurrent.ConcurrentHashMap<String, String>()
        val messages = List(60) { index ->
            ChatMessage(
                ChatMessageId(if (index == 1) "12" else "$index"), "room", index.toLong(), ChatUser("1", "river", "River", null),
                emptyList(), listOf(ChatSegment.Text("Message $index")), kind = ChatMessageKind.CHAT,
            )
        }
        ActivityScenario.launch(ChatEventFixtureActivity::class.java).use { scenario ->
            lateinit var renderer: ChatV2RendererController
            lateinit var binding: FragmentChatBinding
            var publications = 0
            scenario.onActivity { activity ->
                binding = FragmentChatBinding.inflate(activity.layoutInflater)
                activity.setContentView(binding.root)
                renderer = ChatV2RendererController(
                    binding.recyclerView, emptyFlow(), (activity.application as XtraApp).xtraModule.chatAssetRepository,
                    "room", "room", translation = { translations[it.id.value] },
                    onPublicationChanged = { _, _, _, _ -> publications++ },
                )
                renderer.attach(activity)
            }
            val layout = binding.recyclerView.layoutManager as LinearLayoutManager
            suspend fun draw(action: suspend () -> Unit) {
                val drawn = CompletableDeferred<Unit>()
                withContext(Dispatchers.Main) {
                    action()
                    binding.root.post {
                        binding.root.doOnPreDraw { drawn.complete(Unit) }
                        binding.root.invalidate()
                    }
                }
                withTimeout(5_000) { drawn.await() }
            }
            draw { renderer.replaceExternalMessages(messages) }
            draw {
                renderer.onUserScrollStarted()
                layout.scrollToPositionWithOffset(12, -5)
            }
            val before = renderer.currentRows().toList()
            val top = withContext(Dispatchers.Main) { layout.findViewByPosition(12)!!.top }
            draw {
                translations["12"] = "Longer translation ".repeat(10)
                renderer.invalidateTranslation("12")
                renderer.invalidateTranslation("gone")
            }
            draw {
                val after = renderer.currentRows()
                assertEquals(1, publications)
                assertEquals(translations["12"], after[12].translatedText)
                assertEquals(translations["12"], after[1].translatedText)
                before.indices.filter { it != 12 && it != 1 }.forEach { assertSame(before[it], after[it]) }
                assertEquals(12, layout.findFirstVisibleItemPosition())
                assertEquals(top, layout.findViewByPosition(12)!!.top)
                translations["13"] = "late"
                renderer.invalidateTranslation("13")
                renderer.replaceExternalMessages(messages.drop(1))
            }
            draw {
                assertEquals(translations["12"], renderer.currentRows()[11].translatedText)
                assertEquals("late", renderer.currentRows()[12].translatedText)
                translations.clear()
                renderer.resetTranslations()
            }
            scenario.onActivity {
                assertTrue(renderer.currentRows().none { it.translatedText != null })
                renderer.detach()
            }
        }
    }

    @Test
    fun arrivalsPreserveReadingPositionAndJumpOnlyInsideThread() = runBlocking<Unit> {
        val root = ChatMessageId("0")
        fun message(index: Int, inThread: Boolean = true) = ChatMessage(
            ChatMessageId("$index"), "room", index.toLong(), ChatUser("1", "river", "River", null),
            emptyList(), listOf(ChatSegment.Text(if (index == 0) "Route suggestions?" else "Message $index")),
            kind = ChatMessageKind.CHAT,
            reply = if (index == 0 || !inThread) null else ChatReply(
                root, "Route suggestions?", "1", "River", "river", null, null, null, null,
            ),
        )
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
                    binding.recyclerView, emptyFlow(), assets, "room", "room",
                    onThreadWindowChanged = { appendedCount ->
                        val thread = renderer.replyThread(root.value, appendedCount)
                        val messages = thread.map {
                            LegacyMessage(type = LegacyMessage.USER_MESSAGE, id = it.message.id.value, userId = "1",
                                reply = it.message.reply?.let { Reply(root.value) })
                        }
                        val rows = thread.map { it.row }
                        if (!dock.isOpen) {
                            dock.show(ReplyClickedChatAdapter(
                                messages, 14f, false, messages[1], rows, assets, null, null,
                            ), focus = false, messaging = true)
                        } else {
                            dock.update(messages, rows, thread.filter { it.appended }.mapTo(mutableSetOf()) { it.message.id.value })
                        }
                    },
                )
                renderer.attach(activity)
            }
            val panel = binding.threadDock
            val layout = panel.threadList.layoutManager as LinearLayoutManager
            val main = binding.recyclerView.layoutManager as LinearLayoutManager
            suspend fun draw(action: suspend () -> Unit) {
                val drawn = CompletableDeferred<Unit>()
                withContext(Dispatchers.Main) {
                    action()
                    binding.root.doOnPreDraw { drawn.complete(Unit) }
                    binding.root.invalidate()
                }
                withTimeout(5_000) { drawn.await() }
            }
            val original = List(31) { message(it) }
            draw { renderer.replaceExternalMessages(original) }
            draw {
                renderer.onUserScrollStarted()
                main.scrollToPositionWithOffset(4, 0)
                layout.scrollToPositionWithOffset(3, -8)
            }
            val updated = original + listOf(message(31), message(32, inThread = false), message(33))
            val moderated = updated.filterNot { it.id.value == "2" }
            var readingTop = 0
            var chatPosition = 0
            draw {
                readingTop = layout.findViewByPosition(3)!!.top
                assertFalse(panel.threadNewReplies.isShown)
                renderer.replaceExternalMessages(updated)
            }
            draw {
                val resources = panel.root.resources
                assertTrue(panel.threadTitle.contentDescription.endsWith(
                    resources.getQuantityString(R.plurals.chat_thread_replies, 32, 32)
                ))
                assertTrue(panel.threadNewReplies.isShown)
                assertEquals(resources.getQuantityString(R.plurals.chat_thread_new_replies, 2, 2),
                    panel.threadNewReplies.text.toString())
                assertEquals(3, layout.findFirstVisibleItemPosition())
                assertEquals(readingTop, layout.findViewByPosition(3)!!.top)
                assertEquals(4, main.findFirstVisibleItemPosition())
                renderer.replaceExternalMessages(moderated)
            }
            draw {
                // Removing a row above the viewport must preserve the offset including row margins.
                assertEquals(2, layout.findFirstVisibleItemPosition())
                assertEquals("3", dock.adapter!!.messages[2].id)
                assertEquals(readingTop, layout.findViewByPosition(2)!!.top)
                panel.threadExpand.performClick()
            }
            draw {
                chatPosition = main.findFirstVisibleItemPosition()
                assertTrue(chatPosition >= 0)
                assertTrue(panel.threadNewReplies.isShown)
                panel.threadNewReplies.performClick()
            }
            draw {
                assertFalse(panel.threadNewReplies.isShown)
                assertFalse(panel.threadList.canScrollVertically(1))
                assertEquals(chatPosition, main.findFirstVisibleItemPosition())
                assertEquals("1", dock.adapter!!.selectedMessage?.id)
                renderer.replaceExternalMessages(moderated + message(34))
            }
            scenario.onActivity {
                assertFalse(panel.threadNewReplies.isShown)
                assertFalse(panel.threadList.canScrollVertically(1))
                dock.close()
                renderer.detach()
            }
        }
    }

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
            val commits = Channel<Unit>(Channel.UNLIMITED)
            val translations = java.util.concurrent.ConcurrentHashMap<String, String>()
            var cardText: String? = null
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
                        translation = { translations[it.id.value] },
                        onDisplayedRowsChanged = { _, rows ->
                            cardText = rows.singleOrNull { it.id == input[15].id }?.translatedText
                        },
                        initialState = ChatViewportState(
                            FollowMode.USER_SCROLLED_UP, anchor = ChatViewportAnchor(input[15].id, 0),
                        ),
                        onThreadWindowChanged = refresh@{ appendedCount ->
                            val thread = renderer.replyThread("10", appendedCount)
                            // The live window is delivered before the restored archive page.
                            if (!dock.isOpen && thread.none { it.message.id == input[15].id }) return@refresh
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
                                dock.update(messages, rows, thread.filter { it.appended }.mapTo(mutableSetOf()) { it.message.id.value })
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
                    assertFalse(binding.threadDock.threadNewReplies.isShown)
                    translations["15"] = "archived"
                    renderer.invalidateTranslation("15")
                }
                withTimeout(10_000) { commits.receive() }
                scenario.onActivity {
                    assertEquals("archived", cardText)
                    assertEquals("archived", renderer.replyThread("10").single { it.message.id == input[15].id }.row.translatedText)
                }
                val arrival = input.last().copy(id = ChatMessageId("240"), timestampMs = 240)
                session.timeline.apply(TimelineOperation.Append(listOf(arrival)))
                val tail = session.snapshot()
                withTimeout(10_000) { commits.receive() }
                scenario.onActivity {
                    assertEquals("archived", cardText)
                    assertTrue(renderer.currentMessages().any { it.id == input[15].id })
                }
                session.timeline.apply(TimelineOperation.Delete(input[15].id, 300, ChatModerationDisplayMode.HIDE))
                assertEquals(tail, session.snapshot())
                withTimeout(10_000) { commits.receive() }
                scenario.onActivity {
                    assertFalse(renderer.currentMessages().any { it.id == input[15].id })
                    assertNull(cardText)
                    assertEquals(listOf("10", "235"), dock.adapter!!.messages.map { it.id })
                    assertNull(dock.adapter!!.selectedMessage)
                    assertFalse(binding.threadDock.threadReply.isShown)
                    val panel = binding.threadDock
                    assertTrue(panel.threadTitle.contentDescription.endsWith(
                        panel.root.resources.getQuantityString(R.plurals.chat_thread_replies, 1, 1)
                    ))
                    assertFalse(panel.threadNewReplies.isShown)
                    dock.close()
                    renderer.detach()
                }
            }
        } finally {
            scope.cancel()
        }
    }
}
