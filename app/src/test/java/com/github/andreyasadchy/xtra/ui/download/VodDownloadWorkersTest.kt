package com.github.andreyasadchy.xtra.ui.download

import com.github.andreyasadchy.xtra.model.ui.DownloadProgress
import com.github.andreyasadchy.xtra.model.ui.OfflineVideo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class VodDownloadWorkersTest {
    @Test fun stopAndImmediateStartWaitForAppendAndPersistence() = exercise(DownloadWorkers.Stop.STOP)

    @Test fun pauseAndImmediateResumeWaitForAppendAndPersistence() = exercise(DownloadWorkers.Stop.PAUSE)

    @Test fun failedPauseDropsQueuedRestartAndReleasesWorker() = runBlocking {
        var starts = 0
        val entered = CompletableDeferred<Unit>()
        val restarted = CompletableDeferred<Unit>()
        val failed = CompletableDeferred<Exception>()
        val finished = CompletableDeferred<Unit>()
        val workers = DownloadWorkers(this, write = {
            if (++starts == 1) {
                entered.complete(Unit)
                kotlinx.coroutines.awaitCancellation()
            }
            restarted.complete(Unit)
        }, checkpoint = {
            throw java.io.IOException("storage full")
        }, finished = { _, _, idle ->
            assertTrue(idle)
            finished.complete(Unit)
        }, checkpointFailed = { failed.complete(it) })
        withTimeout(5000) {
            workers.start(1)
            entered.await()
            workers.stop(1, DownloadWorkers.Stop.PAUSE)
            workers.start(1)
            finished.await()
            assertEquals("storage full", failed.await().message)
            assertEquals(1, starts)
            workers.start(1)
            restarted.await()
        }
        assertEquals(2, starts)
    }

    private fun exercise(stop: DownloadWorkers.Stop) = runBlocking {
        val dir = java.nio.file.Files.createTempDirectory("worker").toFile()
        val destination = File(dir, "output")
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val saving = CompletableDeferred<Unit>()
        val persisted = CompletableDeferred<Unit>()
        val done = CompletableDeferred<Unit>()
        val saved = OfflineVideo(maxProgress = 2)
        val progress = DownloadProgress(id = 1, maxProgress = 2)
        val transfer = VodSegmentTransfer(dir) { uri, output -> output.write(uri.toByteArray()) }
        var starts = 0
        val workers = DownloadWorkers(this, write = {
            starts++
            if (starts == 2) {
                assertTrue(persisted.isCompleted)
                assertEquals(1, saved.progress)
                assertEquals(3L, saved.bytes)
            }
            withContext(Dispatchers.IO) {
                transfer.appendOrdered(listOf("one", "two").drop(saved.progress), open = {
                    object : ByteArrayOutputStream() {
                        override fun close() {
                            destination.appendBytes(toByteArray())
                            if (entered.complete(Unit)) assertTrue(release.await(10, TimeUnit.SECONDS))
                        }
                    }
                }, committed = { progress.commitSegment(it) })
            }
        }, checkpoint = {
            pausedDownload(saved, progress)
            saving.complete(Unit)
            persisted.await()
        }, finished = { _, _, idle -> if (idle) done.complete(Unit) }, checkpointFailed = { throw it })
        try {
            withTimeout(15000) {
                workers.start(1)
                entered.await()
                workers.stop(1, stop)
                workers.start(1)
                assertFalse(saving.isCompleted)
                release.countDown()
                saving.await()
                workers.start(1)
                assertEquals(1, starts)
                persisted.complete(Unit)
                done.await()
                assertEquals(2, starts)
                assertEquals("onetwo", destination.readText())
            }
        } finally {
            release.countDown()
            persisted.complete(Unit)
            destination.delete()
            dir.delete()
        }
    }
}
