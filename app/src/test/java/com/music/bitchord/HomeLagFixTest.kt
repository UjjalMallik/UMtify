package com.music.bitchord

import com.music.bitchord.data.HomeCache
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.ui.HomeShelfPrunePolicy
import com.music.bitchord.playback.smart.RecommendationEngine
import com.music.bitchord.ui.homeTitleKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Home lag / disappearing-artists regression tests (2026-12-28 audit):
 * the stale prune deleted "Your favorite artists" before smart
 * generation landed and persisted the deletion in the snapshot.
 */
class HomeLagFixTest {

    private fun shelf(title: String, count: Int = 5) = HomeShelf(
        title = title,
        items = (1..count).map {
            ShelfItem(
                title = "Track $it",
                subtitle = "Artist $it",
                thumbnailUrl = null,
                videoId = "v$it",
                browseId = null,
            )
        },
    )

    private fun keep(
        shelf: HomeShelf,
        generationTitles: Set<String> = emptySet(),
        smartTitles: Set<String> = emptySet(),
    ) = HomeShelfPrunePolicy.keep(
        shelf = shelf,
        generationTitles = generationTitles,
        smartTitles = smartTitles,
        recentsKey = "recents",
        listenAgainKey = "listen again",
        isTimeOfDay = false,
        isPopulation = false,
    )

    @Test
    fun `prune never deletes generated shelves incl favorite artists`() {
        // The exact first-open state: feed generation produced no smart
        // titles yet because generation is still running.
        assertTrue(keep(shelf("Your favorite artists")))
        assertTrue(keep(shelf("Song mixes")))
        assertTrue(keep(shelf("Discover")))
        assertTrue(keep(shelf("  Your Favorite Artists  ")))
    }

    @Test
    fun `prune still drops stale feed shelves and keeps produced ones`() {
        assertFalse(keep(shelf("Charts")))
        assertTrue(keep(shelf("Charts"), generationTitles = setOf("charts")))
        assertTrue(keep(shelf("Recents")))
        assertTrue(keep(shelf("Listen again")))
    }

    @Test
    fun `title key is trim plus lowercase everywhere`() {
        assertEquals("popular albums", homeTitleKey("  Popular Albums "))
        assertEquals(homeTitleKey("Discover"), homeTitleKey(" discover "))
    }

    @Test
    fun `favorite artists without channel ids survive dedupe`() {
        // Rows built from listening evidence may have no browse id;
        // dropping them shrank the shelf below the three-card floor
        // until background resolves filled ids over several refreshes.
        val artists = HomeShelf(
            title = "Your favorite artists",
            subtitle = "Based on your listening & library",
            items = listOf("Arijit Singh", "Shubh", "Ajay-Atul", "Pritam").map { name ->
                ShelfItem(
                    title = name,
                    subtitle = "Artist",
                    thumbnailUrl = null,
                    videoId = null,
                    browseId = null,
                )
            },
        )
        val out = RecommendationEngine.deduplicateAndFilterHomeShelves(listOf(artists))
        assertEquals(listOf("Your favorite artists"), out.map { it.title })
        assertEquals(4, out.single().items.size)
    }

    @Test
    fun `snapshot seeding restores smart shelves for first frame`() {
        RecommendationEngine.clearSmartShelfStateForTest()
        try {
            assertFalse(RecommendationEngine.hasResolvedFavoriteArtists())
            RecommendationEngine.seedSmartShelvesFromSnapshot(
                listOf(shelf("Your favorite artists"), shelf("Discover")),
            )
            assertTrue(RecommendationEngine.hasFavoriteArtistsShelf())
            assertTrue(RecommendationEngine.hasResolvedFavoriteArtists())
            assertEquals(
                setOf("Your favorite artists", "Discover"),
                RecommendationEngine.getSmartShelves().map { it.title }.toSet(),
            )
            // Seeding fills empty slots only; a fresher shelf wins.
            RecommendationEngine.seedSmartShelvesFromSnapshot(
                listOf(shelf("Your favorite artists", count = 3)),
            )
            assertEquals(
                5,
                RecommendationEngine.getSmartShelves()
                    .single { it.title == "Your favorite artists" }.items.size,
            )
        } finally {
            RecommendationEngine.clearSmartShelfStateForTest()
        }
    }

    @Test
    fun `home snapshot survives app update but not schema or identity change`() {
        val snapshot = HomeCache.Snapshot(
            versionCode = 42,
            schemaVersion = 5,
            shelves = emptyList(),
            identityKey = "listener-a",
            savedAtMs = 1L,
        )
        assertTrue(HomeCache.isUsable(snapshot, "listener-a", versionCode = 99))
        assertFalse(HomeCache.isUsable(snapshot, "listener-b", versionCode = 42))
        assertFalse(
            HomeCache.isUsable(snapshot.copy(schemaVersion = 4), "listener-a", versionCode = 42),
        )
    }
}
