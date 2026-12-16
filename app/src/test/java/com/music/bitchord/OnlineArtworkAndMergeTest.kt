package com.music.bitchord

import com.music.bitchord.data.artwork.OnlineArtworkStore
import com.music.bitchord.data.model.BrowseItem
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.stats.DayStats
import com.music.bitchord.data.stats.TrackEntry
import com.music.bitchord.data.stats.mergeSameRecordings
import com.music.bitchord.data.stats.recordingKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Online cover keys/matching and the Most Played / Replay deduplication:
 * the same recording heard under catalogue and device ids is one row with
 * summed plays; a remix or a different artist is not.
 */
class OnlineArtworkAndMergeTest {

    @Test
    fun `online keys are title plus artist, never title alone`() {
        val a = OnlineArtworkStore.trackKey("Mast Kalander", "Artist One")
        val b = OnlineArtworkStore.trackKey("Mast Kalander", "Artist Two")
        assertTrue(a != null && b != null)
        assertNotEquals(a, b)
        // Lead-artist credit forms agree; packaging does not change identity.
        assertEquals(
            OnlineArtworkStore.trackKey("Mast Kalander", "Artist One & Guest"),
            OnlineArtworkStore.trackKey("Mast Kalander (Official Audio)", "Artist One"),
        )
        // A remix is a different recording with a different sleeve.
        assertNotEquals(
            a,
            OnlineArtworkStore.trackKey("Mast Kalander (Remix)", "Artist One"),
        )
        // Album keys live in their own namespace.
        assertNotEquals(
            OnlineArtworkStore.trackKey("Aamar Gaan", "Artist One"),
            OnlineArtworkStore.albumKey("Aamar Gaan", "Artist One"),
        )
        // Unidentifiable rows never fetch.
        assertNull(OnlineArtworkStore.trackKey("Mast Kalander", "Unknown Artist"))
        assertNull(OnlineArtworkStore.trackKey("", "Artist One"))
        assertNull(OnlineArtworkStore.albumKey("Aamar Gaan", ""))
    }

    @Test
    fun `negative cache suppresses retries only within its ttl`() {
        val now = 1_000_000_000L
        assertTrue(OnlineArtworkStore.isNegativeCacheFresh(now - 1_000, now))
        assertFalse(
            OnlineArtworkStore.isNegativeCacheFresh(
                now - OnlineArtworkStore.NEGATIVE_TTL_MS - 1, now,
            ),
        )
        assertFalse(OnlineArtworkStore.isNegativeCacheFresh(0L, now))
        assertFalse(OnlineArtworkStore.isNegativeCacheFresh(now + 1_000, now))
    }

    @Test
    fun `album matcher requires album title and artist`() {
        val items = listOf(
            BrowseItem(
                browseId = "wrong-artist",
                title = "Aamar Gaan",
                subtitle = "Album • Someone Else • 2020",
                thumbnailUrl = "https://example.com/wrong.jpg",
                type = BrowseType.ALBUM,
            ),
            BrowseItem(
                browseId = "right",
                title = "Aamar Gaan",
                subtitle = "Album • Artist One • 2021",
                thumbnailUrl = "https://example.com/right.jpg",
                type = BrowseType.ALBUM,
            ),
            BrowseItem(
                browseId = "single",
                title = "Aamar Gaan",
                subtitle = "Single • Artist One",
                thumbnailUrl = "https://example.com/single.jpg",
                type = BrowseType.OTHER,
            ),
        )
        assertEquals(
            "right",
            OnlineArtworkStore.bestAlbumMatch(items, "Aamar Gaan", "Artist One")?.browseId,
        )
        assertNull(OnlineArtworkStore.bestAlbumMatch(items, "Aamar Gaan", "Nobody"))
        assertNull(OnlineArtworkStore.bestAlbumMatch(items, "Other Album", "Artist One"))
        assertEquals("Artist One", OnlineArtworkStore.albumCredit("Album • Artist One • 2021"))
    }

    private fun entry(
        id: String,
        title: String,
        artist: String,
        plays: Int,
        ms: Long,
        art: String? = null,
        last: Long = 0L,
    ) = TrackEntry(
        id = id, title = title, artist = artist, art = art,
        ms = ms, plays = plays, last = last,
        days = mutableMapOf("2026-12-01" to DayStats(ms = ms, plays = plays)),
    )

    @Test
    fun `same recording under catalogue and device ids merges with summed plays`() {
        // The reported case: Mast Kalander twice, 6x and 5x.
        val merged = mergeSameRecordings(
            listOf(
                entry(
                    id = "abcdefghijk", title = "Mast Kalander", artist = "Artist One",
                    plays = 6, ms = 6_000, art = "https://example.com/cover.jpg", last = 100,
                ),
                entry(
                    id = "content://media/external/audio/media/42",
                    title = "Mast Kalander", artist = "Artist One & Guest",
                    plays = 5, ms = 5_000, art = "local_art://content://media/42", last = 200,
                ),
                entry(
                    id = "/storage/emulated/0/Music/Mast Kalander.mp3",
                    title = "Mast Kalander", artist = "Artist One",
                    plays = 1, ms = 1_000, last = 50,
                ),
            ),
        )
        assertEquals(1, merged.size)
        assertEquals(12, merged.single().plays)
        assertEquals(12_000L, merged.single().ms)
        assertEquals(200L, merged.single().last)
        // Catalogue id is the representative; best art wins.
        assertEquals("abcdefghijk", merged.single().id)
        assertEquals("https://example.com/cover.jpg", merged.single().art)
        assertEquals(12, merged.single().days["2026-12-01"]?.plays)
    }

    @Test
    fun `different artist and remix variants do not merge`() {
        val merged = mergeSameRecordings(
            listOf(
                entry("aaaaaaaaaaa", "Mast Kalander", "Artist One", 6, 6_000),
                entry("bbbbbbbbbbb", "Mast Kalander", "Artist Two", 5, 5_000),
                entry("ccccccccccc", "Mast Kalander (Remix)", "Artist One", 4, 4_000),
                entry("ddddddddddd", "Mast Kalander (Live)", "Artist One", 3, 3_000),
            ),
        )
        assertEquals(4, merged.size)
        assertNotEquals(
            recordingKey("Mast Kalander", "Artist One"),
            recordingKey("Mast Kalander (Remix)", "Artist One"),
        )
        assertNull(recordingKey("Mast Kalander", "Unknown Artist"))
    }
}
