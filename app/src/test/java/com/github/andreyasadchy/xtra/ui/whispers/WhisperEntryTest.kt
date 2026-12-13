package com.github.andreyasadchy.xtra.ui.whispers

import com.github.andreyasadchy.xtra.model.twitchinbox.TwitchUserSummary
import com.github.andreyasadchy.xtra.model.twitchinbox.WhisperMessage
import com.github.andreyasadchy.xtra.model.twitchinbox.WhisperThreadDetails
import com.github.andreyasadchy.xtra.repository.WhisperThreadDataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WhisperEntryTest {
    @Test fun profileOpensExistingHistoryOrEmptyDraftWithoutSending() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val peer = TwitchUserSummary("42", "peer", "Peer", null)
            for (known in listOf("existing", null)) {
                val repository = object : WhisperThreadDataSource {
                    override fun currentUserId() = "viewer"
                    override suspend fun findThreadByPeer(peerId: String) = known
                    override suspend fun getThread(threadId: String, cursor: String?): WhisperThreadDetails {
                        assertEquals(known, threadId)
                        val message = WhisperMessage("1", null, peer.id, "hello", null, false)
                        return WhisperThreadDetails(peer, listOf(message), null, false, 0)
                    }
                    override suspend fun findRecentThreadByPeer(peerId: String) = error("Unexpected lookup")
                    override fun createWhisperNonce() = error("Unexpected send")
                    override suspend fun sendWhisper(recipientUserId: String, message: String, nonce: String) = error("Unexpected send")
                    override suspend fun markThreadRead(threadId: String, lastReadMessageId: String, expectedUserId: String) = error("Unexpected receipt")
                }
                val vm = WhisperThreadViewModel(repository, peer, null, backgroundScope)
                vm.setComposer("draft")
                runCurrent()
                val state = vm.uiState.value
                assertFalse(state.initialLoading)
                assertEquals(null, state.error)
                assertEquals(known, state.threadId)
                assertEquals(if (known == null) emptyList() else listOf("hello"), state.messages.map { it.text })
                assertEquals("draft", state.composer)
            }
        } finally {
            Dispatchers.resetMain()
        }
    }
}
