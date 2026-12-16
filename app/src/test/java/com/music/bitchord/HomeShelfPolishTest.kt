package com.music.bitchord

import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.becauseYouPlayedSubtitle
import com.music.bitchord.data.model.isGeneratedHomeShelf
import com.music.bitchord.data.model.isRenderableHomeShelf
import com.music.bitchord.playback.smart.RecommendationEngine
import com.music.bitchord.ui.screens.orderHomeShelvesStrictly
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Home feed polish: "Because you played X" reason subtitles on generated
 * shelves, and generated/smart shelves under three items never rendering —
 * while the listener's own history shelves keep any size.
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
        reason: String = "",
    ) = HomeShelf(
        title = title,
        items = (1..count).map { item("$title-$it") },
        subtitle = subtitle,
        reason = reason,
    )

    @Test
    fun reasonSubtitleNamesTheSeedTrackOrArtist() {
        assertEquals(
            "Because you played Arijit Singh",
            becauseYouPlayedSubtitle("Arijit Singh"),
        )
        assertEquals(
            "Because you played Tum Hi Ho",
            becauseYouPlayedSubtitle("Tum Hi Ho"),
        )
    }

    @Test
    fun reasonSubtitleTrimsAndCollapsesWhitespace() {
        assertEquals(
            "Because you played Fossils",
            becauseYouPlayedSubtitle("  Fossils  "),
        )
        assertEquals(
            "Because you played Shreya Ghoshal",
            becauseYouPlayedSubtitle("Shreya\n  Ghoshal"),
        )
    }

    @Test
    fun reasonSubtitleIsBlankWithoutAnHonestSeed() {
        assertEquals("", becauseYouPlayedSubtitle(null))
        assertEquals("", becauseYouPlayedSubtitle(""))
        assertEquals("", becauseYouPlayedSubtitle("   "))
        assertEquals("", becauseYouPlayedSubtitle("Unknown Artist"))
        assertEquals("", becauseYouPlayedSubtitle("various artists"))
    }

    @Test
    fun headerSubtitlePrefersReasonOverGenericSubtitle() {
        val generated = shelf(
            "Mixed for you",
            count = 3,
            subtitle = "A personal mix from your artists and listening history",
            reason = becauseYouPlayedSubtitle("Tum Hi Ho"),
        )
        assertEquals("Because you played Tum Hi Ho", generated.headerSubtitle)

        val unseeded = shelf("Discover", count = 3, subtitle = "Fresh tracks")
        assertEquals("Fresh tracks", unseeded.headerSubtitle)
    }

    @Test
    fun sparseGeneratedShelvesAreNotRenderable() {
        assertFalse(shelf("Discover", count = 2).isRenderableHomeShelf)
        assertFalse(shelf("Mixed for you", count = 1).isRenderableHomeShelf)
        assertFalse(shelf("Your favorite artists", count = 2).isRenderableHomeShelf)
        // A reason marks a shelf as generated whatever its title.
        assertFalse(
            shelf("Evening picks", count = 2, reason = "Because you played Fossils")
                .isRenderableHomeShelf,
        )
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
    fun generatedClassificationCoversCachedTitlesAndReasons() {
        // Cached shelves from before the reason field existed: title decides.
        assertTrue(shelf("New releases", count = 3).isGeneratedHomeShelf)
        assertTrue(
            shelf("Anything", count = 3, reason = "Because you played Fossils")
                .isGeneratedHomeShelf,
        )
        assertFalse(shelf("Recents", count = 3).isGeneratedHomeShelf)
        assertFalse(shelf("Charts", count = 3).isGeneratedHomeShelf)
    }

    @Test
    fun orderingHidesSparseGeneratedShelvesButKeepsHistory() {
        val ordered = orderHomeShelvesStrictly(
            listOf(
                shelf("Discover", count = 2),
                shelf("Recents", count = 1),
                shelf("Mixed for you", count = 2, reason = "Because you played Fossils"),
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
                    reason = "Because you played Song v1",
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
}
