package com.music.bitchord.extensions

/**
 * Fault quarantine for extension runtimes: a runtime that faults
 * (sandbox crash, OOM, failed compile/load) is not recompiled and
 * re-crashed on every search. Consecutive faults back off
 * exponentially; the record is in-memory only, so recovery is
 * defined by three explicit events, each clearing the record in
 * [ExtensionManager]: reinstall/update of the extension, toggling
 * it (or a sub-toggle) back on, and process restart. A successful
 * start also resets the consecutive-fault count.
 *
 * Pure logic with the clock passed in, so the backoff is testable
 * without a runtime.
 */
internal object RuntimeQuarantine {

    data class Record(
        val consecutiveFaults: Int,
        val retryAtMs: Long,
        val reason: String,
    )

    /** First fault waits this long; each consecutive fault doubles it. */
    const val BASE_BACKOFF_MS = 30_000L

    /** Backoff ceiling: a permanently broken extension retries rarely. */
    const val MAX_BACKOFF_MS = 10 * 60_000L

    fun backoffMs(consecutiveFaults: Int): Long {
        if (consecutiveFaults <= 0) return 0L
        val shift = (consecutiveFaults - 1).coerceAtMost(10)
        return minOf(MAX_BACKOFF_MS, BASE_BACKOFF_MS shl shift)
    }

    /** The record after a fault at [nowMs], given the previous one. */
    fun onFault(previous: Record?, reason: String, nowMs: Long): Record {
        // A fault long after the last backoff expired is a fresh
        // first fault, not a continuation of an old streak.
        val stale = previous != null &&
            nowMs > previous.retryAtMs + MAX_BACKOFF_MS
        val faults = if (stale) 1 else (previous?.consecutiveFaults ?: 0) + 1
        return Record(
            consecutiveFaults = faults,
            retryAtMs = nowMs + backoffMs(faults),
            reason = reason,
        )
    }

    fun isQuarantined(record: Record?, nowMs: Long): Boolean =
        record != null && nowMs < record.retryAtMs

    /** Human diagnostic for a quarantined extension, or null. */
    fun diagnostic(record: Record?, nowMs: Long): String? {
        if (!isQuarantined(record, nowMs)) return null
        val leftSec = ((record!!.retryAtMs - nowMs) / 1000L).coerceAtLeast(1L)
        return "quarantined after fault (${record.reason}); " +
            "retry in ${leftSec}s or toggle/reinstall to retry now"
    }
}
