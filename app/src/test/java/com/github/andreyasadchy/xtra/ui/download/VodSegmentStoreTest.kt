package com.github.andreyasadchy.xtra.ui.download

import com.github.andreyasadchy.xtra.util.DownloadStorageException
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VodSegmentStoreTest {
    @get:Rule val folder = TemporaryFolder()
    private val receipts get() = File(folder.root, "receipts")
    private val file get() = File(folder.root, "1.ts")
    private val body = byteArrayOf(1, 2, 3, 4)
    private val requests = AtomicInteger()

    private suspend fun save(
        target: File = file,
        source: String = "video/720p/1.ts",
        legacy: Boolean = false,
        publish: (ByteArray) -> Unit = { VodSegmentStore.writeAtomically(target, it) },
        fetch: suspend () -> ByteArray = { requests.incrementAndGet(); body },
    ) = VodSegmentStore(receipts).ensure(
        target.path, source, legacy, { target.takeIf(File::exists)?.inputStream() },
        { publish(it.readBytes()) }, true, folder.root, { it.write(fetch()) },
    )

    @Test
    fun restartReusesOnlyVerifiedSegmentsAndRepairsSameLengthCorruption() = runBlocking {
        file.writeBytes(byteArrayOf(9))
        save()
        save()
        assertEquals(1, requests.get())
        file.writeBytes(body.reversedArray())
        save(legacy = true)
        assertArrayEquals(body, file.readBytes())
        file.delete()
        save()
        assertEquals(3, requests.get())
        assertFalse(folder.root.listFiles()!!.any { it.name.endsWith(".part") })
    }

    @Test
    fun concurrentTransfersStreamLargeTracksThroughBoundedBuffers() = runBlocking {
        val store = VodSegmentStore(receipts)
        val chunk = ByteArray(64 * 1024) { it.toByte() }
        val count = 128
        List(10) { i ->
            async(Dispatchers.IO) {
                val target = File(folder.root, "$i.ts")
                store.ensure(target.path, "$i", false, { target.inputStream() },
                    { java.nio.file.Files.move(it.toPath(), target.toPath()) }, true, folder.root,
                ) { output -> repeat(count) { output.write(chunk) } }
                assertEquals(count * chunk.size.toLong(), target.length())
            }
        }.forEach { it.await() }
    }

    @Test
    fun restartReclaimsOnlyTheDestinationsAbandonedStage() = runBlocking {
        save()
        val key = receipts.walkTopDown().single { it.isFile }.name
        val abandoned = folder.newFile(".xtra-vod-$key.part").apply { writeText("partial") }
        val unrelated = folder.newFile(".vod-other.part").apply { writeText("keep") }
        save()
        assertFalse(abandoned.exists())
        assertEquals("keep", unrelated.readText())
        assertEquals(1, requests.get())
    }

    @Test
    fun concurrentOverlappingJobsFetchOnce() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val jobs = List(12) {
            async(Dispatchers.IO) {
                save { requests.incrementAndGet(); gate.await(); body }
            }
        }
        gate.complete(Unit)
        jobs.forEach { it.await() }
        assertEquals(1, requests.get())
    }

    @Test
    fun cancellationLeavesEarlierSuccessReusableAndReleasesWriter() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val later = File(folder.root, "2.ts")
        val job = launch {
            DownloadIo.forEachParallelOrdered(listOf(file, later), 2, fetch = { target ->
                if (target == file) save { started.await(); awaitCancellation() }
                else {
                    save(later, "video/720p/2.ts")
                    started.complete(Unit)
                }
            }, consume = { _, _ -> error("Cannot advance past an incomplete track") })
        }
        withTimeout(5_000) { started.await(); job.cancelAndJoin() }
        assertFalse(file.exists())
        save()
        save(later, "video/720p/2.ts")
        assertEquals(2, requests.get())
    }

    @Test
    fun shortProviderWriteAndEmptyDownloadNeverCountAsComplete() = runBlocking {
        assertEquals(true, runCatching { save(legacy = true, publish = { file.writeBytes(it.take(1).toByteArray()) }) }
            .exceptionOrNull() is DownloadStorageException)
        assertEquals(true, runCatching { save(legacy = true) { byteArrayOf() } }.exceptionOrNull() is IOException)
        save(legacy = true)
        assertArrayEquals(body, file.readBytes())
        assertEquals(2, requests.get())
    }

    @Test
    fun conflictingRenditionCannotOverwriteVerifiedOutput() = runBlocking {
        save()
        assertEquals(true, runCatching { save(source = "video/480p/1.ts") }.exceptionOrNull() is DownloadStorageException)
        assertEquals(1, requests.get())
        VodSegmentStore(receipts).forget(file.path)
        file.delete()
        save(source = "video/480p/1.ts")
        assertEquals(2, requests.get())
    }

    @Test
    fun legacyCheckpointPreservesNonemptyPrefixButNeverTrustsAnEmptyPlaceholder() = runBlocking {
        file.writeBytes(body)
        save(legacy = true)
        assertEquals(0, requests.get())
        file.writeBytes(byteArrayOf())
        save(legacy = true)
        assertEquals(1, requests.get())
    }
}
