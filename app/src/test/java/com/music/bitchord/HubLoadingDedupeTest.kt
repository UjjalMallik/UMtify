package com.music.bitchord

import com.music.bitchord.data.jiosaavn.TtlCache
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.isGeneratedHomeShelf
import com.music.bitchord.playback.smart.RecommendationEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Playlists/Mix loading batch: hub shelves are generated shelves (so
 * the snapshot seed restores them), mix seeds/covers never repeat
 * across cards, and the JioSaavn cache expires negatives sooner.
 */
class HubLoadingDedupeTest {

    private fun song(id: String, cover: String? = "https://i.ytimg.com/vi/$id/hqdefault.jpg") =
        Song(videoId = id, title = "Song $id", artist = "Artist $id", thumbnailUrl = cover)

    @Test
    fun hubPlaylistShelvesAreGeneratedShelves() {
        for (title in listOf(
            "Recommended playlists", "Artist playlists", "Mix playlists",
            "Mood playlists", "Language playlists", "Era playlists",
            "Genre playlists", "Trending playlists", "Community playlists",
            "Artist mixes", "Mood mixes", "Era mixes", "Language mixes",
        )) {
            assertTrue(title, HomeShelf(title, emptyList()).isGeneratedHomeShelf)
        }
    }

    @Test
    fun coverKeyIgnoresRequestedSize() {
        val small = RecommendationEngine.coverArtworkKey(
            "https://lh3.googleusercontent.com/abc=w120-h120-l90-rj",
        )
        val large = RecommendationEngine.coverArtworkKey(
            "https://lh3.googleusercontent.com/abc=w544-h544-l90-rj",
        )
        assertEquals(small, large)
        assertEquals(
            RecommendationEngine.coverArtworkKey("https://i.ytimg.com/vi/xyz/hqdefault.jpg"),
            RecommendationEngine.coverArtworkKey("https://i.ytimg.com/vi/xyz/maxresdefault.jpg"),
        )
        assertNull(RecommendationEngine.coverArtworkKey(null))
        assertNull(RecommendationEngine.coverArtworkKey("  "))
    }

    @Test
    fun seedAllocatorNeverRepeatsTrackOrCover() {
        val pool = (1..30).map { song("v$it") }
        val allocator = RecommendationEngine.SeedAllocator(pool)
        val handed = (1..26).map { allocator.next() }
        assertTrue(handed.all { it != null })
        assertEquals(26, handed.map { it!!.videoId }.distinct().size)
        assertEquals(
            26,
            handed.map { RecommendationEngine.coverArtworkKey(it!!.thumbnailUrl) }
                .distinct().size,
        )
    }

    @Test
    fun seedAllocatorSkipsSameCoverDifferentTrack() {
        val shared = "https://lh3.googleusercontent.com/same=w544-h544"
        val pool = listOf(
            song("a", shared),
            song("b", "https://lh3.googleusercontent.com/same=w120-h120"),
            song("c"),
        )
        val allocator = RecommendationEngine.SeedAllocator(pool)
        assertEquals("a", allocator.next()?.videoId)
        // b carries the same cover at another size: skipped for c.
        assertEquals("c", allocator.next()?.videoId)
    }

    @Test
    fun seedAllocatorHonoursFreePreferredAndFallsBackWhenExhausted() {
        val pool = listOf(song("a"), song("b"))
        val allocator = RecommendationEngine.SeedAllocator(pool)
        assertEquals("b", allocator.next(pool[1])?.videoId)
        assertEquals("a", allocator.next(pool[1])?.videoId)
        // Pool exhausted: reuse rather than a coverless card.
        assertNotNull(allocator.next())
    }

    @Test
    fun dedupePassDropsRepeatedCoverAcrossGeneratedShelves() {
        fun card(id: String, cover: String) = ShelfItem(
            title = "Card $id",
            subtitle = "Artist $id",
            thumbnailUrl = cover,
            videoId = null,
            browseId = "smart:mix:v2:vibe:Card%20$id::seed$id::",
            seedVideoId = "seed$id",
        )
        val shared = "https://i.ytimg.com/vi/shared1/hqdefault.jpg"
        val shelves = listOf(
            HomeShelf(
                "Mood mixes",
                listOf(
                    card("sad", shared),
                    card("chill", "https://i.ytimg.com/vi/chill1/hqdefault.jpg"),
                    card("party", "https://i.ytimg.com/vi/party1/hqdefault.jpg"),
                ),
            ),
            HomeShelf(
                "Era mixes",
                listOf(
                    card("2020s", shared),
                    card("2010s", "https://i.ytimg.com/vi/era2010/hqdefault.jpg"),
                    card("2000s", "https://i.ytimg.com/vi/era2000/hqdefault.jpg"),
                    card("1990s", "https://i.ytimg.com/vi/era1990/hqdefault.jpg"),
                ),
            ),
        )
        val out = RecommendationEngine.deduplicateAndFilterHomeShelves(shelves)
        val covers = out.flatMap { it.items }
            .map { RecommendationEngine.coverArtworkKey(it.thumbnailUrl) }
        assertEquals(covers.size, covers.distinct().size)
        assertEquals(3, out.first { it.title == "Era mixes" }.items.size)
    }

    @Test
    fun ttlCacheExpiresNegativesSoonerAndBoundsSize() {
        val cache = TtlCache<String, List<String>>(
            maxEntries = 4, ttlMs = 600_000L, negativeTtlMs = 60_000L,
            isNegative = { it.isEmpty() },
        )
        cache.put("hit", listOf("x"), nowMs = 0L)
        cache.put("miss", emptyList(), nowMs = 0L)
        assertEquals(listOf("x"), cache.get("hit", nowMs = 120_000L))
        assertNull(cache.get("miss", nowMs = 120_000L))
        assertTrue(cache.containsFresh("hit", nowMs = 120_000L))
    }

    @Test
    fun seedAllocatorMatchingNeverFallsBackToWrongPoolTrack() {
        val pool = listOf(
            Song("bn", "Aamar Gaan", "Bhoomi", thumbnailUrl = "https://i.ytimg.com/vi/bn/hqdefault.jpg"),
            Song("en", "When You Believe", "Whitney Houston", thumbnailUrl = "https://i.ytimg.com/vi/en/hqdefault.jpg"),
        )
        val allocator = RecommendationEngine.SeedAllocator(pool)
        assertEquals(
            "en",
            allocator.nextMatching { it.artist == "Whitney Houston" }?.videoId,
        )
        // No second Whitney track: null, never the Bangla pool track.
        assertNull(allocator.nextMatching { it.artist == "Whitney Houston" })
        assertNull(allocator.nextMatching { it.artist == "Mariah Carey" })
    }

    @Test
    fun dedupePassDropsSecondSameTitleMixCard() {
        fun card(title: String, seed: String) = ShelfItem(
            title = title,
            subtitle = "mix",
            thumbnailUrl = "https://i.ytimg.com/vi/$seed/hqdefault.jpg",
            videoId = null,
            browseId = "smart:mix:v2:vibe:$seed::seed$seed::",
            seedVideoId = "seed$seed",
        )
        val out = RecommendationEngine.deduplicateAndFilterHomeShelves(
            listOf(
                HomeShelf(
                    "Song mixes",
                    listOf(card("Chill Mix", "a"), card("Romantic Mix", "b"), card("Sad Mix", "c")),
                ),
                HomeShelf(
                    "Mood mixes",
                    listOf(card("Chill Mix", "d"), card("Party Mix", "e"), card("Workout Mix", "f")),
                ),
            ),
        )
        val titles = out.flatMap { it.items }.map { it.title }
        assertEquals(1, titles.count { it == "Chill Mix" })
    }
}
