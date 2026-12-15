package com.music.bitchord.ui.performance

import android.content.ComponentCallbacks2

/**
 * Coil memory-cache sizing and trimming policy (Phase 5), kept pure so the
 * numbers are unit-testable without an ImageLoader.
 *
 * The cap used to be a bare percentage of heap: on a large-heap phone 20%
 * is several hundred MB of decoded artwork competing with playback buffers
 * and the crossfade players. The percentage still scales the cache down on
 * small devices; the absolute ceiling stops it scaling up without bound.
 */
object ImageCachePolicy {

    /** Absolute ceiling for the artwork memory cache, whatever the heap. */
    const val MAX_MEMORY_CACHE_BYTES: Long = 96L * 1024 * 1024

    /**
     * `min(percent of heap, 96 MB)` — 20% normally, 15% on low-RAM devices
     * (the percentages Coil was already configured with).
     */
    fun memoryCacheCapBytes(maxHeapBytes: Long, lowRamDevice: Boolean): Long {
        val percent = if (lowRamDevice) 0.15 else 0.20
        val byPercent = (maxHeapBytes * percent).toLong()
        return minOf(byPercent, MAX_MEMORY_CACHE_BYTES).coerceAtLeast(0L)
    }

    /**
     * How much of the memory cache to RETAIN at each trim level, as a
     * fraction of its maximum size — or null to leave it alone.
     *
     * This replaces clearing the entire cache at `TRIM_MEMORY_UI_HIDDEN`,
     * which forced a full re-decode of every visible cover on every return
     * to the app: the most expensive possible response to the most common
     * trim signal. Retention shrinks monotonically as pressure rises; only
     * `TRIM_MEMORY_COMPLETE` empties the cache, which is what that level
     * means.
     */
    fun retainedFraction(level: Int): Double? = when {
        level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> 0.0
        level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE -> 0.10
        level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> 0.25
        level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> 0.50
        level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> 0.25
        level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> 0.50
        level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE -> 0.75
        else -> null
    }

    /** Target size in bytes after trimming at [level], or null for no trim. */
    fun trimTargetBytes(level: Int, maxSizeBytes: Long): Long? =
        retainedFraction(level)?.let { (maxSizeBytes * it).toLong() }
}
