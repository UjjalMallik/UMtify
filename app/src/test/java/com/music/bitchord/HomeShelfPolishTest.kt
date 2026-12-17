package com.music.bitchord

import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.isGeneratedHomeShelf
import com.music.bitchord.data.model.isRenderableHomeShelf
import com.music.bitchord.playback.smart.RecommendationEngine
import com.music.bitchord.ui.screens.orderHomeShelvesStrictly
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Home feed polish: generated shelves carry only their generic subtitle (no
 * seed-reason line), and generated/smart shelves under three items never
 * render — while the listener's own history shelves keep any size.
 */
class HomeShelfPolishTest {

    private fun item(id: String) = ShelfItem(
        title = "Song $id",
        subtitle = "Artist $id",
        thumbnailUrl = null,
        videoId = id,
        browseId = null,
    )

    private fun shelf(
        title: String,
        count: Int,
        subtitle: String = "",
    ) = HomeShelf(
        title = title,
        items = (1..count).map { item("$title-$it") },
        subtitle = subtitle,
    )

    @Test
    fun generatedShelfSubtitleIsTheGenericOneOnly() {
        val generated = shelf(
            "Mixed for you",
            count = 3,
            subtitle = "A personal mix from your artists and listening history",
        )
        assertEquals(
            "A personal mix from your artists and listening history",
            generated.subtitle,
        )
        assertFalse(generated.subtitle.contains("Because you played", ignoreCase = true))

        val unseeded = shelf("Discover", count = 3, subtitle = "Fresh tracks")
        assertEquals("Fresh tracks", unseeded.subtitle)
    }

    @Test
    fun sparseGeneratedShelvesAreNotRenderable() {
        assertFalse(shelf("Discover", count = 2).isRenderableHomeShelf)
        assertFalse(shelf("Mixed for you", count = 1).isRenderableHomeShelf)
        assertFalse(shelf("Your favorite artists", count = 2).isRenderableHomeShelf)
        assertTrue(shelf("Discover", count = 3).isRenderableHomeShelf)
        assertTrue(shelf("Mixed for you", count = 12).isRenderableHomeShelf)
    }

    @Test
    fun historyAndFeedShelvesRenderAtAnySize() {
        assertTrue(shelf("Recents", count = 1).isRenderableHomeShelf)
        assertTrue(shelf("Listen again", count = 2).isRenderableHomeShelf)
        assertTrue(shelf("Evening Chill", count = 2).isRenderableHomeShelf)
        // Feed shelves are not generated, even the sparse wide-feature ones.
        assertTrue(shelf("Charts", count = 2).isRenderableHomeShelf)
        assertTrue(shelf("Forgotten favorites", count = 1).isRenderableHomeShelf)
        assertFalse(shelf("Recents", count = 0).isRenderableHomeShelf)
    }

    @Test
    fun generatedClassificationIsByTitleOnly() {
        // Cached shelves and freshly generated ones alike: title decides.
        assertTrue(shelf("New releases", count = 3).isGeneratedHomeShelf)
        assertTrue(shelf("Mixed for you", count = 3).isGeneratedHomeShelf)
        assertTrue(shelf("  discover  ", count = 3).isGeneratedHomeShelf)
        assertFalse(shelf("Evening picks", count = 3).isGeneratedHomeShelf)
        assertFalse(shelf("Recents", count = 3).isGeneratedHomeShelf)
        assertFalse(shelf("Charts", count = 3).isGeneratedHomeShelf)
    }

    @Test
    fun orderingHidesSparseGeneratedShelvesButKeepsHistory() {
        val ordered = orderHomeShelvesStrictly(
            listOf(
                shelf("Discover", count = 2),
                shelf("Recents", count = 1),
                shelf("Mixed for you", count = 2),
                shelf("New releases", count = 3),
                shelf("Listen again", count = 2),
                shelf("Your favorite artists", count = 2),
            ),
        )
        assertEquals(
            listOf("Recents", "New releases", "Listen again"),
            ordered.map { it.title },
        )
    }

    @Test
    fun dedupeHidesGeneratedShelfShrunkBelowThree() {
        val recents = (1..4).map { item("v$it") }
        val out = RecommendationEngine.deduplicateAndFilterHomeShelves(
            listOf(
                HomeShelf("Recents", recents),
                // Three of its four cards repeat Recents, leaving one.
                HomeShelf(
                    "Mixed for you",
                    recents.take(3) + item("fresh"),
                ),
                HomeShelf("Discover", (1..3).map { item("d$it") }),
            ),
        )
        assertEquals(listOf("Recents", "Discover"), out.map { it.title })
        assertEquals(4, out.first { it.title == "Recents" }.items.size)
    }

    @Test
    fun dedupeKeepsSparseHistoryShelf() {
        val out = RecommendationEngine.deduplicateAndFilterHomeShelves(
            listOf(
                HomeShelf("Recents", listOf(item("only"))),
                HomeShelf("Your favorite artists", listOf(item("a1"), item("a2"))),
            ),
        )
        assertEquals(listOf("Recents"), out.map { it.title })
    }

    private fun artistItem(id: String) = ShelfItem(
        title = "Artist $id",
        subtitle = "Artist",
        thumbnailUrl = null,
        videoId = null,
        browseId = "UC$id",
        type = BrowseType.ARTIST,
    )

    @Test
    fun similarToArtistShelfNeverRendersOnHome() {
        // The reported shape: artist in the title, strapline above it.
        val similar = HomeShelf(
            title = "Javed Ali",
            items = listOf(artistItem("javed")),
            subtitle = "SIMILAR TO SHREYA GHOSHAL",
        )
        assertFalse(similar.isRenderableHomeShelf)
        // Even a full SIMILAR TO row is filtered, not just sparse ones.
        val full = HomeShelf(
            title = "Similar to Shreya Ghoshal",
            items = (1..5).map { artistItem("a$it") },
        )
        assertFalse(full.isRenderableHomeShelf)
        val because = shelf("Javed Ali", count = 3, subtitle = "Because you play Shreya Ghoshal")
        assertFalse(because.isRenderableHomeShelf)

        val ordered = orderHomeShelvesStrictly(
            listOf(similar, shelf("Recents", count = 1), full),
        )
        assertEquals(listOf("Recents"), ordered.map { it.title })

        val deduped = RecommendationEngine.deduplicateAndFilterHomeShelves(
            listOf(similar, shelf("Recents", count = 2), full),
        )
        assertEquals(listOf("Recents"), deduped.map { it.title })
    }

    @Test
    fun sparseRawArtistShelvesAreHiddenButHistoryAndSongShelvesStay() {
        val oneArtist = HomeShelf("Javed Ali", listOf(artistItem("one")))
        val twoArtists = HomeShelf(
            "More artists",
            listOf(artistItem("x"), artistItem("y")),
        )
        val threeArtists = HomeShelf(
            "Artists to explore",
            listOf(artistItem("x"), artistItem("y"), artistItem("z")),
        )
        assertFalse(oneArtist.isRenderableHomeShelf)
        assertFalse(twoArtists.isRenderableHomeShelf)
        assertTrue(threeArtists.isRenderableHomeShelf)
        // History keeps any size; sparse song feed shelves are untouched.
        assertTrue(shelf("Recents", count = 1).isRenderableHomeShelf)
        assertTrue(shelf("Listen again", count = 2).isRenderableHomeShelf)
        assertTrue(shelf("Charts", count = 2).isRenderableHomeShelf)

        val deduped = RecommendationEngine.deduplicateAndFilterHomeShelves(
            listOf(oneArtist, shelf("Listen again", count = 2), twoArtists),
        )
        assertEquals(listOf("Listen again"), deduped.map { it.title })
    }
}
