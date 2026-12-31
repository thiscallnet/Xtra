package com.github.andreyasadchy.xtra.ui.main

/** Retain a disconnect across the startup delay and activity recreation. */
internal class StartupNetworkTasks {
    private var recoveryPending = false

    fun markOffline() {
        recoveryPending = true
    }

    fun dispatch(
        restorationPosted: Boolean,
        hasValidatedNetwork: () -> Boolean,
        refreshFeed: (Boolean) -> Unit,
        validateSession: () -> Unit,
        checkUpdates: () -> Unit,
    ) {
        // A posted transition already observed connectivity. Deliver it before
        // rechecking the network for maintenance, even if it flapped again.
        if (restorationPosted) refreshFeed(consumeRecovery())
        if (!hasValidatedNetwork()) {
            markOffline()
            return
        }
        if (!restorationPosted) refreshFeed(consumeRecovery())
        validateSession()
        checkUpdates()
    }

    private fun consumeRecovery(): Boolean {
        val pending = recoveryPending
        recoveryPending = false
        return pending
    }
}
