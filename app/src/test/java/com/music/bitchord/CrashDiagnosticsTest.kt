package com.music.bitchord

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure halves of the crash diagnostics (Honor audit P1-1): the report
 * shape the uncaught handler persists, the exit-reason naming that
 * separates ANR from Java/native crash, and the replace-only-if-newer
 * rule for the persisted previous-exit record.
 */
class CrashDiagnosticsTest {

    @Test
    fun `exit reasons that discriminate the Honor report are named`() {
        assertEquals("REASON_ANR", CrashDiagnostics.exitReasonLabel(6))
        assertEquals("REASON_CRASH", CrashDiagnostics.exitReasonLabel(4))
        assertEquals("REASON_CRASH_NATIVE", CrashDiagnostics.exitReasonLabel(5))
        assertEquals("REASON_LOW_MEMORY", CrashDiagnostics.exitReasonLabel(3))
        assertEquals("REASON_USER_REQUESTED", CrashDiagnostics.exitReasonLabel(10))
        // Unknown future codes stay numeric rather than being guessed.
        assertEquals("REASON_99", CrashDiagnostics.exitReasonLabel(99))
    }

    @Test
    fun `only a strictly newer exit replaces the persisted record`() {
        assertTrue(CrashDiagnostics.shouldRecordExit(null, 1_000L))
        assertTrue(CrashDiagnostics.shouldRecordExit(1_000L, 2_000L))
        assertFalse(CrashDiagnostics.shouldRecordExit(2_000L, 2_000L))
        assertFalse(CrashDiagnostics.shouldRecordExit(2_000L, 1_000L))
        assertFalse(CrashDiagnostics.shouldRecordExit(null, 0L))
    }

    @Test
    fun `crash report carries timestamp thread stack and log tail`() {
        val report = CrashDiagnostics.formatCrashReport(
            threadName = "main",
            error = IllegalStateException("boom"),
            trackLogTail = listOf("12:00:00.000 I first play", "12:00:01.000 W degraded"),
            timestampMs = 1_700_000_000_000L,
        )
        assertTrue(report.startsWith("timestampMs=1700000000000\n"))
        assertTrue(report.contains("thread=main"))
        assertTrue(report.contains("error=java.lang.IllegalStateException: boom"))
        assertTrue(report.contains("CrashDiagnosticsTest"))
        assertTrue(report.contains("--- TrackLog tail (2 lines) ---"))
        assertTrue(report.contains("first play"))
    }

    @Test
    fun `exit report first line is the parseable timestamp`() {
        val report = CrashDiagnostics.formatExitReport(
            reason = 6,
            status = 0,
            timestampMs = 1_700_000_000_000L,
            description = "Input dispatching timed out",
            importance = 100,
            pssKb = 123_456L,
            rssKb = 234_567L,
            trace = "main thread stack",
        )
        // capturePreviousExit parses exactly this prefix back.
        assertEquals(
            1_700_000_000_000L,
            report.lineSequence().first().substringAfter("timestampMs=").toLong(),
        )
        assertTrue(report.contains("reason=REASON_ANR (6)"))
        assertTrue(report.contains("description=Input dispatching timed out"))
        assertTrue(report.contains("main thread stack"))
    }

    @Test
    fun `truncation keeps the head and names the loss`() {
        val text = "a".repeat(100)
        assertEquals(text, CrashDiagnostics.truncateReport(text, 100))
        val truncated = CrashDiagnostics.truncateReport(text, 10)
        assertTrue(truncated.startsWith("a".repeat(10)))
        assertTrue(truncated.contains("truncated 90 chars"))
    }
}
