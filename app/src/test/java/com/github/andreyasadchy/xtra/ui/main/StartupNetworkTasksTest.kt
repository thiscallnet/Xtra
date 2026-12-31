package com.github.andreyasadchy.xtra.ui.main

import org.junit.Assert.assertEquals
import org.junit.Test

class StartupNetworkTasksTest {
    private val tasks = StartupNetworkTasks()
    private var validated = false

    private fun runTasks(posted: Boolean) = buildList {
        tasks.dispatch(
            restorationPosted = posted,
            hasValidatedNetwork = { add("read"); validated },
            refreshFeed = { recovered -> add(if (recovered) "recover" else "feed") },
            validateSession = { add("session") },
            checkUpdates = { add("update") },
        )
    }

    @Test
    fun startupReadsOnceAndOnlyRunsMaintenanceOnValidatedNetworks() {
        assertEquals(listOf("read"), runTasks(posted = false))
        validated = true
        assertEquals(listOf("read", "recover", "session", "update"), runTasks(posted = false))
        assertEquals(listOf("read", "feed", "session", "update"), runTasks(posted = false))
    }

    @Test
    fun postedRestorationPreservesFeedSignalAndRechecksConnectivity() {
        validated = true
        assertEquals(listOf("feed", "read", "session", "update"), runTasks(posted = true))
        tasks.markOffline()
        validated = false
        assertEquals(listOf("recover", "read"), runTasks(posted = true))
        validated = true
        assertEquals(listOf("recover", "read", "session", "update"), runTasks(posted = true))
    }

    @Test
    fun recoveryDuringStartupIsConsumedOnceEvenIfPostedCallbackRunsLate() {
        tasks.markOffline()
        validated = true
        assertEquals(listOf("read", "recover", "session", "update"), runTasks(posted = false))
        assertEquals(listOf("feed", "read", "session", "update"), runTasks(posted = true))
    }
}
