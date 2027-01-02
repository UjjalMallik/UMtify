package com.music.bitchord.data.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ModelsTest {
    @Test
    fun durationIsSharedAcrossTargets() {
        assertEquals(225_000L, "3:45".durationMillis())
        assertEquals(3_723_000L, "1:02:03".durationMillis())
        assertEquals(0L, "not-a-duration".durationMillis())
        assertEquals(0L, null.durationMillis())
    }

    @Test
    fun artworkSizeHintIsSharedAcrossTargets() {
        assertEquals(
            "https://example.test/w720-h720.jpg",
            "https://example.test/w120-h120.jpg".artworkAt(720),
        )
        assertEquals(
            "https://example.test/w1080-h1080.jpg",
            "https://example.test/w60-h60.jpg".artworkAt(1080),
        )
        assertEquals(
            "https://lh3.googleusercontent.com/cover=s1080.jpg",
            "https://lh3.googleusercontent.com/cover=s120.jpg".artworkAt(1080),
        )
        assertEquals(
            "https://i.ytimg.com/vi/example/maxresdefault.jpg",
            "https://i.ytimg.com/vi/example/hqdefault.jpg".artworkAt(1080),
        )
        assertEquals(
            "https://i.ytimg.com/vi/example/maxresdefault.jpg",
            "https://i.ytimg.com/vi/example/default.jpg".artworkAt(1200),
        )
        assertEquals(
            "https://example.test/cover=w1200-h1200-l90-rj",
            "https://example.test/cover=w120-h120-l90-rj".artworkAt(1200),
        )
        // Row/card size: low-res hints upgrade to the 544 square, and
        // tiny ytimg renditions to hqdefault (maxres may not exist).
        assertEquals(
            "https://example.test/w544-h544.jpg",
            "https://example.test/w60-h60.jpg".artworkAt(544),
        )
        assertEquals(
            "https://example.test/w544-h544.jpg",
            "https://example.test/w120-h120.jpg".artworkAt(544),
        )
        assertEquals(
            "https://i.ytimg.com/vi/example/hqdefault.jpg",
            "https://i.ytimg.com/vi/example/default.jpg".artworkAt(544),
        )
        assertEquals(
            "https://i.ytimg.com/vi/example/hqdefault.jpg",
            "https://i.ytimg.com/vi/example/mqdefault.jpg".artworkAt(544),
        )
        assertEquals("https://example.test/cover.jpg", "https://example.test/cover.jpg".artworkAt(720))
        assertEquals(
            "https://yt3.ggpht.com/ytc/AIdro_x123=s512-c-k-c0x00ffffff-no-rj",
            "https://yt3.ggpht.com/ytc/AIdro_x123=s88-c-k-c0x00ffffff-no-rj".artworkAt(512),
        )
        assertEquals(
            "https://lh3.googleusercontent.com/a/ACg8oc=s512-c",
            "https://lh3.googleusercontent.com/a/ACg8oc=s96-c".artworkAt(512),
        )
        assertEquals(
            "https://example.test/cover=s88.jpg",
            "https://example.test/cover=s88.jpg".artworkAt(512),
        )
        assertEquals(
            "https://notggpht.com/avatar=s88.jpg",
            "https://notggpht.com/avatar=s88.jpg".artworkAt(512),
        )
    }

    private fun album(id: String) = ShelfItem(id, "", null, null, id)
    private fun song(id: String) = ShelfItem(id, "", null, id, null)

    @Test
    fun aReorderedReleaseShelfUnderAnotherTitleIsARepeat() {
        val albums = HomeShelf("Albums & singles", (1..10).map { album("a$it") })
        val reordered = HomeShelf("New albums & singles", (10 downTo 2).map { album("a$it") } + album("b"))
        val other = HomeShelf("Charts", (1..10).map { album("c$it") } + album("a1"))
        assertEquals(listOf(other), listOf(reordered, other).withoutRepeatsOf(listOf(albums)))
        assertEquals(listOf(albums), listOf(albums, reordered).withoutRepeatsOf(emptyList()))
    }

    @Test
    fun songShelvesAndAFewSharedAlbumsAreKept() {
        val recents = HomeShelf("Recents", (1..10).map { song("s$it") })
        val listenAgain = HomeShelf("Listen again", (1..10).map { song("s$it") } + album("a1") + album("a2"))
        val albums = HomeShelf("Albums & singles", (1..10).map { album("a$it") })
        assertEquals(listOf(listenAgain), listOf(listenAgain).withoutRepeatsOf(listOf(recents, albums)))
    }

    @Test
    fun podcastContentRejectsMusicAndAcceptsExplicitPodcastItems() {
        val episode = Song("episode", "Episode 12", "Daily Tech Podcast", null)
        val musicLabelEpisode = Song("label", "Episode 12", "T-Series", null, isPodcast = true)
        val soundtrack = Song("soundtrack", "Theme (From \"Film\")", "Studio", null, isPodcast = true)

        assertTrue(PodcastContentFilter.isPodcastSong(episode))
        assertFalse(PodcastContentFilter.isPodcastSong(musicLabelEpisode))
        assertFalse(PodcastContentFilter.isPodcastSong(soundtrack))
        assertTrue(PodcastContentFilter.isPodcastShelfItem(ShelfItem("Show", "", null, null, "MPSP123")))
        assertTrue(PodcastContentFilter.isPodcastShelfItem(ShelfItem("New Episodes", "", null, null, "VLNEW")))
        assertFalse(PodcastContentFilter.isPodcastShelfItem(ShelfItem("Film Album", "Sony Music", null, null, "MPRE123")))
    }
}
