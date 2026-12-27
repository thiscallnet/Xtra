package com.github.andreyasadchy.xtra.ui.download

import com.github.andreyasadchy.xtra.model.ui.DownloadProgress
import com.github.andreyasadchy.xtra.model.ui.OfflineVideo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VodDownloadCheckpointsTest {
    @Test fun initializationAndMediaPersistenceCannotMutateEachOthersEntity() = runBlocking {
        val checkpoints = DownloadCheckpoints()
        val video = OfflineVideo()
        val current = DownloadProgress(id = 1)
        val media = CompletableDeferred<Unit>()
        val chat = CompletableDeferred<Unit>()
        val initializing = CompletableDeferred<Unit>()
        val writes = mutableListOf<String>()
        withTimeout(5000) {
            launch(start = CoroutineStart.UNDISPATCHED) {
                checkpoints.save(video, current, {
                    media.await()
                    assertNull(it.chatUrl)
                    assertEquals(0, it.progress)
                    writes.add("media")
                })
            }
            launch(start = CoroutineStart.UNDISPATCHED) {
                checkpoints.initializeChat(video, current, "chat.json", 200, 30) {
                    initializing.complete(Unit)
                    chat.await()
                    assertEquals("chat.json", it.chatUrl)
                    assertEquals(200, it.maxChatProgress)
                    assertEquals(30, it.chatOffsetSeconds)
                    assertEquals(1, it.progress)
                    writes.add("chat")
                }
            }
            current.commitSegment(12)
            media.complete(Unit)
            initializing.await()
            assertEquals(listOf("media"), writes)
            current.commitSegment(14)
            launch(start = CoroutineStart.UNDISPATCHED) {
                checkpoints.save(video, current, {
                    assertEquals(2, it.progress)
                    assertEquals(26L, it.bytes)
                    writes.add("final")
                }, force = true)
            }
            chat.complete(Unit)
        }
        assertEquals(listOf("media", "chat", "final"), writes)
    }

    @Test fun concurrentSnapshotsContainOneCompleteChatPage() = runBlocking {
        val current = DownloadProgress(id = 1)
        val saved = OfflineVideo()
        val start = CompletableDeferred<Unit>()
        val writer = launch(Dispatchers.Default) {
            start.await()
            for (page in 1..50000) current.commitChat(page, page * 100L, page * 2)
        }
        start.complete(Unit)
        repeat(50000) {
            snapshotDownload(saved, current)
            assertEquals(saved.chatProgress * 100L, saved.chatBytes)
            assertEquals(saved.chatProgress * 2, saved.chatOffsetSeconds)
        }
        writer.join()
        current.commitChat(50001, 5000100L, null)
        pausedDownload(saved, current)
        assertEquals(50001, saved.chatProgress)
        assertEquals(5000100L, saved.chatBytes)
        assertEquals(100000, saved.chatOffsetSeconds)
    }
}
