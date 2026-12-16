package com.music.bitchord

import com.music.bitchord.data.model.ArtistRef
import com.music.bitchord.data.model.BrowseItem
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.stats.TASTE_REFRESH_DEBOUNCE_MS
import com.music.bitchord.data.stats.debouncedTasteActions
import com.music.bitchord.ui.artistFallbackPageId
import com.music.bitchord.ui.isArtistFallbackPageId
import com.music.bitchord.ui.mergeArtistFallbackTracks
import com.music.bitchord.ui.selectArtistFallbackCandidate
import com.music.bitchord.ui.songMatchesArtist
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The remaining Home/player polish: the favorite-artists `browseId`
 * fallback (a tap never dead-ends) and the debounced taste-revision shelf
 * refresh (rapid like/un-like/dislike/skip taps coalesce into one update).
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class HomePlayerPolishTest {

    private fun song(
        id: String,
        title: String,
        artist: String,
        localUri: String? = null,
        artists: List<ArtistRef> = emptyList(),
    ) = Song(
        videoId = id,
        title = title,
        artist = artist,
        thumbnailUrl = null,
        localUri = localUri,
        artists = artists,
    )

    // ---- Artist matching -------------------------------------------------

    @Test
    fun exactCreditMatchesIgnoringCaseAndAccents() {
        assertTrue(songMatchesArtist(song("1", "Tum Hi Ho", "Arijit Singh"), "arijit singh"))
        assertTrue(songMatchesArtist(song("2", "Song", "Beyoncé"), "Beyonce"))
    }

    @Test
    fun collaborationCreditsMatchAnyNamedArtist() {
        val track = song("1", "Duet", "Arijit Singh, Shreya Ghoshal & Pritam")
        assertTrue(songMatchesArtist(track, "Arijit Singh"))
        assertTrue(songMatchesArtist(track, "Shreya Ghoshal"))
        assertTrue(songMatchesArtist(track, "Pritam"))
        assertTrue(
            songMatchesArtist(song("2", "Song", "Lead feat. Guest"), "Guest"),
        )
    }

    @Test
    fun artistNameContainingSeparatorStillMatchesWhole() {
        assertTrue(
            songMatchesArtist(song("1", "Bridge", "Simon & Garfunkel"), "Simon & Garfunkel"),
        )
    }

    @Test
    fun topicChannelAndArtistRefsMatch() {
        assertTrue(songMatchesArtist(song("1", "Song", "Fossils - Topic"), "Fossils"))
        assertTrue(
            songMatchesArtist(
                song(
                    "2",
                    "Song",
                    "Someone Else",
                    artists = listOf(ArtistRef(name = "Fossils", browseId = "UC1")),
                ),
                "Fossils",
            ),
        )
    }

    @Test
    fun similarNamesDoNotMatch() {
        assertFalse(songMatchesArtist(song("1", "Song", "White 2115"), "2115"))
        assertFalse(songMatchesArtist(song("2", "Song", "Arijit Singhania"), "Arijit Singh"))
        assertFalse(songMatchesArtist(song("3", "Song", "Fossils"), ""))
        assertFalse(songMatchesArtist(song("4", "Song", ""), "Fossils"))
    }

    // ---- Fallback track merge --------------------------------------------

    @Test
    fun mergeOrdersLocalThenDownloadedThenStreamingAndFiltersStrangers() {
        val merged = mergeArtistFallbackTracks(
            artistName = "Fossils",
            local = listOf(
                song("", "Local Song", "Fossils", localUri = "content://1"),
                song("", "Other", "Cactus", localUri = "content://2"),
            ),
            downloaded = listOf(song("dl1", "Downloaded Song", "Fossils")),
            streaming = listOf(
                song("st1", "Streaming Song", "Fossils"),
                song("st2", "Not Theirs", "Fossils Tribute Band"),
            ),
        )
        assertEquals(
            listOf("Local Song", "Downloaded Song", "Streaming Song"),
            merged.map { it.title },
        )
    }

    @Test
    fun mergeShowsSameRecordingOnceInItsMostLocalForm() {
        val merged = mergeArtistFallbackTracks(
            artistName = "Fossils",
            local = listOf(song("", "Ekla Ghar", "Fossils", localUri = "content://1")),
            downloaded = listOf(song("dl1", "Ekla Ghar", "Fossils")),
            streaming = listOf(
                song("dl1", "Ekla Ghar", "Fossils"),
                song("st9", "Another Song", "Fossils, Guest"),
            ),
        )
        assertEquals(listOf("Ekla Ghar", "Another Song"), merged.map { it.title })
        assertEquals("content://1", merged.first().localUri)
    }

    @Test
    fun mergeRespectsLimitAndBlankArtist() {
        val many = (1..10).map { song("s$it", "Song $it", "Fossils") }
        assertEquals(
            3,
            mergeArtistFallbackTracks("Fossils", emptyList(), emptyList(), many, limit = 3).size,
        )
        assertTrue(
            mergeArtistFallbackTracks(" ", many, many, many).isEmpty(),
        )
    }

    // ---- Search resolution ------------------------------------------------

    private fun browse(id: String, title: String, type: BrowseType = BrowseType.ARTIST) =
        BrowseItem(browseId = id, title = title, subtitle = "Artist", thumbnailUrl = null, type = type)

    @Test
    fun candidateIsTheExactArtistOnly() {
        val candidates = listOf(
            browse("UC-white", "White 2115"),
            browse("MPRE-album", "2115", BrowseType.ALBUM),
            browse("UC-real", "2115"),
        )
        assertEquals(
            "UC-real",
            selectArtistFallbackCandidate(candidates, "2115")?.browseId,
        )
    }

    @Test
    fun candidateNeverReusesTheFailedIdOrAFallbackId() {
        val candidates = listOf(
            browse("UC-failed", "Fossils"),
            browse(artistFallbackPageId("Fossils"), "Fossils"),
            browse("", "Fossils"),
        )
        assertNull(
            selectArtistFallbackCandidate(candidates, "Fossils", excludeBrowseId = "UC-failed"),
        )
        assertEquals(
            "UC-failed",
            selectArtistFallbackCandidate(candidates, "Fossils")?.browseId,
        )
    }

    @Test
    fun fallbackPageIdIsStableAndRecognisable() {
        val id = artistFallbackPageId("  Arijit   Singh ")
        assertEquals(artistFallbackPageId("arijit singh"), id)
        assertTrue(isArtistFallbackPageId(id))
        assertFalse(isArtistFallbackPageId("UC123"))
        assertFalse(isArtistFallbackPageId(null))
    }

    // ---- Debounced taste refresh ------------------------------------------

    @Test
    fun initialRevisionDoesNotRefresh() = runTest {
        val revisions = MutableStateFlow(7L)
        val seen = mutableListOf<Long>()
        val job = launch { revisions.debouncedTasteActions().collect { seen += it } }
        advanceTimeBy(TASTE_REFRESH_DEBOUNCE_MS * 5)
        runCurrent()
        assertTrue(seen.isEmpty())
        job.cancel()
    }

    @Test
    fun rapidActionsCoalesceIntoOneRefreshAfterTwoSecondsQuiet() = runTest {
        val revisions = MutableStateFlow(0L)
        val seen = mutableListOf<Long>()
        val job = launch { revisions.debouncedTasteActions().collect { seen += it } }
        runCurrent()

        // Like, un-like, dislike, skip — a burst inside the window.
        revisions.value = 1L
        advanceTimeBy(500)
        revisions.value = 2L
        advanceTimeBy(500)
        revisions.value = 3L
        advanceTimeBy(500)
        revisions.value = 4L

        advanceTimeBy(TASTE_REFRESH_DEBOUNCE_MS - 1)
        runCurrent()
        assertTrue("no refresh before the quiet window ends", seen.isEmpty())

        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf(4L), seen)
        job.cancel()
    }

    @Test
    fun aLaterBurstRefreshesAgainOnce() = runTest {
        val revisions = MutableStateFlow(0L)
        val seen = mutableListOf<Long>()
        val job = launch { revisions.debouncedTasteActions().collect { seen += it } }
        runCurrent()

        revisions.value = 1L
        advanceTimeBy(TASTE_REFRESH_DEBOUNCE_MS)
        runCurrent()
        assertEquals(listOf(1L), seen)

        revisions.value = 2L
        advanceTimeBy(300)
        revisions.value = 3L
        advanceTimeBy(TASTE_REFRESH_DEBOUNCE_MS)
        runCurrent()
        assertEquals(listOf(1L, 3L), seen)
        job.cancel()
    }
}
