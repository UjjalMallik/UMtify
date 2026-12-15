package com.music.bitchord.ui.screens

import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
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

    private fun shelf(title: String) = HomeShelf(
        title = title,
        items = listOf(
            ShelfItem(
                title = "Song $title",
                subtitle = "Artist",
                thumbnailUrl = null,
                videoId = "v-$title",
                browseId = null,
            ),
        ),
    )

    @Test
    fun orderingIsStrictRegardlessOfArrivalOrder() {
        val shuffled = listOf(
            shelf("Listen again"),
            shelf("Discover"),
            shelf("Recents"),
            shelf("New releases"),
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
}
