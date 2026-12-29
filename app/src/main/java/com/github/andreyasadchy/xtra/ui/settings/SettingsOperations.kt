package com.github.andreyasadchy.xtra.ui.settings

import com.github.andreyasadchy.xtra.ui.settings.SettingsViewModel.SettingsOperationResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class SettingsOperations {
    // All settings screens share the pending restore directory. A cancelled waiter must never
    // enter the active owner's cleanup path.
    private companion object {
        val lock = Mutex()
    }

    private val pending = Channel<SettingsOperationResult>(Channel.BUFFERED)
    val results = pending.receiveAsFlow()

    fun launch(scope: CoroutineScope, operation: suspend CoroutineScope.() -> SettingsOperationResult) =
        scope.launch(Dispatchers.IO) {
            val result = lock.withLock { operation() }
            pending.send(result)
        }
}
