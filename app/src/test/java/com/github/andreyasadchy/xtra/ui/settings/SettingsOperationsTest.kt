package com.github.andreyasadchy.xtra.ui.settings

import com.github.andreyasadchy.xtra.ui.settings.SettingsViewModel.SettingsOperationResult.BackupCompleted
import com.github.andreyasadchy.xtra.ui.settings.SettingsViewModel.SettingsOperationResult.Failed
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsOperationsTest {
    @Test
    fun resultsSurviveCollectorAbsenceAndAreConsumedOnce() = runBlocking {
        withTimeout(5000) {
            val screen = SettingsOperations()
            val failure = Failed("backup", "provider failed")
            screen.launch(this) { failure }.join()
            assertEquals(failure, screen.results.first())
            screen.launch(this) { BackupCompleted }.join()
            assertEquals(BackupCompleted, screen.results.first())
        }
    }

    @Test
    fun cancellingWaiterCannotEnterCleanupAndCancellingOwnerReleasesLock() = runBlocking {
        withTimeout(5000) {
            val started = CompletableDeferred<Unit>()
            val other = SettingsOperations()
            val owner = SettingsOperations().launch(this) {
                started.complete(Unit)
                kotlinx.coroutines.awaitCancellation()
            }
            started.await()
            val waiter = other.launch(this) { error("concurrent operation") }
            waiter.cancelAndJoin()
            val next = other.launch(this) {
                check(owner.isCancelled)
                BackupCompleted
            }
            owner.cancelAndJoin()
            next.join()
            assertEquals(BackupCompleted, other.results.first())
        }
    }
}
