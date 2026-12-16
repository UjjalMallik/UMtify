package com.music.bitchord

import com.music.bitchord.data.model.ArtistRef
import com.music.bitchord.data.model.BrowseItem
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.Song
import com.music.bitchord.ui.FallbackSpec
import com.music.bitchord.ui.artistHintFromSubtitle
import com.music.bitchord.ui.entityFallbackPageId
import com.music.bitchord.ui.fallbackSpecFromSyntheticId
import com.music.bitchord.ui.isEntityFallbackPageId
import com.music.bitchord.ui.mergeFallbackTracks
import com.music.bitchord.ui.selectAlbumFallbackCandidate
import com.music.bitchord.ui.selectPlaylistFallbackCandidate
import com.music.bitchord.ui.shelfItemTypeHint
import com.music.bitchord.ui.songArtistCredits
import com.music.bitchord.ui.songMatchesAlbum
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Navigation never fails: the pure rules behind opening an artist, album
 * or playlist by name when its browse id is missing or dead. Exactness is
 * the whole point — a fallback that opens a similar-but-wrong entity is
 * worse than the error page it replaced.
 */
class EntityNavigationFallbackTest {

    private fun song(
        id: String,
        title: String,
        artist: String,
        album: String? = null,
        localUri: String? = null,
        artistId: String? = null,
        artists: List<ArtistRef> = emptyList(),
    ) = Song(
        videoId = id,
        title = title,
        artist = artist,
        thumbnailUrl = null,
        albumName = album,
        localUri = localUri,
        artistId = artistId,
        artists = artists,
    )

    private fun browse(
        id: String,
        title: String,
        subtitle: String,
        type: BrowseType,
    ) = BrowseItem(browseId = id, title = title, subtitle = subtitle, thumbnailUrl = null, type = type)

    // ---- Album candidate disambiguation ----------------------------------

    @Test
    fun albumCandidateNeedsExactTitleAndArtist() {
        val candidates = listOf(
            browse("MPREb_other", "Greatest Hits", "Album • Cactus", BrowseType.ALBUM),
            browse("MPREb_live", "Greatest Hits (Live)", "Album • Fossils", BrowseType.ALBUM),
            browse("MPREb_right", "Greatest Hits", "Album • Fossils • 2001", BrowseType.ALBUM),
            browse("VLPL", "Greatest Hits", "Playlist • Fossils", BrowseType.PLAYLIST),
        )
        assertEquals(
            "MPREb_right",
            selectAlbumFallbackCandidate(candidates, "Greatest Hits", "Fossils")?.browseId,
        )
        // The dead id that brought us here is never re-opened.
        assertNull(
            selectAlbumFallbackCandidate(candidates, "Greatest Hits", "Fossils", excludeBrowseId = "MPREb_right"),
        )
        // A similar artist name is not the artist.
        assertNull(selectAlbumFallbackCandidate(candidates, "Greatest Hits", "Fossils Tribute"))
    }

    @Test
    fun albumCandidateWithoutArtistHintMustBeUnambiguous() {
        val one = listOf(browse("MPREb_1", "Ekla Ghar", "Album • Fossils", BrowseType.ALBUM))
        assertEquals("MPREb_1", selectAlbumFallbackCandidate(one, "Ekla Ghar", null)?.browseId)
        val two = one + browse("MPREb_2", "Ekla Ghar", "Album • Cactus", BrowseType.ALBUM)
        assertNull(selectAlbumFallbackCandidate(two, "Ekla Ghar", null))
    }

    // ---- Playlist candidate exactness ------------------------------------

    @Test
    fun playlistCandidateNeedsExactTitleAndOwnerWhenKnown() {
        val candidates = listOf(
            browse("VL1", "Chill Vibes", "Playlist • Someone Else", BrowseType.PLAYLIST),
            browse("VL2", "Chill Vibes 2024", "Playlist • Ujjal", BrowseType.PLAYLIST),
            browse("VL3", "Chill Vibes", "Playlist • Ujjal • 12 songs", BrowseType.PLAYLIST),
        )
        assertEquals(
            "VL3",
            selectPlaylistFallbackCandidate(candidates, "Chill Vibes", "Ujjal")?.browseId,
        )
        assertNull(selectPlaylistFallbackCandidate(candidates, "Chill Vibes", "Nobody"))
        // Without an owner, repeated exact titles are ambiguous.
        assertNull(selectPlaylistFallbackCandidate(candidates, "Chill Vibes", null))
        assertEquals(
            "VL1",
            selectPlaylistFallbackCandidate(candidates.take(1), "Chill Vibes", null)?.browseId,
        )
    }

    // ---- songMatchesAlbum -------------------------------------------------

    @Test
    fun songMatchesAlbumNeedsExactAlbumAndArtist() {
        val track = song("1", "Ekla Ghar", "Fossils", album = "Ekla Ghar")
        assertTrue(songMatchesAlbum(track, "ekla ghar", "Fossils"))
        assertTrue(songMatchesAlbum(track, "Ekla Ghar", null))
        assertFalse(songMatchesAlbum(track, "Ekla Ghar (Remastered)", "Fossils"))
        assertFalse(songMatchesAlbum(track, "Ekla Ghar", "Cactus"))
        assertFalse(songMatchesAlbum(song("2", "X", "Fossils"), "Ekla Ghar", "Fossils"))
        // A collaboration credit still counts for its named artist.
        val duet = song("3", "Duet", "Fossils, Guest", album = "Ekla Ghar")
        assertTrue(songMatchesAlbum(duet, "Ekla Ghar", "Guest"))
    }

    // ---- Synthetic id round-trip ------------------------------------------

    @Test
    fun syntheticIdsRoundTripThroughSpec() {
        val album = FallbackSpec(BrowseType.ALBUM, "Ekla Ghar", "Fossils")
        assertEquals("album-fallback:ekla ghar|fossils", album.syntheticPageId)
        assertTrue(isEntityFallbackPageId(album.syntheticPageId))
        val albumBack = fallbackSpecFromSyntheticId(album.syntheticPageId, "Ekla Ghar", "Fossils")
        assertEquals(BrowseType.ALBUM, albumBack?.type)
        assertEquals("Ekla Ghar", albumBack?.name)
        assertEquals("Fossils", albumBack?.artistHint)

        val playlist = FallbackSpec(BrowseType.PLAYLIST, "Chill Vibes", "Ujjal")
        assertEquals("playlist-fallback:chill vibes", playlist.syntheticPageId)
        val playlistBack = fallbackSpecFromSyntheticId(
            playlist.syntheticPageId, "Chill Vibes", "Playlist • Ujjal",
        )
        assertEquals(BrowseType.PLAYLIST, playlistBack?.type)
        assertEquals("Ujjal", playlistBack?.artistHint)

        val artist = FallbackSpec(BrowseType.ARTIST, "Fossils")
        assertEquals("artist-fallback:fossils", artist.syntheticPageId)
        assertEquals(
            "Fossils",
            fallbackSpecFromSyntheticId(artist.syntheticPageId, "Fossils", "Artist")?.name,
        )

        // Real ids are not synthetic, and derive no spec.
        assertFalse(isEntityFallbackPageId("MPREb_123"))
        assertNull(fallbackSpecFromSyntheticId("MPREb_123", "Ekla Ghar", "Fossils"))
        assertEquals(
            entityFallbackPageId(BrowseType.ALBUM, "Ekla Ghar", "Fossils"),
            album.syntheticPageId,
        )
    }

    // ---- Merge with seed songs --------------------------------------------

    @Test
    fun albumMergeSeedsFirstThenMatchingSourcesOnly() {
        val seed = song("seed", "Seed Song", "Fossils", album = "Ekla Ghar")
        val spec = FallbackSpec(BrowseType.ALBUM, "Ekla Ghar", "Fossils", seedSongs = listOf(seed))
        val merged = mergeFallbackTracks(
            spec = spec,
            local = listOf(
                song("", "Local Song", "Fossils", album = "Ekla Ghar", localUri = "content://1"),
                song("", "Wrong Album", "Fossils", album = "Other", localUri = "content://2"),
                song("", "Wrong Artist", "Cactus", album = "Ekla Ghar", localUri = "content://3"),
            ),
            downloaded = listOf(song("dl1", "Downloaded Song", "Fossils", album = "Ekla Ghar")),
            streaming = listOf(
                song("seed", "Seed Song", "Fossils", album = "Ekla Ghar"),
                song("st1", "Streaming Song", "Fossils", album = "Ekla Ghar"),
            ),
        )
        assertEquals(
            listOf("Seed Song", "Local Song", "Downloaded Song", "Streaming Song"),
            merged.map { it.title },
        )
    }

    @Test
    fun playlistMergeTakesSeedsAndDownloadedCollectionOnly() {
        val seed = song("seed", "Seed Song", "Fossils")
        val spec = FallbackSpec(BrowseType.PLAYLIST, "Chill Vibes", "Ujjal", seedSongs = listOf(seed))
        val merged = mergeFallbackTracks(
            spec = spec,
            local = listOf(song("", "Local Guess", "Fossils", localUri = "content://1")),
            downloaded = listOf(song("dl1", "Collection Song", "Cactus")),
            streaming = listOf(song("st1", "Streaming Guess", "Fossils")),
        )
        assertEquals(listOf("Seed Song", "Collection Song"), merged.map { it.title })
    }

    @Test
    fun artistMergeSeedsFirstAndDedupes() {
        val seed = song("seed", "Seed Song", "Fossils")
        val spec = FallbackSpec(BrowseType.ARTIST, "Fossils", seedSongs = listOf(seed))
        val merged = mergeFallbackTracks(
            spec = spec,
            local = listOf(song("", "Seed Song", "Fossils", localUri = "content://1")),
            downloaded = emptyList(),
            streaming = listOf(song("st1", "Other Song", "Fossils, Guest")),
        )
        assertEquals(listOf("Seed Song", "Other Song"), merged.map { it.title })
    }

    // ---- Per-credit rows ---------------------------------------------------

    @Test
    fun perCreditRowsFromStatedArtists() {
        val track = song(
            "1", "Duet", "Fossils, Guest",
            artists = listOf(ArtistRef("Fossils", "UC1"), ArtistRef("Guest", null)),
        )
        assertEquals(
            listOf(ArtistRef("Fossils", "UC1"), ArtistRef("Guest", null)),
            songArtistCredits(track),
        )
    }

    @Test
    fun perCreditRowsSplitCreditLineKeepingLeadId() {
        val track = song("1", "Duet", "Fossils & Guest feat. Third", artistId = "UC1")
        assertEquals(
            listOf(
                ArtistRef("Fossils", "UC1"),
                ArtistRef("Guest", null),
                ArtistRef("Third", null),
            ),
            songArtistCredits(track),
        )
        // A single local credit still offers its row, id or not.
        assertEquals(
            listOf(ArtistRef("Local Artist", null)),
            songArtistCredits(song("2", "Local Song", "Local Artist")),
        )
        assertTrue(songArtistCredits(song("3", "No Credit", "")).isEmpty())
    }

    // ---- Subtitle hints -----------------------------------------------------

    @Test
    fun subtitleHintAndShelfType() {
        assertEquals("Fossils", artistHintFromSubtitle("Album • Fossils • 2001", BrowseType.ALBUM))
        assertEquals("Fossils", artistHintFromSubtitle("Fossils", BrowseType.ALBUM))
        assertEquals("Ujjal", artistHintFromSubtitle("Playlist • Ujjal • 12 songs", BrowseType.PLAYLIST))
        assertNull(artistHintFromSubtitle("Album • 2001", BrowseType.ALBUM))
        assertNull(artistHintFromSubtitle("Playlist • 12 songs", BrowseType.PLAYLIST))
        assertNull(artistHintFromSubtitle("Artist", BrowseType.ARTIST))

        assertEquals(BrowseType.ALBUM, shelfItemTypeHint("Album • Fossils"))
        assertEquals(BrowseType.ALBUM, shelfItemTypeHint("Single • Fossils"))
        assertEquals(BrowseType.ARTIST, shelfItemTypeHint("Artist"))
        assertEquals(BrowseType.PLAYLIST, shelfItemTypeHint("Playlist • Ujjal"))
        assertNull(shelfItemTypeHint("Fossils"))
    }
}
