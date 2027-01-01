package com.music.bitchord.ui.screens

import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HomeLightTest {
    private fun shelf(title: String, count: Int = 3, prefix: String = title) = HomeShelf(
        title = title,
        items = (1..count).map { index ->
            ShelfItem(
                title = "Song $prefix $index",
                subtitle = "Artist",
                thumbnailUrl = null,
                videoId = "v-$prefix-$index",
                browseId = null,
            )
        },
    )

    @Test
    fun lightHomeKeepsTopThreeAndMergesRest() {
        val shelves = listOf(
            shelf("Song mixes"),
            shelf("Bollywood & Indian"),
            shelf("Trending songs for you", count = 10),
            shelf("Popular albums and singles", count = 10),
            shelf("Your favorite artists"),
            shelf("Listen again"),
            shelf("Discover", count = 10),
            shelf("Recents", count = 18),
            shelf("New releases", count = 10),
            shelf("Afternoon Flow"),
            shelf("Covers and remixes"),
            shelf("From the community"),
            shelf("Mixed for you"),
            shelf("Albums for you", count = 10),
        )
        val ordered = orderHomeShelvesStrictly(shelves, lightHome = true)
        assertEquals(
            listOf("Afternoon Flow", "Recents", "Your favorite artists", "New releases", "Discover"),
            ordered.map { it.title },
        )
        assertEquals(18, ordered[1].items.size)
        assertEquals(12, ordered[3].items.size)
        assertEquals(12, ordered[4].items.size)
    }

    @Test
    fun mixAndExploreShelvesCollectMovedShelves() {
        val shelves = listOf(
            shelf("Recents"), shelf("Song mixes"), shelf("Mixed for you"),
            shelf("Afternoon Flow"), shelf("Bollywood & Indian"),
            shelf("Covers and remixes"), shelf("From the community"),
            shelf("Recommended playlists"),
        )
        // Afternoon Flow leads Home only; it must not repeat in the hub.
        assertEquals(
            listOf("Song mixes", "Mixed for you"),
            mixHubShelves(shelves).map { it.title },
        )
        // Recommended playlists lives on the Playlists page only;
        // Explore never renders it.
        assertEquals(
            listOf("Bollywood & Indian", "Covers and remixes", "From the community"),
            exploreShelves(shelves).map { it.title },
        )
    }

    @Test
    fun seeAllMergesUncappedAndDedupes() {
        val shelves = listOf(
            shelf("Recents", count = 18),
            shelf("Listen again", count = 5, prefix = "Recents"),
            shelf("New releases", count = 10),
            shelf("Popular albums and singles", count = 10),
        )
        assertEquals(18, homeSeeAllShelf(shelves, "Recents")!!.items.size)
        assertEquals(20, homeSeeAllShelf(shelves, "New releases")!!.items.size)
        assertTrue(homeSeeAllShelf(shelves, "Discover") == null)
    }

    private fun playlistShelf(title: String, ids: List<String>) = HomeShelf(
        title = title,
        items = ids.map { id ->
            ShelfItem(
                title = "Playlist $id",
                subtitle = "Creator • 10K views",
                thumbnailUrl = null,
                videoId = null,
                browseId = "VL$id",
            )
        },
    )

    @Test
    fun playlistHubOnlyPlaylistsTasteFirstAndDeduped() {
        val shelves = listOf(
            shelf("Recents"),
            playlistShelf("From the community", listOf("c1", "shared")),
            shelf("Song mixes"),
            playlistShelf("Recommended playlists", listOf("r1", "shared")),
            // A song shelf whose cards are tracks, not playlists.
            shelf("Bollywood & Indian"),
            playlistShelf("Afternoon Flow", listOf("a1")),
        )
        val hub = playlistHubShelves(shelves)
        assertEquals(
            listOf("Recommended playlists", "From the community"),
            hub.map { it.title },
        )
        assertEquals(listOf("VLr1", "VLshared"), hub[0].items.map { it.browseId })
        assertEquals(listOf("VLc1"), hub[1].items.map { it.browseId })
        assertTrue(hub.flatMap { it.items }.all { isPlaylistShelfItem(it) })
    }

    @Test
    fun playlistItemGateRejectsSongsAlbumsAndMixes() {
        fun item(videoId: String?, browseId: String?, playlistId: String? = null) = ShelfItem(
            title = "Card", subtitle = "Artist", thumbnailUrl = null,
            videoId = videoId, browseId = browseId, playlistId = playlistId,
        )
        assertTrue(isPlaylistShelfItem(item(null, "VLPL123")))
        assertTrue(isPlaylistShelfItem(item(null, "PL123")))
        assertTrue(!isPlaylistShelfItem(item("v1", null)))
        assertTrue(!isPlaylistShelfItem(item(null, "MPREb_album")))
        assertTrue(!isPlaylistShelfItem(item(null, "smart:mix:artist")))
        assertTrue(!isPlaylistShelfItem(item("v1", null, playlistId = "RDmix")))
    }

    @Test
    fun mixHubFillsWithLocalMixShelvesAndPlaylistHubExcludesThem() {
        val shelves = listOf(
            playlistShelf("Mix playlists", listOf("m1")),
            shelf("Era mixes"), shelf("Song mixes"),
            shelf("Language mixes"), shelf("Mood mixes"), shelf("Artist mixes"),
            shelf("Mixed for you"), shelf("Afternoon Flow"),
            playlistShelf("Community playlists", listOf("c1")),
            playlistShelf("Trending playlists", listOf("t1")),
            playlistShelf("Genre playlists", listOf("g1")),
            playlistShelf("Era playlists", listOf("e1")),
            playlistShelf("Mood playlists", listOf("d1")),
            playlistShelf("Language playlists", listOf("l1")),
            playlistShelf("Artist playlists", listOf("a1")),
            playlistShelf("Recommended playlists", listOf("r1")),
        )
        // Mix playlists are playlists: they live on the Playlists page,
        // never in the Mix hub.
        assertEquals(
            listOf(
                "Song mixes", "Mixed for you", "Artist mixes", "Mood mixes",
                "Language mixes", "Era mixes",
            ),
            mixHubShelves(shelves).map { it.title },
        )
        assertEquals(
            listOf(
                "Recommended playlists", "Artist playlists", "Mix playlists",
                "Mood playlists", "Language playlists", "Era playlists",
                "Genre playlists", "Trending playlists", "Community playlists",
            ),
            playlistHubShelves(shelves).map { it.title },
        )
    }

    @Test
    fun smartSkeletonsNeverRenderOnHubPages() {
        val hubShelves = listOf(shelf("Recommended playlists"), shelf("Mood mixes"))
        // Hub page: loaded shelves, generation still running — no grey rows.
        assertFalse(
            shouldShowSmartSkeletons(
                smartShelvesLoading = true,
                preserveShelfOrder = true,
                shelves = hubShelves,
            ),
        )
        // Home: skeletons hold the favorite-artists slot while it loads.
        assertTrue(
            shouldShowSmartSkeletons(
                smartShelvesLoading = true,
                preserveShelfOrder = false,
                shelves = hubShelves,
            ),
        )
        assertFalse(
            shouldShowSmartSkeletons(
                smartShelvesLoading = true,
                preserveShelfOrder = false,
                shelves = hubShelves + shelf("Your favorite artists"),
            ),
        )
        assertFalse(
            shouldShowSmartSkeletons(
                smartShelvesLoading = false,
                preserveShelfOrder = false,
                shelves = hubShelves,
            ),
        )
    }

    @Test
    fun exploreShelvesKeepOnlyRowsMatchingTheirLabel() {
        fun row(title: String, subtitle: String, id: String) = ShelfItem(
            title = title,
            subtitle = subtitle,
            thumbnailUrl = null,
            videoId = id,
            browseId = null,
        )
        val shelves = listOf(
            HomeShelf(
                "Recommended playlists",
                listOf(row("Honey Singh old Songs", "Vineet Kanwar Singh", "r1")),
            ),
            HomeShelf(
                "Bollywood & Indian",
                listOf(
                    row("Tum Hi Ho", "Arijit Singh", "b1"),
                    row("আমি তোমায় ভালোবাসি", "Unknown", "b2"),
                    row("Believer", "Imagine Dragons", "b3"),
                ),
            ),
            HomeShelf(
                "Covers and remixes",
                listOf(
                    row("De Taali Remix", "Yo Yo Honey Singh", "c1"),
                    row("Tum Hi Ho", "Arijit Singh", "c2"),
                    row("Aashiqui 2 Mashup", "Various", "c3"),
                ),
            ),
            HomeShelf(
                "Charts",
                listOf(row("Top Hits", "Various", "h1")),
            ),
        )
        val explore = exploreShelves(shelves)
        assertEquals(
            listOf("Bollywood & Indian", "Covers and remixes", "Charts"),
            explore.map { it.title },
        )
        assertEquals(listOf("b1"), explore[0].items.map { it.videoId })
        assertEquals(listOf("c1", "c3"), explore[1].items.map { it.videoId })
        // Playlists page keeps its Recommended playlists shelf.
        val hub = playlistHubShelves(
            listOf(playlistShelf("Recommended playlists", listOf("r1"))),
        )
        assertEquals(listOf("Recommended playlists"), hub.map { it.title })
    }
}
