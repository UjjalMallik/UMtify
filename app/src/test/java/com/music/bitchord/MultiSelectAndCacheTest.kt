package com.music.bitchord

import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.playback.DynamicLruCacheEvictor
import com.music.bitchord.ui.screens.LocalFolderState
import com.music.bitchord.ui.screens.releaseSelectionAllowed
import com.music.bitchord.data.LocalGroup
import com.music.bitchord.data.model.BrowseType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

/**
 * Multi-select state behind Downloads/Local Music delete and playlist batch
 * download, plus the song-cache limit rules: the clamp floor and the
 * evictor trimming to a lowered limit instead of emptying the cache.
 */
class MultiSelectAndCacheTest {

    private fun song(id: String) = Song(
        videoId = id,
        title = "Title $id",
        artist = "Artist",
        thumbnailUrl = null,
    )

    // ── Multi-select ────────────────────────────────────────────────────

    @Test
    fun `long-press select then tap toggles`() {
        val state = LocalFolderState()
        assertFalse(state.selecting)
        state.select(song("a"))
        assertTrue(state.selecting)
        assertEquals(setOf("a"), state.selectedIds)
        state.toggle(song("b"))
        assertEquals(setOf("a", "b"), state.selectedIds)
        state.toggle(song("a"))
        assertEquals(setOf("b"), state.selectedIds)
        state.toggle(song("b"))
        assertFalse(state.selecting)
    }

    @Test
    fun `select all then clear`() {
        val state = LocalFolderState()
        val songs = listOf(song("a"), song("b"), song("c"))
        state.selectAll(songs)
        assertEquals(setOf("a", "b", "c"), state.selectedIds)
        // Selecting all again over a subset replaces, never accumulates
        // ids that are no longer listed (they would be deleted unseen).
        state.selectAll(listOf(song("b")))
        assertEquals(setOf("b"), state.selectedIds)
        state.clear()
        assertTrue(state.selectedIds.isEmpty())
        assertFalse(state.selecting)
    }

    @Test
    fun `group toggle selects and deselects its songs`() {
        val state = LocalFolderState()
        val group = LocalGroup(
            browseId = "local:artist:x",
            title = "X",
            subtitle = "",
            thumbnailUrl = null,
            type = BrowseType.OTHER,
            songs = listOf(song("a"), song("b")),
        )
        state.toggle(group)
        assertEquals(setOf("a", "b"), state.selectedIds)
        assertEquals(setOf("local:artist:x"), state.selectedGroups)
        state.toggle(group)
        assertTrue(state.selectedIds.isEmpty())
        assertTrue(state.selectedGroups.isEmpty())
    }

    @Test
    fun `deleting the selection leaves nothing selected behind`() {
        // The delete flow clears selection after removal; pin that clear()
        // also drops group selection so the bar cannot linger empty.
        val state = LocalFolderState()
        state.selectAll(listOf(song("a"), song("b")))
        state.clear()
        assertFalse(state.selecting)
        assertTrue(state.selectedGroups.isEmpty())
    }

    @Test
    fun `explicit selection mode survives zero picked until cleared`() {
        // Select songs from the header overflow: the bar is up with nothing
        // picked, unticking the only pick stays in the mode, and only
        // clear() (Cancel / Back / an action completing) leaves it.
        val state = LocalFolderState()
        state.enterSelection()
        assertTrue(state.selecting)
        assertTrue(state.selectionMode)
        assertTrue(state.selectedIds.isEmpty())
        state.toggle(song("a"))
        assertEquals(setOf("a"), state.selectedIds)
        state.toggle(song("a"))
        assertTrue(state.selectedIds.isEmpty())
        assertTrue(state.selecting)
        state.clear()
        assertFalse(state.selecting)
        assertFalse(state.selectionMode)
    }

    @Test
    fun `entering selection keeps picks and clear resets the mode`() {
        val state = LocalFolderState()
        state.select(song("a"))
        state.enterSelection()
        assertEquals(setOf("a"), state.selectedIds)
        state.selectAll(listOf(song("a"), song("b")))
        state.clear()
        assertTrue(state.selectedIds.isEmpty())
        assertFalse(state.selecting)
        assertFalse(state.selectionMode)
    }

    @Test
    fun `long-press entry still ends when the last track is unticked`() {
        val state = LocalFolderState()
        state.select(song("a"))
        assertFalse(state.selectionMode)
        state.toggle(song("a"))
        assertFalse(state.selecting)
    }

    @Test
    fun `release selection gate matrix`() {
        for (type in BrowseType.entries) {
            for (isFolder in listOf(false, true)) {
                for (isDownloadedRecord in listOf(false, true)) {
                    val expected = (type == BrowseType.ALBUM ||
                        type == BrowseType.PLAYLIST) && !isFolder && !isDownloadedRecord
                    assertEquals(
                        "$type folder=$isFolder downloaded=$isDownloadedRecord",
                        expected,
                        releaseSelectionAllowed(type, isFolder, isDownloadedRecord),
                    )
                }
            }
        }
    }

    // ── Cache limit clamp ───────────────────────────────────────────────

    @Test
    fun `cache limit floor is 50 MB, default stays 200 MB`() {
        assertEquals(50L * 1024 * 1024, AppSettings.MIN_CACHE_LIMIT_BYTES)
        assertEquals(200L * 1024 * 1024, AppSettings.DEFAULT_CACHE_LIMIT_BYTES)
        assertEquals(
            AppSettings.MIN_CACHE_LIMIT_BYTES,
            AppSettings.clampCacheLimit(1L),
        )
        assertEquals(
            100L * 1024 * 1024,
            AppSettings.clampCacheLimit(100L * 1024 * 1024),
        )
        assertEquals(
            AppSettings.DEFAULT_CACHE_LIMIT_BYTES,
            AppSettings.clampCacheLimit(AppSettings.DEFAULT_CACHE_LIMIT_BYTES),
        )
    }

    @Test
    fun `cache limit above the maximum means unlimited`() {
        assertEquals(
            AppSettings.UNLIMITED_CACHE_LIMIT_BYTES,
            AppSettings.clampCacheLimit(AppSettings.MAX_CACHE_LIMIT_BYTES + 1),
        )
        assertEquals(
            AppSettings.MAX_CACHE_LIMIT_BYTES,
            AppSettings.clampCacheLimit(AppSettings.MAX_CACHE_LIMIT_BYTES),
        )
    }

    // ── Evictor trimming ────────────────────────────────────────────────

    /** A Cache that only records removeSpan, which is all the evictor calls. */
    @OptIn(UnstableApi::class)
    private class FakeCache {
        val removed = mutableListOf<CacheSpan>()
        /** SimpleCache notifies the evictor when a span goes; mirror that. */
        lateinit var evictor: DynamicLruCacheEvictor
        val cache: Cache = Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(Cache::class.java),
        ) { _, method, args ->
            when (method.name) {
                "removeSpan" -> {
                    val span = args[0] as CacheSpan
                    removed += span
                    evictor.onSpanRemoved(cache, span)
                    null
                }
                "getCacheSpace" -> 0L
                "getKeys" -> emptySet<String>()
                else -> null
            }
        } as Cache
    }

    @OptIn(UnstableApi::class)
    private fun span(key: String, position: Long, length: Long, touchedAt: Long) =
        CacheSpan(key, position, length, touchedAt, null)

    @OptIn(UnstableApi::class)
    @Test
    fun `lowering the limit trims least-recently-used spans down to it`() {
        val fake = FakeCache()
        val mb = 1024L * 1024
        val evictor = DynamicLruCacheEvictor(maxBytes = 200 * mb).also { fake.evictor = it }
        // Four 60 MB tails (not heads: position past the head window).
        val spans = (0 until 4).map { i ->
            span("track$i", position = 8 * mb, length = 60 * mb, touchedAt = i.toLong())
        }
        spans.forEach { evictor.onSpanAdded(fake.cache, it) }
        // 240 MB over a 200 MB ceiling already evicted the oldest tail.
        assertEquals(listOf(spans[0]), fake.removed)
        assertEquals(180 * mb, evictor.trackedSizeBytes)

        // The slider drops to 100 MB: trim to the limit, do not empty.
        evictor.maxBytes = 100 * mb
        evictor.applyNow(fake.cache)
        assertEquals(listOf(spans[0], spans[1], spans[2]), fake.removed)
        assertEquals(60 * mb, evictor.trackedSizeBytes)
        // Trimmed down to the limit, not emptied: the newest span survives.
        assertFalse(fake.removed.contains(spans[3]))
    }

    @OptIn(UnstableApi::class)
    @Test
    fun `a cache at its limit is left alone`() {
        val fake = FakeCache()
        val mb = 1024L * 1024
        val evictor = DynamicLruCacheEvictor(maxBytes = 200 * mb).also { fake.evictor = it }
        evictor.onSpanAdded(fake.cache, span("a", 8 * mb, 100 * mb, 0))
        evictor.onSpanAdded(fake.cache, span("b", 8 * mb, 100 * mb, 1))
        evictor.applyNow(fake.cache)
        assertTrue(fake.removed.isEmpty())
        assertEquals(200 * mb, evictor.trackedSizeBytes)
    }

    @OptIn(UnstableApi::class)
    @Test
    fun `head protection budget scales with a small limit`() {
        val fake = FakeCache()
        val mb = 1024L * 1024
        // 50 MB limit: head budget is a quarter (12.5 MB), not the fixed
        // 96 MB that used to exempt nearly half a 200 MB cache.
        val evictor = DynamicLruCacheEvictor(maxBytes = 50 * mb).also { fake.evictor = it }
        val heads = (0 until 4).map { i ->
            span("head$i", position = 0, length = 4 * mb, touchedAt = i.toLong())
        }
        heads.forEach { evictor.onSpanAdded(fake.cache, it) }
        // Three heads fit the 12.5 MB budget; the fourth is ordinary LRU.
        // Adding a 40 MB tail pushes past 50 MB and eviction must reclaim
        // from the unprotected pool first.
        evictor.onSpanAdded(fake.cache, span("tail", 8 * mb, 40 * mb, 10))
        assertTrue(fake.removed.isNotEmpty())
        assertTrue(evictor.trackedSizeBytes <= 50 * mb)
    }
}
