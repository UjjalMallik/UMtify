package com.music.bitchord

import com.music.bitchord.data.model.CARD_ART_PX
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ROW_ART_PX
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.extensions.ExtensionManager
import com.music.bitchord.ui.components.backdrop.backdrops.backdropStrips
import com.music.bitchord.ui.screens.orderHomeShelvesStrictly
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Open-lag Batch A+B+C+D pure-policy regressions. */
class OpenLagFixTest {

    @Test
    fun backdropStripsValidAndFallbacks() {
        assertEquals(200 to 400, backdropStrips(2400, 200, 400))
        assertNull(backdropStrips(2400, 0, 400))
        assertNull(backdropStrips(2400, 200, 0))
        assertNull(backdropStrips(500, 200, 400))
        assertNull(backdropStrips(0, 200, 400))
    }

    @Test
    fun bundledSeedSkipTruthTable() {
        val seeds = setOf("qobuz", "lossless")
        assertTrue(
            ExtensionManager.shouldSkipBundledSeed(
                10, 10, seeds, setOf("qobuz", "lossless"), emptySet(),
            ),
        )
        assertTrue(
            ExtensionManager.shouldSkipBundledSeed(
                10, 10, seeds, setOf("qobuz"), setOf("lossless"),
            ),
        )
        assertFalse(
            ExtensionManager.shouldSkipBundledSeed(
                10, 10, seeds, setOf("qobuz"), emptySet(),
            ),
        )
        assertFalse(
            ExtensionManager.shouldSkipBundledSeed(
                9, 10, seeds, setOf("qobuz", "lossless"), emptySet(),
            ),
        )
        assertFalse(
            ExtensionManager.shouldSkipBundledSeed(
                0, 10, seeds, setOf("qobuz", "lossless"), emptySet(),
            ),
        )
    }

    @Test
    fun rowArtRungBelowCardAndAboveGoodArtBar() {
        assertEquals(320, ROW_ART_PX)
        assertTrue(ROW_ART_PX < CARD_ART_PX)
        assertEquals(
            "https://example.test/w320-h320.jpg",
            "https://example.test/w60-h60.jpg".artworkAt(ROW_ART_PX),
        )
        assertEquals(
            "https://i.ytimg.com/vi/example/hqdefault.jpg",
            "https://i.ytimg.com/vi/example/default.jpg".artworkAt(ROW_ART_PX),
        )
    }

    @Test
    fun artistsInjectInPlaceWithoutReorderingOthers() {
        fun shelf(title: String) = HomeShelf(
            title = title,
            items = (1..3).map { index ->
                ShelfItem(
                    title = "$title item $index",
                    subtitle = "artist",
                    thumbnailUrl = null,
                    videoId = "$title-$index",
                    browseId = null,
                )
            },
        )
        val before = orderHomeShelvesStrictly(
            listOf(shelf("Recents"), shelf("Discover"), shelf("Listen again")),
        ).map { it.title }
        val after = orderHomeShelvesStrictly(
            listOf(
                shelf("Recents"),
                shelf("Discover"),
                shelf("Listen again"),
                shelf("Your favorite artists"),
            ),
        ).map { it.title }
        assertEquals(before, after.filter { it != "Your favorite artists" })
        assertEquals(
            before.indexOf("Recents") + 1,
            after.indexOf("Your favorite artists"),
        )
    }
}
