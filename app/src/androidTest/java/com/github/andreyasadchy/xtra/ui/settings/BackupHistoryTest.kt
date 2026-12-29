package com.github.andreyasadchy.xtra.ui.settings

import android.util.Log
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.repeatOnLifecycle
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.model.ChannelStreamStart
import com.github.andreyasadchy.xtra.repository.StreamStartsBackup
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlin.system.measureNanoTime
import org.junit.Assert.assertEquals
import org.junit.Test

class BackupHistoryTest {
    @Test
    fun preparationFailurePreservesArchiveAndValidExportRoundTrips() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.cacheDir, "live-clips/backup-${java.util.UUID.randomUUID()}")
        check(directory.mkdirs())
        try {
            val archive = File(directory, "backup.zip").apply { writeText("original".repeat(1024)) }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", archive)
            val database = File(directory, "source.db")
            val history = File(directory, "history.json")
            val starts = listOf(ChannelStreamStart("123", 60000))
            StreamStartsBackup.write(history, starts)
            val values = mapOf("columns" to 3)
            fun export() = SettingsBackup.writeArchive(
                openOutput = { requireNotNull(context.contentResolver.openOutputStream(uri, "wt")) },
                preferences = values,
                settingsSchemaVersion = 27,
                database = database,
                databaseSchemaVersion = 1,
                streamStarts = history,
            )
            check(runCatching { export() }.isFailure)
            assertEquals("original".repeat(1024), archive.readText())
            database.writeText("database fixture")
            export()
            check(archive.length() in 1L until 8192L)
            val staging = File(directory, "staging").apply { check(mkdir()) }
            val result = archive.inputStream().use { SettingsBackup.extractArchive(it, staging) }
            assertEquals(values, result.preferenceValues)
            assertEquals(database.readText(), result.database?.readText())
            assertEquals(starts, StreamStartsBackup.read(requireNotNull(result.streamStarts)))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun completionWhileStoppedIsDeliveredOnceOnStart() = runBlocking {
        withContext(Dispatchers.Main.immediate) {
            val owner = object : LifecycleOwner {
                override val lifecycle = LifecycleRegistry(this)
            }
            val operations = SettingsOperations()
            val received = mutableListOf<SettingsViewModel.SettingsOperationResult>()
            val collector = launch {
                owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    operations.results.collect { received.add(it) }
                }
            }
            try {
                owner.lifecycle.currentState = Lifecycle.State.STARTED
                owner.lifecycle.currentState = Lifecycle.State.CREATED
                operations.launch(this) { SettingsViewModel.SettingsOperationResult.BackupCompleted }.join()
                check(received.isEmpty())
                owner.lifecycle.currentState = Lifecycle.State.STARTED
                withTimeout(5000) { while (received.isEmpty()) yield() }
                owner.lifecycle.currentState = Lifecycle.State.CREATED
                owner.lifecycle.currentState = Lifecycle.State.STARTED
                yield()
                assertEquals(listOf(SettingsViewModel.SettingsOperationResult.BackupCompleted), received)
            } finally {
                owner.lifecycle.currentState = Lifecycle.State.DESTROYED
                collector.cancelAndJoin()
            }
        }
    }

    @Test
    fun validateAndImportAgree() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("history", ".json", context.cacheDir)
        try {
            val starts = List(10_000) { ChannelStreamStart(it.toString(), 10_000L - it) }
            StreamStartsBackup.write(file, starts)
            assertEquals(starts, StreamStartsBackup.read(file))
            StreamStartsBackup.validate(file)
            repeat(12) { pair ->
                fun read() = measureNanoTime { check(StreamStartsBackup.read(file).size == starts.size) }
                fun validate() = measureNanoTime { StreamStartsBackup.validate(file) }
                val (before, after) = if (pair % 2 == 0) read() to validate() else {
                    val elapsed = validate()
                    read() to elapsed
                }
                Log.i("BackupTiming", "pair=$pair rows=${starts.size} readNs=$before validateNs=$after")
            }
            for (row in listOf("[1]", "[\"bad id\",1]", "[\"id\",0]", "[\"id\",90000000]")) {
                file.writeText("""{"version":1,"starts":[["valid",1],$row]}""")
                check(runCatching { StreamStartsBackup.read(file, 1000) }.isFailure)
                check(runCatching { StreamStartsBackup.validate(file, 1000) }.isFailure)
            }
        } finally {
            file.delete()
        }
    }
}
