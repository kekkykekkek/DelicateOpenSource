package dev.delicate.module

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FaultLogTest {
    private val log = FaultLog(windowMs = 5_000L, limit = 3, summaryMs = 10_000L)

    @Test
    fun `a new error is traced once, repeats stay quiet until the summary`() {
        assertEquals(FaultLog.Verdict.TRACE, log.record("m", "NPE@A:1", 0L).verdict)
        assertEquals(FaultLog.Verdict.QUIET, log.record("m", "NPE@A:1", 6_000L).verdict)
        assertEquals(FaultLog.Verdict.QUIET, log.record("m", "NPE@A:1", 9_000L).verdict)

        val summary = log.record("m", "NPE@A:1", 10_000L)
        assertEquals(FaultLog.Verdict.SUMMARY, summary.verdict)
        assertEquals(2, summary.suppressed)

        assertEquals(FaultLog.Verdict.TRACE, log.record("m", "ISE@B:7", 10_001L).verdict)
    }

    @Test
    fun `the limit inside one window switches the owner off`() {
        assertFalse(log.record("m", "x", 0L).switchOff)
        assertFalse(log.record("m", "x", 100L).switchOff)
        assertTrue(log.record("m", "x", 200L).switchOff)
        // The count starts over after a switch-off.
        assertFalse(log.record("m", "x", 300L).switchOff)
    }

    @Test
    fun `errors spread wider than the window never add up`() {
        for (i in 0 until 10) assertFalse(log.record("m", "x", i * 6_000L).switchOff)
    }

    @Test
    fun `owners are counted apart`() {
        log.record("a", "x", 0L)
        log.record("a", "x", 1L)
        assertFalse(log.record("b", "x", 2L).switchOff)
        assertTrue(log.record("a", "x", 3L).switchOff)
    }
}
