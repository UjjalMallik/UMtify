package com.music.bitchord.ui.screens

import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ScreenCacheExploreTest {

    @Test
    fun cacheNeverServesAnotherIdentity() {
        val cache = IdentityKeyedCache<List<String>>()
        cache.put("account-a:profile-1", listOf("a-shelf"))
        assertEquals(listOf("a-shelf"), cache.get("account-a:profile-1"))
        // Account switch, profile switch, and sign-out are all misses:
        // the previous identity's shelves must not render.
        assertNull(cache.get("account-b:profile-1"))
        assertNull(cache.get("account-a:profile-2"))
        assertNull(cache.get("signed-out"))
        cache.put("account-b:profile-1", listOf("b-shelf"))
        assertNull(cache.get("account-a:profile-1"))
        assertEquals(listOf("b-shelf"), cache.get("account-b:profile-1"))
    }

    private fun shelf(title: String) = HomeShelf(
        title = title,
        items = listOf(
            ShelfItem(title = "Song", subtitle = "Artist", thumbnailUrl = null, videoId = "v1", browseId = null),
        ),
    )

    @Test
    fun hubCardsSitAfterTopBlockBeforeNewReleases() {
        val shelves = listOf(
            shelf("Afternoon Flow"), shelf("Recents"), shelf("Your favorite artists"),
            shelf("New releases"), shelf("Discover"),
        )
        assertEquals(3, homeHubCardInsertIndex(shelves))
        assertEquals(0, homeHubCardInsertIndex(listOf(shelf("New releases"), shelf("Discover"))))
        assertEquals(1, homeHubCardInsertIndex(listOf(shelf("Recents"), shelf("Discover"))))
        assertEquals(0, homeHubCardInsertIndex(emptyList()))
    }

    @Test
    fun filteredReorderKeepsHiddenCardsInPlace() {
        val full = listOf("Chill", "Rock", "Jazz", "Pop", "Folk")
        // Under a chip only Chill/Jazz/Folk are visible; dragging Folk
        // to the front must not drop Rock/Pop from the saved order.
        val merged = mergeExploreReorder(full, listOf("Folk", "Chill", "Jazz"))
        assertEquals(listOf("Folk", "Rock", "Chill", "Pop", "Jazz"), merged)
        assertEquals(full, mergeExploreReorder(full, emptyList()))
        assertEquals(
            listOf("Chill", "Rock", "New"),
            mergeExploreReorder(listOf("Chill", "Rock"), listOf("Chill", "New")),
        )
    }
}
