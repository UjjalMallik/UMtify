package com.music.bitchord.ui

import kotlinx.coroutines.CancellationException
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
