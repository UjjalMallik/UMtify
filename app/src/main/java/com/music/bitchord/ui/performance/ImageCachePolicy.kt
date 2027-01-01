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
    const val MAX_MEMORY_CACHE_BYTES: Long = 64L * 1024 * 1024

    /**
     * `min(percent of heap, 64 MB)` — 12% normally, 10% on low-RAM
     * devices. The old 20%/96MB share, added to two players' buffers
     * and the local artwork LRU, claimed ~186MB of a 256MB heap
     * before queue/UI/QuickJS: GC thrash and an ExoPlayer-thread OOM
     * (2027-01-01 crash log). Artwork, buffers and the local LRU now
     * split one heap-derived budget (see [HeapBudget]).
     */
    fun memoryCacheCapBytes(maxHeapBytes: Long, lowRamDevice: Boolean): Long {
        val percent = if (lowRamDevice) 0.10 else 0.12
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

/**
 * One heap-derived budget shared by the playback buffers, so their
 * ceilings scale with the device instead of claiming fixed megabytes
 * a 256MB heap does not have. On 256MB: 16MB per player (main +
 * crossfade spare) and 8MB for the throwaway audition player; large
 * heaps keep the previous 32MB/24MB ceilings.
 */
object HeapBudget {
    private const val MB: Long = 1024L * 1024

    /** Per-player target buffer bytes (main and spare each). */
    fun playerBufferBytes(maxHeapBytes: Long): Int =
        (maxHeapBytes / 16).coerceIn(8 * MB, 32 * MB).toInt()

    /** Throwaway upgrade-audition player target buffer bytes. */
    fun auditionBufferBytes(maxHeapBytes: Long): Int =
        (maxHeapBytes / 32).coerceIn(6 * MB, 24 * MB).toInt()
}
