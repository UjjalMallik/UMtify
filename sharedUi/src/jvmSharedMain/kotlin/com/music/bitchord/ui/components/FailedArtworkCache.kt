package com.music.bitchord.ui.components

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * In-memory cache of image URLs that failed to load (e.g. 404s, offline
 * misses, broken links). While a URL is fresh here, renders skip straight
 * to the next artwork candidate (or the default tile) instead of retrying
 * through Coil and blinking.
 *
 * A failure is not a verdict forever: most are a tunnel, a captive portal
 * or a rendition that did not exist *yet*, and latching them for the whole
 * session left rows blank long after the network came back. Entries expire
 * after [TTL_MS], and [clear] is called when connectivity returns, so a
 * cover that failed offline is retried online. A genuinely dead URL simply
 * fails once more per TTL window and is re-marked.
 */
object FailedArtworkCache {
    private val failedAtMs = ConcurrentHashMap<String, Long>()

    private val _revision = MutableStateFlow(0)

    /**
     * Bumped when a failure is marked or cleared, so artwork resolvers
     * collecting it re-resolve and advance to the next candidate instead
     * of leaving the failed URL on screen until some unrelated recompose.
     */
    val revision: StateFlow<Int> = _revision.asStateFlow()

    /** How long a failure suppresses retries. */
    const val TTL_MS = 15L * 60 * 1000

    fun isLocal(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val clean = url.trim()
        return clean.startsWith("file://") || clean.startsWith("/") ||
            clean.startsWith("local_art://") || clean.startsWith("content://")
    }

    fun markFailed(url: String?, nowMs: Long = System.currentTimeMillis()) {
        if (!url.isNullOrBlank() && !isLocal(url)) {
            val clean = url.trim()
            if (failedAtMs.put(clean, nowMs) == null) _revision.value++
        }
    }

    fun isFailed(url: String?, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (url.isNullOrBlank() || isLocal(url)) return false
        val markedAt = failedAtMs[url.trim()] ?: return false
        if (!isFresh(markedAt, nowMs)) {
            failedAtMs.remove(url.trim(), markedAt)
            return false
        }
        return true
    }

    /** Whether a failure stamped at [markedAtMs] still suppresses retries. */
    fun isFresh(markedAtMs: Long, nowMs: Long): Boolean =
        markedAtMs > 0L && nowMs - markedAtMs in 0 until TTL_MS

    /** Forget every failure — connectivity returned; retry them all. */
    fun clear() {
        if (failedAtMs.isNotEmpty()) {
            failedAtMs.clear()
            _revision.value++
        }
    }
}
