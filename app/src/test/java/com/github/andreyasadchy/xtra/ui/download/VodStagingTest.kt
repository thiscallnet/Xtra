package com.github.andreyasadchy.xtra.ui.download

import com.github.andreyasadchy.xtra.model.ui.DownloadProgress
import com.github.andreyasadchy.xtra.model.ui.OfflineVideo
import com.github.andreyasadchy.xtra.util.m3u8.MediaPlaylist
import com.github.andreyasadchy.xtra.util.m3u8.Segment
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit

class VodStagingTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun processDeathReleasesOnlyTheAbandonedBatch() {
        val root = folder.root
        val unrelated = File(root, "vod-unrelated.part").apply { writeText("keep") }
        val classpath = listOf(VodWriterProcess::class.java, VodStaging::class.java, Unit::class.java,
            CompletableDeferred::class.java).map { File(it.protectionDomain.codeSource.location.toURI()) }
            .distinct().joinToString(File.pathSeparator)
        val java = File(System.getProperty("java.home"), if (File.separator == "\\") "bin/java.exe" else "bin/java")
        val process = ProcessBuilder(java.path, "-cp", classpath, VodWriterProcess::class.java.name, root.path)
            .redirectErrorStream(true).start()
        try {
            val reader = process.inputStream.bufferedReader()
            val ready = reader.readLine()
            assertEquals("ready", ready)
            val dir = File(root, "vod-staging-v1/batch-0")
            val keep = File(dir, "unrelated.part").apply { writeText("keep") }
            val part = dir.listFiles()!!.single { it.name.startsWith("vod-") }
            VodStaging(root).reclaim()
            assertEquals("partial", part.readText())
            process.outputStream.close()
            assertTrue(process.waitFor(10, TimeUnit.SECONDS))
            assertEquals(0, process.exitValue())
            assertTrue(part.exists())
            VodStaging(root).reclaim()
            assertFalse(part.exists())
            assertEquals("keep", keep.readText())
            assertEquals("keep", unrelated.readText())
        } finally {
            process.destroyForcibly()
        }
    }

    @Test fun simultaneousBatchesSurviveReclaimAndCleanUpOnCancellation() = runBlocking {
        val parent = folder.root
        val batches = listOf(false, true).map { ordered ->
            val started = CompletableDeferred<File>()
            val job = launch {
                VodStaging(parent).withBatch { dir ->
                    val transfer = VodSegmentTransfer(dir) { _, output ->
                        output.write(1)
                        started.complete(dir)
                        awaitCancellation()
                    }
                    if (ordered) transfer.appendOrdered(listOf("a", "b"), { error("publish") }) { error("commit") }
                    else transfer.write("a") { error("publish") }
                }
            }
            job to withTimeout(5000) { started.await() }
        }
        fun File.parts() = listFiles()!!.filter { it.extension == "part" }
        assertTrue(batches.first().second != batches.last().second)
        VodStaging(parent).reclaim()
        assertTrue(batches.all { it.second.parts().isNotEmpty() })
        batches.first().first.cancelAndJoin()
        assertTrue(batches.first().second.parts().isEmpty())
        assertTrue(batches.last().second.parts().isNotEmpty())
        batches.last().first.cancelAndJoin()
        assertTrue(batches.last().second.parts().isEmpty())
    }

    @Test fun pauseDuringFirstPersistenceKeepsBothSegmentCounts() = runBlocking {
        val video = OfflineVideo()
        val progress = DownloadProgress(1)
        val selected = MediaPlaylist(10, emptyList(), null, listOf(
            Segment("a.ts", 10f, null, null), Segment("b.ts", 10f, null, null),
        ), true)
        val saving = CompletableDeferred<Unit>()
        val job = launch {
            prepareVodCheckpoint(video, progress, selected, 0, 20000) {
                saving.complete(Unit)
                awaitCancellation()
            }
        }
        withTimeout(5000) { saving.await() }
        job.cancel()
        val paused = pausedDownload(video, progress)
        job.join()
        assertEquals(2, paused.maxProgress)
        assertEquals(2, progress.maxProgress)
        assertFalse(verifyVodManifest(paused, selected, 0, 20000))
    }
}

// Exit without running finally blocks, as when Android kills a background writer.
object VodWriterProcess {
    @JvmStatic fun main(args: Array<String>) {
        runBlocking {
            VodStaging(File(args.single())).withBatch { dir ->
                VodSegmentTransfer(dir) { _, output ->
                    output.write("partial".toByteArray())
                    println("ready")
                    System.`in`.read()
                    Runtime.getRuntime().halt(0)
                }.write("a") { error("publish") }
            }
        }
    }
}
