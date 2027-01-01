package com.music.bitchord.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The rules that keep Home pull-to-refresh from hanging: every network leg
 * gets a strict per-request budget, and the refreshing flag is reset in a
 * `finally` — an exception or cancellation can never leave the indicator
 * spinning (which also used to block every future refresh via the
 * already-refreshing guard).
 */
object HomeRefreshPolicy {

    /** Per-request budget for a Home leg (feed, Recents, each supplement). */
    const val REQUEST_TIMEOUT_MS = 6_000L

    /** Smart shelves refresh off the indicator's path, with their own cap. */
    const val SMART_SHELF_TIMEOUT_MS = 20_000L

    /** Whole Library page budget; snapshot shelves stay up on timeout. */
    const val LIBRARY_TIMEOUT_MS = 8_000L

    /**
     * Runs [block] with a [timeoutMs] budget. Returns null on timeout or
     * failure — a slow leg is dropped, never waited on — while cancellation
     * of the caller still propagates.
     */
    suspend fun <T> timed(timeoutMs: Long = REQUEST_TIMEOUT_MS, block: suspend () -> T): T? =
        try {
            withTimeoutOrNull(timeoutMs) { block() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            null
        }

    /**
     * Hard cap on how long the pull indicator may stay up. Content
     * legs publish progressively and keep running past it; only the
     * indicator is bounded. A leg stuck in non-cooperative blocking
     * IO ignores its per-request timeout cancellation, and the
     * indicator used to wait for exactly that leg — spinning at the
     * top for tens of seconds, then clearing "later" on its own.
     */
    const val INDICATOR_BUDGET_MS = 4_000L

    /**
     * [runRefreshing] with the indicator released after
     * [INDICATOR_BUDGET_MS] even when [block] is still running.
     * The block runs in [scope] (not as a child of the wait), so
     * past the budget it keeps going and its progressive publishes
     * still land; only the indicator stops waiting. Cancelling
     * instead would kill a slow-but-alive feed leg at 4s and the
     * refresh would silently do nothing on a struggling link.
     */
    suspend fun runRefreshingBounded(
        scope: CoroutineScope,
        setRefreshing: (Boolean) -> Unit,
        budgetMs: Long = INDICATOR_BUDGET_MS,
        block: suspend () -> Unit,
    ) {
        setRefreshing(true)
        try {
            val job = scope.async { block() }
            withTimeoutOrNull(budgetMs) { job.await() }
        } finally {
            setRefreshing(false)
        }
    }

    /** Runs [block] with the refreshing flag held, always released. */
    suspend fun runRefreshing(setRefreshing: (Boolean) -> Unit, block: suspend () -> Unit) {
        setRefreshing(true)
        try {
            block()
        } finally {
            setRefreshing(false)
        }
    }
}
