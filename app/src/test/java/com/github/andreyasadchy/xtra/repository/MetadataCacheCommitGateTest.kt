package com.github.andreyasadchy.xtra.repository

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Test

class MetadataCacheCommitGateTest {

    @Test
    fun staleFetchCannotUndoNewerMutation() = runBlocking {
        val gate = MetadataCacheCommitGate()
        var isUnread = true

        val fetchGeneration = gate.generationAtStart()
        gate.commitMutation { isUnread = false }

        val committed = gate.commitFetch(fetchGeneration) { isUnread = true }

        assertFalse(committed)
        assertFalse(isUnread)
    }
}
