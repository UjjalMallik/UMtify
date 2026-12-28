package com.music.bitchord.ui.screens

import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.ui.components.stableOccurrenceKeys
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Phase 5: Home lazy-list keys key by item id (occurrence-suffixed only for
 * duplicates), and shelf ordering stays a pure, stable function of titles.
 */
class HomeStableKeysTest {

    @Test
    fun uniqueIdsKeyByIdAlone() {
        val keys = stableOccurrenceKeys(listOf("a", "b", "c")) { it }
        assertEquals(listOf("a", "b", "c"), keys)
    }

    @Test
    fun duplicateIdsGetOccurrenceSuffixesAndStayUnique() {
        val keys = stableOccurrenceKeys(listOf("a", "b", "a", "a", "b")) { it }
        assertEquals(listOf("a#0", "b#0", "a#1", "a#2", "b#1"), keys)
        assertEquals(keys.size, keys.toSet().size)
    }

    @Test
    fun keysSurviveReorderingForUniqueItems() {
        val before = stableOccurrenceKeys(listOf("a", "b", "c")) { it }
        val after = stableOccurrenceKeys(listOf("c", "a", "b")) { it }
        assertEquals(before.toSet(), after.toSet())
    }

    // Generated shelves (Discover, New releases) need three cards to
    // render; history shelves keep any size.
    private fun shelf(title: String, count: Int = 1) = HomeShelf(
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

    @Test
    fun orderingIsStrictRegardlessOfArrivalOrder() {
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
        // Idempotent: ordering an ordered list changes nothing, which is
        // what makes remembering it in composition safe.
        assertEquals(ordered, orderHomeShelvesStrictly(ordered))
        assertTrue(orderHomeShelvesStrictly(emptyList()).isEmpty())
    }

    @Test
    fun othersTailIsDeterministicRegardlessOfArrivalOrder() {
        // Unbucketed shelves sort by fixed kind priority, then title, so a
        // supplement arriving late cannot reshuffle the tail on refresh.
        val shelves = listOf(
            shelf("Zebra picks", count = 3),
            shelf("Charts", count = 3),
            shelf("Apple picks", count = 3),
            shelf("Trending songs for you", count = 3),
            shelf("Mixed for you", count = 3),
            shelf("Recents"),
        )
        val expected = listOf(
            "Recents",
            "Trending songs for you",
            "Mixed for you",
            "Charts",
            "Apple picks",
            "Zebra picks",
        )
        assertEquals(expected, orderHomeShelvesStrictly(shelves).map { it.title })
        assertEquals(
            expected,
            orderHomeShelvesStrictly(shelves.reversed()).map { it.title },
        )
    }
}
