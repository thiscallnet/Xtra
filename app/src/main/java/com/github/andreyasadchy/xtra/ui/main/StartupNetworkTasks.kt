package com.github.andreyasadchy.xtra.ui.main

internal inline fun dispatchStartupNetworkTasks(
    restorationPosted: Boolean,
    hasValidatedNetwork: () -> Boolean,
    onNetworkRestored: () -> Unit,
    validateSession: () -> Unit,
    checkUpdates: () -> Unit,
) {
    // A posted restoration already observed a transition. Preserve its feed signal even
    // if connectivity changed before the callback ran, then recheck for maintenance.
    if (restorationPosted) onNetworkRestored()
    if (!hasValidatedNetwork()) return
    if (!restorationPosted) onNetworkRestored()
    validateSession()
    checkUpdates()
}
