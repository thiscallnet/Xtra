package com.github.andreyasadchy.xtra.util

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.ui.settings.SettingsBackup
import com.github.andreyasadchy.xtra.ui.settings.SettingsRestoreCoordinator
import java.io.File
import java.io.IOException
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DatabaseRestoreRecoveryTest {
    private val roots = mutableListOf<File>()

    @After
    fun cleanup() {
        roots.forEach(File::deleteRecursively)
    }

    @Test
    fun crashAfterOldRenameRollsBackEverySelectedFile() {
        val context = isolatedContext()
        val database = databaseFile(context)
        val preferences = preferencesFile(context)
        database.writeText("old database")
        preferences.writeText("old preferences")
        prepareSwap(context, "new database", "new preferences")

        assertTrue(database.renameTo(File(database.path + ".restore-old")))
        assertTrue(preferences.renameTo(File(preferences.path + ".restore-old")))

        DatabaseRestoreRecovery.recoverBeforeDatabaseOpen(context)

        assertEquals("old database", database.readText())
        assertEquals("old preferences", preferences.readText())
        assertFalse(DatabaseRestoreRecovery.hasPendingRestore(context))
    }

    @Test
    fun crashDuringNewRenameRollsBackTheAlreadyInstalledFileToo() {
        val context = isolatedContext()
        val database = databaseFile(context)
        val preferences = preferencesFile(context)
        database.writeText("old database")
        preferences.writeText("old preferences")
        prepareSwap(context, "new database", "new preferences")

        val oldDatabase = File(database.path + ".restore-old")
        val oldPreferences = File(preferences.path + ".restore-old")
        assertTrue(database.renameTo(oldDatabase))
        assertTrue(preferences.renameTo(oldPreferences))
        assertTrue(File(database.path + ".restore-new").renameTo(database))

        DatabaseRestoreRecovery.recoverBeforeDatabaseOpen(context)

        assertEquals("old database", database.readText())
        assertEquals("old preferences", preferences.readText())
        assertFalse(DatabaseRestoreRecovery.hasPendingRestore(context))
    }

    @Test
    fun installedSwapSurvivesStartupValidationUntilComplete() {
        val context = isolatedContext()
        val database = databaseFile(context)
        val preferences = preferencesFile(context)
        database.writeText("old database")
        preferences.writeText("old preferences")
        prepareSwap(context, "new database", "new preferences")

        assertTrue(database.renameTo(File(database.path + ".restore-old")))
        assertTrue(preferences.renameTo(File(preferences.path + ".restore-old")))
        assertTrue(File(database.path + ".restore-new").renameTo(database))
        assertTrue(File(preferences.path + ".restore-new").renameTo(preferences))
        DatabaseRestoreRecovery.markSwapping(context)
        DatabaseRestoreRecovery.markInstalled(context)

        DatabaseRestoreRecovery.recoverBeforeDatabaseOpen(context)

        assertEquals("new database", database.readText())
        assertEquals("new preferences", preferences.readText())
        assertTrue(DatabaseRestoreRecovery.hasPendingRestore(context))

        DatabaseRestoreRecovery.complete(context)
        assertFalse(DatabaseRestoreRecovery.hasPendingRestore(context))
        assertEquals("new database", database.readText())
        assertEquals("new preferences", preferences.readText())
    }

    @Test
    fun stateLessMixedSwapRollsBackInsteadOfCommittingPartialRestore() {
        val context = isolatedContext()
        val database = databaseFile(context)
        val preferences = preferencesFile(context)
        database.writeText("old database")
        preferences.writeText("old preferences")
        prepareSwap(context, "new database", "new preferences")

        assertTrue(database.renameTo(File(database.path + ".restore-old")))
        assertTrue(preferences.renameTo(File(preferences.path + ".restore-old")))
        assertTrue(File(database.path + ".restore-new").renameTo(database))
        File(database.path + ".restore-state").delete()
        File(database.path + ".restore-swapping").delete()

        DatabaseRestoreRecovery.recoverBeforeDatabaseOpen(context)

        assertEquals("old database", database.readText())
        assertEquals("old preferences", preferences.readText())
        assertFalse(DatabaseRestoreRecovery.hasPendingRestore(context))
    }

    @Test
    fun movedDatabaseInstallsAndRollsBack() {
        val context = isolatedContext()
        val live = databaseFile(context).apply { writeText("original") }
        val source = temporaryDatabase(context)
        SQLiteDatabase.openOrCreateDatabase(source, null).use { it.version = 17 }
        val expected = source.readBytes()
        stage(context, source)
        assertFalse(source.exists())
        assertTrue(SettingsRestoreCoordinator.hasPending(context))
        assertEquals("original", live.readText())
        assertTrue(SettingsRestoreCoordinator.installPendingDatabase(context))
        assertTrue(expected.contentEquals(live.readBytes()))
        SQLiteDatabase.openDatabase(live.path, null, SQLiteDatabase.OPEN_READONLY).use {
            assertEquals(17, it.version)
        }
        DatabaseRestoreRecovery.rollback(context)
        assertEquals("original", live.readText())
        assertFalse(DatabaseRestoreRecovery.hasPendingRestore(context))
    }

    @Test
    fun failedRenameCopiesAndPreservesSource() {
        val context = isolatedContext()
        val source = object : File(temporaryDatabase(context).path) {
            var attempted = false
            override fun renameTo(dest: File): Boolean {
                attempted = true
                return false
            }
        }
        source.writeText("candidate")
        stage(context, source)
        assertTrue(source.attempted)
        assertEquals("candidate", source.readText())
        assertTrue(SettingsRestoreCoordinator.installPendingDatabase(context))
        assertEquals("candidate", databaseFile(context).readText())
    }

    @Test
    fun nonTemporarySourceIsCopied() {
        val context = isolatedContext()
        val source = File(context.cacheDir, "keep.db").apply { writeText("keep") }
        stage(context, source)
        assertEquals("keep", source.readText())
        assertTrue(SettingsRestoreCoordinator.installPendingDatabase(context))
        assertEquals("keep", databaseFile(context).readText())
    }

    @Test
    fun incompleteStagingNeverInstalls() {
        val context = isolatedContext()
        val live = databaseFile(context).apply { writeText("original") }
        val source = temporaryDatabase(context).apply { writeText("candidate") }
        stage(context, source)
        // Recreate the state immediately before the final manifest rename.
        val pending = File(context.noBackupFilesDir, "settings-restore-pending")
        assertTrue(File(pending, "pending.json").renameTo(File(pending, "pending.json.tmp")))
        assertFalse(SettingsRestoreCoordinator.hasPending(context))
        assertFalse(SettingsRestoreCoordinator.installPendingDatabase(context))
        assertFalse(pending.exists())
        assertEquals("original", live.readText())
    }

    @Test
    fun lowSpaceAfterMoveDoesNotPublish() {
        val context = isolatedContext()
        val live = databaseFile(context).apply { writeText("original") }
        val source = temporaryDatabase(context).apply { writeText("candidate") }
        val history = object : File(context.cacheDir, "history.json") {
            override fun exists(): Boolean = throw IOException("ENOSPC")
        }
        try {
            stage(context, source, history)
            throw AssertionError("Expected simulated storage failure")
        } catch (error: IOException) {
            assertEquals("ENOSPC", error.message)
        }
        assertFalse(source.exists())
        assertFalse(SettingsRestoreCoordinator.hasPending(context))
        assertFalse(File(context.noBackupFilesDir, "settings-restore-pending").exists())
        assertEquals("original", live.readText())
    }

    private fun temporaryDatabase(context: Context): File {
        val directory = File(context.cacheDir, "settings-restore-test").apply { mkdirs() }
        return File(directory, SettingsBackup.DATABASE_ENTRY)
    }

    private fun stage(context: Context, source: File, history: File? = null) {
        SettingsRestoreCoordinator.stage(
            context = context,
            settings = null,
            settingsSchemaVersion = 0,
            temporaryDatabase = source,
            proxy = null,
            streamStarts = history,
        )
    }

    private fun prepareSwap(context: Context, databaseText: String, preferencesText: String) {
        val database = databaseFile(context)
        val preferences = preferencesFile(context)
        DatabaseRestoreRecovery.begin(
            context,
            databaseSelected = true,
            databaseExisted = database.exists(),
            preferencesSelected = true,
            preferencesExisted = preferences.exists(),
        )
        File(database.path + ".restore-new").writeText(databaseText)
        File(preferences.path + ".restore-new").writeText(preferencesText)
        DatabaseRestoreRecovery.markSwapping(context)
    }

    private fun isolatedContext(): Context {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(base.cacheDir, "restore-recovery-${UUID.randomUUID()}").apply { mkdirs() }
        roots += root
        return IsolatedContext(base, root)
    }

    private fun databaseFile(context: Context) = context.getDatabasePath("database")

    private fun preferencesFile(context: Context) = File(
        context.applicationInfo.dataDir,
        "shared_prefs/${context.packageName}_preferences.xml",
    ).apply { parentFile?.mkdirs() }

    private class IsolatedContext(base: Context, private val root: File) : ContextWrapper(base) {
        override fun getCacheDir(): File = File(root, "cache").apply { mkdirs() }

        override fun getNoBackupFilesDir(): File = File(root, "no_backup").apply { mkdirs() }

        override fun getDatabasePath(name: String): File = File(root, "databases/$name").apply {
            parentFile?.mkdirs()
        }

        override fun getApplicationInfo(): ApplicationInfo = ApplicationInfo().apply {
            dataDir = File(root, "data").apply { mkdirs() }.path
        }

        override fun getPackageName(): String = "restore.recovery.test"
    }
}
