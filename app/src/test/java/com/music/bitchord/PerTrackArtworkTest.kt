package com.music.bitchord

import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.ui.components.ArtworkProvenance
import com.music.bitchord.ui.components.artworkIdentityKey
import com.music.bitchord.ui.components.chooseInitialLocalArtwork
import com.music.bitchord.ui.components.isAlbumArtUri
import com.music.bitchord.ui.components.isUmtifyDownloadPath
import com.music.bitchord.ui.components.isLocalImageFileUrl
import com.music.bitchord.ui.components.isLocalArtUrl as isLocalArtUrlForTest
import com.music.bitchord.ui.components.noArtVetoApplies
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the stuck download cover: sequential tracks from
 * `Music/UMtify` (Elo Elo -> Patola -> Banjaara Mai Tera) kept the first
 * track's artwork and palette because folder-grouped MediaStore art was
 * used and then persisted per-track.
 */
class PerTrackArtworkTest {

    @Test
    fun `albumart uris are recognised and never used as track art`() {
        assertTrue(isAlbumArtUri("content://media/external/audio/albumart/12345"))
        assertTrue(isAlbumArtUri("content://media/external/audio/albumart"))
        assertFalse(isAlbumArtUri("content://media/external/audio/media/12345"))
        assertFalse(isAlbumArtUri("https://example.test/cover.jpg"))
        assertNull("content://media/external/audio/albumart/12345".artworkAt(720))
        val song = Song(
            videoId = "patola",
            title = "Patola",
            artist = "Artist",
            thumbnailUrl = "content://media/external/audio/albumart/999",
            localUri = "content://media/external/audio/media/42",
        )
        assertNull(song.artworkAt(720))
    }

    @Test
    fun `umtify download paths are recognised in all forms`() {
        assertTrue(isUmtifyDownloadPath("/storage/emulated/0/Music/UMtify/Elo Elo.opus"))
        assertTrue(isUmtifyDownloadPath("Music/UMtify/Patola.m4a"))
        assertTrue(isUmtifyDownloadPath("Music/UMtify/"))
        assertTrue(isUmtifyDownloadPath("/storage/emulated/0/Music/BitChord/old.mp3"))
        assertTrue(
            isUmtifyDownloadPath(
                "content://com.android.externalstorage.documents/tree/" +
                    "primary%3AMusic%2FUMtify/document/primary%3AMusic%2FUMtify%2FPatola.m4a",
            ),
        )
        assertFalse(isUmtifyDownloadPath("/storage/emulated/0/Music/Albums/Patola.m4a"))
        assertFalse(isUmtifyDownloadPath("/storage/emulated/0/Download/UMtify/Patola.m4a"))
        assertFalse(isUmtifyDownloadPath("content://media/external/audio/media/42"))
        assertFalse(isUmtifyDownloadPath(null))
    }

    @Test
    fun `system art is forbidden for every local file, not just downloads`() {
        // No provenance value exists for folder-grouped system art any
        // more: loadThumbnail/albumart cannot be represented, let alone
        // persisted, for ordinary local files or UMtify downloads alike.
        assertEquals(
            listOf("EMBEDDED", "SIDECAR", "ONLINE"),
            ArtworkProvenance.entries.map { it.name },
        )
        // An albumart thumbnail is discarded and extraction is per-file.
        assertEquals(
            "local_art://content://media/external/audio/media/7",
            chooseInitialLocalArtwork(
                null,
                "content://media/external/audio/albumart/999",
                null,
                "content://media/external/audio/media/7",
            ),
        )
        assertFalse(isLocalArtUrlForTest("content://media/external/audio/albumart/999"))
    }

    @Test
    fun `identity changes for sequential downloads and same id different file`() {
        val elo = artworkIdentityKey(
            "elo", "content://media/external/audio/media/1",
            "/storage/emulated/0/Music/UMtify/Elo Elo.opus", null,
        )
        val patola = artworkIdentityKey(
            "patola", "content://media/external/audio/media/2",
            "/storage/emulated/0/Music/UMtify/Patola.opus", null,
        )
        val banjaara = artworkIdentityKey(
            "banjaara", "content://media/external/audio/media/3",
            "/storage/emulated/0/Music/UMtify/Banjaara Mai Tera.opus", null,
        )
        assertNotEquals(elo, patola)
        assertNotEquals(patola, banjaara)
        // Same catalogue id, re-downloaded as a different file: re-resolve.
        val redownloaded = artworkIdentityKey(
            "elo", "content://media/external/audio/media/9",
            "/storage/emulated/0/Music/UMtify/Elo Elo (1).opus", null,
        )
        assertNotEquals(elo, redownloaded)
    }

    @Test
    fun `initial art prefers sidecar then cache then embedded extraction`() {
        val sidecar = "file:///data/files/download-artwork/abc.jpg"
        assertEquals(
            sidecar,
            chooseInitialLocalArtwork(null, sidecar, "file:///cache/poisoned.jpg", "content://media/1"),
        )
        assertEquals(
            "file:///cache/extracted.jpg",
            chooseInitialLocalArtwork(null, "https://example.test/cover.jpg", "file:///cache/extracted.jpg", "content://media/1"),
        )
        assertEquals(
            "local_art://content://media/external/audio/media/2",
            chooseInitialLocalArtwork(
                null,
                "content://media/external/audio/albumart/999",
                null,
                "content://media/external/audio/media/2",
            ),
        )
        assertEquals(
            "file:///custom.jpg",
            chooseInitialLocalArtwork("file:///custom.jpg", sidecar, null, "content://media/1"),
        )
        // Persisted online cover outranks an extraction attempt, but not
        // extracted/sidecar art already in hand.
        val online = "file:///data/files/online-art/abc.jpg"
        assertEquals(
            online,
            chooseInitialLocalArtwork(null, null, null, "content://media/1", onlineArt = online),
        )
        assertEquals(
            "file:///cache/extracted.jpg",
            chooseInitialLocalArtwork(
                null, null, "file:///cache/extracted.jpg", "content://media/1",
                onlineArt = online,
            ),
        )
    }

    @Test
    fun `saved sidecar outranks the persisted no-art verdict`() {
        // The Banjaara/Patola/Pagol/Elo Elo case: embedded extraction
        // failed on Opus/WebM and was persisted, but the sidecar exists.
        assertFalse(
            noArtVetoApplies(isKnownNoArt = true, hasSidecarFile = true, hasCachedBitmap = false),
        )
        assertFalse(
            noArtVetoApplies(isKnownNoArt = true, hasSidecarFile = false, hasCachedBitmap = true),
        )
        assertTrue(
            noArtVetoApplies(isKnownNoArt = true, hasSidecarFile = false, hasCachedBitmap = false),
        )
        assertFalse(
            noArtVetoApplies(isKnownNoArt = false, hasSidecarFile = false, hasCachedBitmap = false),
        )
    }

    @Test
    fun `sidecar image files are recognised by track id and hash names`() {
        assertTrue(isLocalImageFileUrl("file:///data/files/download-artwork/patola123.jpg"))
        assertTrue(isLocalImageFileUrl("/data/files/download-artwork/abc.png"))
        assertFalse(isLocalImageFileUrl("https://example.test/cover.jpg"))
        assertFalse(isLocalImageFileUrl("content://media/external/audio/media/42"))
        assertFalse(isLocalImageFileUrl("local_art://content://media/external/audio/media/42"))
        assertFalse(isLocalImageFileUrl(null))
    }

    @Test
    fun `low resolution remote thumbnails upgrade to 544`() {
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
        // hqdefault already exists for every video; maxres is player-size.
        assertEquals(
            "https://i.ytimg.com/vi/example/hqdefault.jpg",
            "https://i.ytimg.com/vi/example/hqdefault.jpg".artworkAt(544),
        )
        assertEquals(
            "https://i.ytimg.com/vi/example/maxresdefault.jpg",
            "https://i.ytimg.com/vi/example/default.jpg".artworkAt(1080),
        )
    }
}
