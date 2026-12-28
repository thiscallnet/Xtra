package com.github.andreyasadchy.xtra.ui.main

import org.junit.Assert.assertEquals
import org.junit.Test

class StartupNetworkTasksTest {
    private var validated = false

    private fun runTasks(posted: Boolean) = buildList {
        dispatchStartupNetworkTasks(
            restorationPosted = posted,
            hasValidatedNetwork = { add("read"); validated },
            onNetworkRestored = { add("feed") },
            validateSession = { add("session") },
            checkUpdates = { add("update") },
        )
    }

    @Test
    fun startupReadsOnceAndOnlyRunsMaintenanceOnValidatedNetworks() {
        assertEquals(listOf("read"), runTasks(posted = false))
        validated = true
        assertEquals(listOf("read", "feed", "session", "update"), runTasks(posted = false))
    }

    @Test
    fun postedRestorationPreservesFeedSignalAndRechecksConnectivity() {
        validated = true
        assertEquals(listOf("feed", "read", "session", "update"), runTasks(posted = true))
        validated = false
        assertEquals(listOf("feed", "read"), runTasks(posted = true))
        validated = true
        assertEquals(listOf("feed", "read", "session", "update"), runTasks(posted = true))
    }
}
