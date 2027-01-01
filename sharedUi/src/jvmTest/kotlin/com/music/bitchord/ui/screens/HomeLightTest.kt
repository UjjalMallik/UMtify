package com.music.bitchord.ui.screens

import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
import kotlin.test.Test
import kotlin.test.assertEquals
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
        assertEquals(
            listOf("Afternoon Flow", "Song mixes", "Mixed for you"),
            mixHubShelves(shelves).map { it.title },
        )
        assertEquals(
            listOf("Bollywood & Indian", "Covers and remixes", "From the community", "Recommended playlists"),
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
}
