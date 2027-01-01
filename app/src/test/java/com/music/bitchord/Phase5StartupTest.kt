package com.music.bitchord

import android.content.ComponentCallbacks2
import com.music.bitchord.data.LosslessAudioProvider
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.ui.performance.ImageCachePolicy
import com.music.bitchord.ui.screens.orderHomeShelvesStrictly
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 5 pure-logic coverage: the lossless-benchmark gate/TTL and the Coil
 * memory-cache cap/trim policy.
 */
class Phase5StartupTest {

    private val ttl = LosslessAudioProvider.BENCHMARK_TTL_MS
    private val now = 1_800_000_000_000L

    @Test
    fun `startup benchmark skipped when lossless disabled`() {
        assertFalse(
            LosslessAudioProvider.shouldBenchmark(
                reason = "startup",
                losslessEnabled = false,
                lastBenchmarkAtMs = 0L,
                nowMs = now,
            ),
        )
    }

    @Test
    fun `network change benchmark skipped when lossless disabled`() {
        assertFalse(
            LosslessAudioProvider.shouldBenchmark(
                reason = "network-change",
                losslessEnabled = false,
                lastBenchmarkAtMs = 0L,
                nowMs = now,
            ),
        )
    }

    @Test
    fun `startup benchmark runs first time and after TTL, not within it`() {
        assertTrue(
            LosslessAudioProvider.shouldBenchmark("startup", true, 0L, now),
        )
        assertFalse(
            LosslessAudioProvider.shouldBenchmark("startup", true, now - ttl + 1, now),
        )
        assertTrue(
            LosslessAudioProvider.shouldBenchmark("startup", true, now - ttl, now),
        )
    }

    @Test
    fun `network change bypasses TTL but manual bypasses everything`() {
        assertTrue(
            LosslessAudioProvider.shouldBenchmark("network-change", true, now, now),
        )
        assertTrue(
            LosslessAudioProvider.shouldBenchmark("manual", false, now, now),
        )
    }

    @Test
    fun `home shelf ordering is strict and idempotent`() {
        // Generated shelves (Discover, New releases) need three cards to
        // render; history shelves keep any size.
        fun shelf(title: String, count: Int = 1) = HomeShelf(
            title = title,
            items = (1..count).map { index ->
                ShelfItem(
                    title = "Song $title $index",
                    subtitle = "Artist",
                    thumbnailUrl = null,
                    videoId = "v-$title-$index",
                    browseId = null,
                )
            },
        )
        val shuffled = listOf(
            shelf("Listen again"),
            shelf("Discover", count = 3),
            shelf("Recents"),
            shelf("New releases", count = 3),
        )
        val ordered = orderHomeShelvesStrictly(shuffled)
        assertEquals(
            listOf("Recents", "Discover", "New releases", "Listen again"),
            ordered.map { it.title },
        )
        // Idempotent, which is what makes remembering it in composition safe.
        assertEquals(ordered, orderHomeShelvesStrictly(ordered))
        assertTrue(orderHomeShelvesStrictly(emptyList()).isEmpty())
    }

    @Test
    fun `coil cap is min of heap percent and 64MB`() {
        val mb = 1024L * 1024
        // Small heap: percentage wins (12% / 10% low-RAM).
        assertEquals(24 * mb, ImageCachePolicy.memoryCacheCapBytes(200 * mb, lowRamDevice = false))
        // Large heap: absolute ceiling wins.
        assertEquals(64 * mb, ImageCachePolicy.memoryCacheCapBytes(2_048 * mb, lowRamDevice = false))
        // Low-RAM percentage.
        assertEquals(20 * mb, ImageCachePolicy.memoryCacheCapBytes(200 * mb, lowRamDevice = true))
        assertEquals(64 * mb, ImageCachePolicy.memoryCacheCapBytes(2_048 * mb, lowRamDevice = true))
    }

    @Test
    fun `player buffers scale with heap`() {
        val mb = 1024L * 1024
        // 256MB heap (the OOM report): 16MB per player, 8MB audition.
        assertEquals(
            16 * mb.toInt(),
            com.music.bitchord.ui.performance.HeapBudget.playerBufferBytes(256 * mb),
        )
        assertEquals(
            8 * mb.toInt(),
            com.music.bitchord.ui.performance.HeapBudget.auditionBufferBytes(256 * mb),
        )
        // Large heap keeps the previous ceilings; tiny heap floors.
        assertEquals(
            32 * mb.toInt(),
            com.music.bitchord.ui.performance.HeapBudget.playerBufferBytes(2_048 * mb),
        )
        assertEquals(
            24 * mb.toInt(),
            com.music.bitchord.ui.performance.HeapBudget.auditionBufferBytes(2_048 * mb),
        )
        assertEquals(
            8 * mb.toInt(),
            com.music.bitchord.ui.performance.HeapBudget.playerBufferBytes(64 * mb),
        )
    }

    @Test
    fun `trim retains a fraction instead of clearing at UI hidden`() {
        val max = 100L
        assertNull(ImageCachePolicy.trimTargetBytes(0, max))
        assertEquals(75L, ImageCachePolicy.trimTargetBytes(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE, max))
        assertEquals(50L, ImageCachePolicy.trimTargetBytes(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW, max))
        assertEquals(25L, ImageCachePolicy.trimTargetBytes(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL, max))
        // The Phase 5 change: UI-hidden used to clear the whole cache.
        assertEquals(50L, ImageCachePolicy.trimTargetBytes(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN, max))
        assertEquals(25L, ImageCachePolicy.trimTargetBytes(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND, max))
        assertEquals(10L, ImageCachePolicy.trimTargetBytes(ComponentCallbacks2.TRIM_MEMORY_MODERATE, max))
        assertEquals(0L, ImageCachePolicy.trimTargetBytes(ComponentCallbacks2.TRIM_MEMORY_COMPLETE, max))
    }
}
