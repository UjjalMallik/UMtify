package com.music.bitchord.extensions

import java.util.concurrent.ConcurrentHashMap

/**
 * Per-track lossless outcome cache: the request-volume fix for
 * provider rate limits (Qobuz proxy: "Too many searches from this
 * network 14/min").
 *
 * One picker open used to ask every provider twice (download hook
 * and audio hook each re-walk the same catalogue), and every stream
 * start / upgrade / picker reopen asked again from zero, so a few
 * songs in a row exhausted the per-network search budget and
 * lossless "stopped arriving". The limit is per network/IP, so
 * rotating a device identity would not move it; asking less does.
 *
 * Rules:
 * - A verified lossless answer is reused for [POSITIVE_TTL_MS]
 *   (signed URLs age; the picker/stream/upgrade for the same track
 *   inside that window share one ask).
 * - A clean none / lossy-only answer is reused briefly
 *   ([NEGATIVE_TTL_MS]) so reopening the picker does not re-spend
 *   the budget, but a later explicit ask still re-queries.
 * - A rate-limit (429) answer benches that extension for
 *   [RATE_LIMIT_TTL_MS] with the exact reason kept: during the
 *   bench no request is sent at all, and diagnostics say so with
 *   the remaining wait instead of a fresh 429 wall per song.
 * - Timeout/error answers are never cached: they may be transient
 *   and the next ask must be free to succeed.
 */
internal object LosslessQueryPolicy {
    const val POSITIVE_TTL_MS = 5 * 60_000L
    const val NEGATIVE_TTL_MS = 45_000L
    const val RATE_LIMIT_TTL_MS = 90_000L
    private const val MAX_ENTRIES = 128

    enum class Kind { POSITIVE, NEGATIVE, RATE_LIMITED, UNCACHEABLE }

    fun classify(hasLossless: Boolean, hasAny: Boolean, reason: String?): Kind {
        val text = reason.orEmpty().lowercase()
        return when {
            // A lossless answer whose diagnostic mentions a
            // 429 lane is still a positive answer: caching it
            // as rate-limited threw away the FLAC and made
            // the next ask spend another search. The bench
            // (noteRateLimit) still guards future asks.
            hasLossless -> Kind.POSITIVE
            "429" in text || "too many" in text || "rate limit" in text ||
                "rate-limit" in text -> Kind.RATE_LIMITED
            // A timeout/error beside a lossy answer still means the
            // lossless leg never answered; caching it as a settled
            // negative would hide the retry that could succeed.
            "timeout" in text || "error" in text -> Kind.UNCACHEABLE
            hasAny -> Kind.NEGATIVE
            reason == null -> Kind.NEGATIVE
            text.startsWith("none") -> Kind.NEGATIVE
            else -> Kind.UNCACHEABLE
        }
    }

    fun ttlMs(kind: Kind): Long = when (kind) {
        Kind.POSITIVE -> POSITIVE_TTL_MS
        Kind.NEGATIVE -> NEGATIVE_TTL_MS
        Kind.RATE_LIMITED -> RATE_LIMIT_TTL_MS
        Kind.UNCACHEABLE -> 0L
    }

    /** Bounded store; oldest entries drop first past [MAX_ENTRIES]. */
    class Store<T> {
        private data class Entry<T>(val value: T, val kind: Kind, val atMs: Long)

        private val entries = ConcurrentHashMap<String, Entry<T>>()

        fun get(key: String, nowMs: Long): Pair<T, Kind>? {
            val entry = entries[key] ?: return null
            if (nowMs - entry.atMs >= ttlMs(entry.kind)) {
                entries.remove(key, entry)
                return null
            }
            return entry.value to entry.kind
        }

        fun remainingMs(key: String, nowMs: Long): Long {
            val entry = entries[key] ?: return 0L
            return (ttlMs(entry.kind) - (nowMs - entry.atMs)).coerceAtLeast(0L)
        }

        fun put(key: String, value: T, kind: Kind, nowMs: Long) {
            if (kind == Kind.UNCACHEABLE) return
            entries[key] = Entry(value, kind, nowMs)
            if (entries.size > MAX_ENTRIES) {
                entries.entries.sortedBy { it.value.atMs }
                    .take(entries.size - MAX_ENTRIES)
                    .forEach { entries.remove(it.key, it.value) }
            }
        }

        fun remove(key: String) {
            entries.remove(key)
        }

        fun clear() = entries.clear()
    }
}
