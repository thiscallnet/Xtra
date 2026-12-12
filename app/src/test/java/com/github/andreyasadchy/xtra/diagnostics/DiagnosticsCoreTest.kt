package com.github.andreyasadchy.xtra.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

class DiagnosticsCoreTest {
    @Test
    fun ringIsBoundedAndCorrelationIdsAreUniqueWithConcurrentProducers() {
        val ring = DiagnosticsEntryRing(500)
        val ids = Collections.synchronizedSet(mutableSetOf<String>())
        val idGenerator = DiagnosticsCorrelationIdGenerator()
        val executor = Executors.newFixedThreadPool(8)
        val done = CountDownLatch(800)
        repeat(800) { sequence ->
            executor.execute {
                ring.append(entry(sequence.toLong()))
                ids += idGenerator.next()
                done.countDown()
            }
        }
        assertTrue(done.await(10, java.util.concurrent.TimeUnit.SECONDS))
        executor.shutdownNow()

        assertEquals(500, ring.snapshotNewestFirst().size)
        assertEquals(800, ids.size)
    }

    @Test
    fun formattedExportsRedactAccountContextByDefault() {
        val entry = entry(1).copy(
            fields = listOf(
                DiagnosticsField(DiagnosticsFieldKey.ACCOUNT_ID, "123456"),
                DiagnosticsField(DiagnosticsFieldKey.ACCOUNT_LOGIN, "example_user"),
            ),
        )

        assertFalse(DiagnosticsFormatter.formatEntry(entry).contains("example_user"))
        assertTrue(DiagnosticsFormatter.formatEntry(entry, includeAccountContext = true).contains("example_user"))
    }

    private fun entry(sequence: Long) = DiagnosticsEntry(
        sequence = sequence,
        timestampMs = sequence,
        category = DiagnosticsCategory.GQL,
        severity = DiagnosticsSeverity.INFO,
        transport = DiagnosticsTransport.GQL,
        operation = "test",
        event = "event",
        phase = DiagnosticsPhase.EVENT,
    )
}
