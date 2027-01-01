package com.music.bitchord.data

import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ExploreCategoryFilterTest {

    private fun matches(
        category: String,
        title: String,
        subtitle: String? = null,
        provenance: Boolean = true,
    ): Boolean = ExploreCategoryFilter.matches(category, title, subtitle, provenance)

    @Test
    fun chipLegsClassifyEveryCardKind() {
        assertEquals(ExploreCategoryFilter.Kind.MOOD, ExploreCategoryFilter.kindOf("Chill"))
        assertEquals(ExploreCategoryFilter.Kind.MOOD, ExploreCategoryFilter.kindOf("Feel good"))
        assertEquals(ExploreCategoryFilter.Kind.MOOD, ExploreCategoryFilter.kindOf("Workout"))
        assertEquals(ExploreCategoryFilter.Kind.LANGUAGE, ExploreCategoryFilter.kindOf("Bengali"))
        assertEquals(ExploreCategoryFilter.Kind.LANGUAGE, ExploreCategoryFilter.kindOf("Bollywood"))
        assertEquals(ExploreCategoryFilter.Kind.LANGUAGE, ExploreCategoryFilter.kindOf("K-Pop"))
        assertEquals(ExploreCategoryFilter.Kind.GENRE, ExploreCategoryFilter.kindOf("Folk & acoustic"))
        assertEquals(ExploreCategoryFilter.Kind.GENRE, ExploreCategoryFilter.kindOf("Country & Americana"))
        assertEquals(ExploreCategoryFilter.Kind.GENRE, ExploreCategoryFilter.kindOf("Classical"))
        assertEquals(ExploreCategoryFilter.Kind.GENRE, ExploreCategoryFilter.kindOf("Latin"))
        assertEquals(ExploreCategoryFilter.Kind.CHARTS, ExploreCategoryFilter.kindOf("Charts"))
        // An unrecognised card follows its section, else All Vibes only.
        assertEquals(
            ExploreCategoryFilter.Kind.GENRE,
            ExploreCategoryFilter.kindOf("Zydeco", "Genres"),
        )
        assertEquals(
            ExploreCategoryFilter.Kind.MOOD,
            ExploreCategoryFilter.kindOf("Zydeco", "Moods & moments"),
        )
        assertEquals(
            ExploreCategoryFilter.Kind.UNKNOWN,
            ExploreCategoryFilter.kindOf("Zydeco"),
        )
    }

    @Test
    fun bengaliCardKeepsOnlyBangla() {
        assertTrue(matches("Bengali", "আমি তোমায় ভালোবাসি", provenance = false))
        assertTrue(matches("Bengali", "Elo Elo", "Habib Wahid"))
        assertTrue(matches("Bengali", "Tomar Khola Hawa", "Rabindra Sangeet"))
        // Hindi/English rows never join, provenance or not.
        assertFalse(matches("Bengali", "Tum Hi Ho", "Arijit Singh"))
        assertFalse(matches("Bengali", "Believer", "Imagine Dragons"))
        assertFalse(matches("Bengali", "Honey Singh old Songs", "Vineet Kanwar Singh"))
        assertFalse(matches("Bengali", "Kesariya", "Unknown"))
    }

    @Test
    fun hindiCardClosesTheDefaultTrueLeak() {
        assertTrue(matches("Hindi", "Tum Hi Ho", "Arijit Singh"))
        assertTrue(matches("Bollywood", "Kesariya", "Unknown"))
        // Unattributed rows need provenance; other languages never join.
        assertFalse(matches("Hindi", "Kesariya", "Unknown", provenance = false))
        assertFalse(matches("Hindi", "Aamar Gaan", "Bhoomi"))
        assertFalse(matches("Hindi", "Believer", "Imagine Dragons"))
    }

    @Test
    fun classicalCardRejectsFilmAndRemixRows() {
        assertTrue(matches("Classical", "Moonlight Sonata", "Beethoven"))
        assertTrue(matches("Classical", "Classical Essentials", "YouTube Music"))
        // Unattributed on the category page itself may stay.
        assertTrue(matches("Classical", "Gymnopedie No. 1", "Erik Satie"))
        assertFalse(matches("Classical", "Gymnopedie No. 1", "Erik Satie", provenance = false))
        assertFalse(matches("Classical", "Tum Hi Ho", "Arijit Singh"))
        assertFalse(matches("Classical", "Bollywood Piano Covers", "Various"))
        assertFalse(matches("Classical", "LoFi Beats to Study", "Chillhop"))
        assertFalse(matches("Classical", "Shape of You", "Ed Sheeran"))
    }

    @Test
    fun indianClassicalCardsStayInTheirTradition() {
        assertTrue(matches("Carnatic", "Raga Bhairavi", "M.S. Subbulakshmi"))
        assertFalse(matches("Carnatic", "Hindustani Khayal", "Bhimsen Joshi"))
        assertTrue(matches("Hindustani", "Raga Yaman", "Ravi Shankar"))
        assertFalse(matches("Hindustani", "Carnatic Kriti", "Semmangudi"))
    }

    @Test
    fun folkCardKeepsFolkAndAcousticOnly() {
        assertTrue(matches("Folk & acoustic", "Acoustic Folk Sessions", "Various"))
        assertTrue(matches("Folk & acoustic", "Laloner Gaan", "Fakir Lalon Shah"))
        // Bangla folk belongs here: folk is local everywhere.
        assertTrue(matches("Folk & acoustic", "ভাটিয়ালি গান", "Unknown"))
        assertTrue(matches("Folk & acoustic", "Perfect (Acoustic)", "Ed Sheeran"))
        assertFalse(matches("Folk & acoustic", "Perfect", "Ed Sheeran"))
        assertFalse(matches("Folk & acoustic", "DJ Remix Party", "Various"))
        assertFalse(matches("Folk & acoustic", "Tum Hi Ho Remix", "Arijit Singh"))
    }

    @Test
    fun countryCardKeepsCountryAndAmericanaOnly() {
        assertTrue(matches("Country & Americana", "Country Roads", "John Denver"))
        assertTrue(matches("Country & Americana", "Whiskey Glasses", "Morgan Wallen"))
        assertFalse(matches("Country & Americana", "আমি তোমায় ভালোবাসি"))
        assertFalse(matches("Country & Americana", "Bollywood Country Fusion", "Various"))
        assertFalse(matches("Country & Americana", "Shake It Off", "Taylor Swift"))
    }

    @Test
    fun westernGenreCardsRejectMismatchedRows() {
        assertTrue(matches("Jazz", "Blue in Green", "Miles Davis"))
        assertFalse(matches("Jazz", "Tum Hi Ho", "Arijit Singh"))
        assertTrue(matches("Metal", "Master of Puppets", "Metallica"))
        assertFalse(matches("Metal", "Shape of You", "Ed Sheeran"))
        assertTrue(matches("Hip-Hop", "Rap God", "Eminem"))
        assertTrue(matches("Hip-Hop", "Desi Kalakaar", "Yo Yo Honey Singh"))
        assertFalse(matches("Hip-Hop", "Country Roads", "John Denver"))
        assertTrue(matches("Electronic", "Faded", "Alan Walker"))
        assertTrue(matches("Dance", "Disco Classics", "Various"))
        assertTrue(matches("Indie", "Do I Wanna Know", "Arctic Monkeys"))
        assertTrue(matches("R&B", "I Will Always Love You", "Whitney Houston"))
        assertTrue(matches("Rock", "Bohemian Rhapsody", "Queen"))
        assertTrue(matches("Pop", "Shake It Off", "Taylor Swift"))
        assertFalse(matches("Pop", "Dior", "Pop Smoke"))
        assertFalse(matches("Pop", "Tum Hi Ho", "Arijit Singh"))
    }

    @Test
    fun latinAfricanArabicAndKpopCards() {
        assertTrue(matches("Latin", "Despacito", "Luis Fonsi"))
        assertFalse(matches("Latin", "Shake It Off", "Taylor Swift"))
        assertTrue(matches("African", "Essence", "Wizkid"))
        assertFalse(matches("African", "Believer", "Imagine Dragons"))
        assertTrue(matches("Arabic", "حبيبي", "Amr Diab"))
        assertTrue(matches("Arabic", "Habibi", "Amr Diab"))
        assertFalse(matches("Arabic", "Believer", "Imagine Dragons"))
        assertTrue(matches("K-Pop", "다이너마이트", "BTS"))
        assertTrue(matches("K-Pop", "Dynamite", "BTS"))
        assertFalse(matches("K-Pop", "Believer", "Imagine Dragons"))
    }

    @Test
    fun moodCardsAreProvenanceTrustedWithHardNegatives() {
        assertTrue(matches("Sleep", "Rain Sounds", "Nature"))
        assertFalse(matches("Sleep", "Rain Sounds", "Nature", provenance = false))
        assertFalse(matches("Sleep", "Club DJ Mix", "Various"))
        assertFalse(matches("Party", "Sleep Lullaby", "Various"))
        assertTrue(matches("Chill", "LoFi Beats", "Chillhop"))
    }

    @Test
    fun chartsCardIsAPopularityPromise() {
        assertTrue(matches("Charts", "Anything At All", "Anyone"))
        assertTrue(matches("Charts", "Top Hits 2026", "Various", provenance = false))
        assertFalse(matches("Charts", "Obscure Cut", "Unknown", provenance = false))
    }

    private fun item(
        title: String,
        subtitle: String,
        videoId: String?,
        cover: String? = null,
    ) = ShelfItem(
        title = title,
        subtitle = subtitle,
        thumbnailUrl = cover,
        videoId = videoId,
        browseId = null,
    )

    @Test
    fun shelfFilteringDropsMismatchedRowsShelvesAndKeepsDistinctBanglaSongs() {
        val shelves = listOf(
            HomeShelf(
                "Bollywood Instrumentals",
                listOf(item("Moonlight Sonata", "Beethoven", "v1")),
            ),
            HomeShelf(
                "Essentials",
                listOf(
                    item("Moonlight Sonata", "Beethoven", "v2"),
                    item("Tum Hi Ho", "Arijit Singh", "v3"),
                ),
            ),
            HomeShelf(
                "Empty After Filter",
                listOf(item("Believer", "Imagine Dragons", "v4")),
            ),
        )
        val filtered = ExploreCategoryFilter.filterShelves("Classical", shelves)
        assertEquals(listOf("Essentials"), filtered.map { it.title })
        assertEquals(listOf("v2"), filtered[0].items.map { it.videoId })

        // Distinct Bangla songs sharing a title never collapse.
        val bangla = listOf(
            HomeShelf(
                "Top Bangla Songs",
                listOf(
                    item("ভালোবাসা", "শিল্পী এক", "b1"),
                    item("ভালোবাসা", "শিল্পী দুই", "b2"),
                ),
            ),
        )
        val kept = ExploreCategoryFilter.filterShelves("Bengali", bangla)
        assertEquals(listOf("b1", "b2"), kept[0].items.map { it.videoId })
    }

    @Test
    fun coverComesFromAMatchingRowOnly() {
        val shelves = listOf(
            HomeShelf(
                "Essentials",
                listOf(
                    item("Tum Hi Ho", "Arijit Singh", "v1", cover = "https://img/wrong"),
                    item("Moonlight Sonata", "Beethoven", "v2", cover = "https://img/right"),
                ),
            ),
        )
        assertEquals(
            "https://img/right",
            ExploreCategoryFilter.coverUrl("Classical", shelves),
        )
        assertNull(
            ExploreCategoryFilter.coverUrl(
                "Classical",
                listOf(HomeShelf("X", listOf(item("Tum Hi Ho", "Arijit Singh", "v1", "https://img/wrong")))),
            ),
        )
    }

    @Test
    fun fallbackQueriesStayInsideTheCategory() {
        assertTrue(
            ExploreCategoryFilter.fallbackSongQueries("Classical")
                .all { it.contains("classical", ignoreCase = true) },
        )
        assertTrue(
            ExploreCategoryFilter.fallbackSongQueries("Bengali")
                .all { it.contains("Bangla", ignoreCase = true) },
        )
        assertTrue(
            ExploreCategoryFilter.fallbackSongQueries("Folk & acoustic")
                .all { it.contains("folk", ignoreCase = true) },
        )
        assertTrue(
            ExploreCategoryFilter.fallbackSongQueries("Country & Americana")
                .all { it.contains("country", ignoreCase = true) },
        )
    }
}
