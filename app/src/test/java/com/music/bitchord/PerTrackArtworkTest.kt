package com.music.bitchord

import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.ui.components.ArtworkProvenance
import com.music.bitchord.ui.components.artworkIdentityKey
import com.music.bitchord.ui.components.chooseInitialLocalArtwork
import com.music.bitchord.ui.components.isAlbumArtUri
import com.music.bitchord.ui.components.isUmtifyDownloadPath
import com.music.bitchord.ui.components.mayPersistArtwork
import com.music.bitchord.ui.components.mayUseSystemArtwork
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
    fun `only embedded or sidecar art may be persisted`() {
        assertTrue(mayPersistArtwork(ArtworkProvenance.EMBEDDED))
        assertTrue(mayPersistArtwork(ArtworkProvenance.SIDECAR))
        assertFalse(mayPersistArtwork(ArtworkProvenance.SYSTEM_THUMBNAIL))
        assertFalse(mayPersistArtwork(ArtworkProvenance.ALBUM_ART))
        // System art is never acceptable for a UMtify download at all.
        assertFalse(mayUseSystemArtwork(isUmtifyDownload = true))
        assertTrue(mayUseSystemArtwork(isUmtifyDownload = false))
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
    }
}
