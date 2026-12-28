package com.music.bitchord

import com.music.bitchord.data.model.Song
import com.music.bitchord.playback.ReplayResolution
import com.music.bitchord.playback.ReplaySourceResolution
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplaySourceResolutionTest {

    private fun song(
        videoId: String,
        title: String = "Patola",
        artist: String = "Artist",
        localUri: String? = null,
        localPath: String? = null,
        thumbnailUrl: String? = null,
    ) = Song(
        videoId = videoId,
        title = title,
        artist = artist,
        thumbnailUrl = thumbnailUrl,
        localUri = localUri,
        localPath = localPath,
    )

    private val download = song(
        "abcdefghijk",
        localUri = "content://media/external/audio/media/1",
    )
    private val cached = song("abcdefghijk")

    private fun decide(
        entry: Song,
        offline: Boolean,
        downloads: List<Song> = emptyList(),
        local: List<Song> = emptyList(),
        cachedPool: List<Song> = emptyList(),
    ) = ReplaySourceResolution.decide(entry, offline, downloads, local, cachedPool)

    @Test
    fun `deleted download streams online instead of naming the dead file`() {
        // Catalogue-id entry whose download file was deleted: no pool has
        // it, so online it streams with local fields stripped.
        val entry = download
        val decision = decide(entry, offline = false, cachedPool = listOf(cached))
        assertTrue(decision is ReplayResolution.Stream)
        val streamed = (decision as ReplayResolution.Stream).song
        assertEquals("abcdefghijk", streamed.videoId)
        assertNull(streamed.localUri)
        assertNull(streamed.localPath)
    }

    @Test
    fun `local-uri entry with the file gone searches the catalogue online`() {
        // The reported bug: the entry's identity IS the deleted file URI.
        val entry = song(
            "content://media/external/audio/media/1",
            localUri = "content://media/external/audio/media/1",
        )
        val decision = decide(entry, offline = false)
        assertTrue(decision is ReplayResolution.SearchCatalogue)
    }

    @Test
    fun `valid download or local copy wins online and offline`() {
        val entry = song("abcdefghijk")
        assertEquals(
            ReplayResolution.PlayOnDevice(download),
            decide(entry, offline = false, downloads = listOf(download)),
        )
        assertEquals(
            ReplayResolution.PlayOnDevice(download),
            decide(entry, offline = true, downloads = listOf(download)),
        )

        val localCopy = song(
            "content://media/external/audio/media/9",
            localUri = "content://media/external/audio/media/9",
            localPath = "/storage/emulated/0/Music/Patola.mp3",
        )
        val localEntry = song("content://media/external/audio/media/9")
        assertEquals(
            ReplayResolution.PlayOnDevice(localCopy),
            decide(localEntry, offline = true, local = listOf(localCopy)),
        )
    }

    @Test
    fun `title and artist finds a copy under a different identity`() {
        // Re-downloaded / moved: different URI, same recording.
        val moved = song(
            "content://media/external/audio/media/55",
            title = "Patola (Official Video)",
            localUri = "content://media/external/audio/media/55",
        )
        val entry = song("content://media/external/audio/media/1")
        assertEquals(
            ReplayResolution.PlayOnDevice(moved),
            decide(entry, offline = true, local = listOf(moved)),
        )
        assertEquals(
            ReplayResolution.PlayOnDevice(moved),
            decide(entry, offline = false, local = listOf(moved)),
        )

        // Same title, different artist is a different recording.
        val cover = song(
            "content://media/external/audio/media/56",
            artist = "Someone Else",
            localUri = "content://media/external/audio/media/56",
        )
        assertEquals(
            ReplayResolution.UnavailableOffline,
            decide(entry, offline = true, local = listOf(cover)),
        )
    }

    @Test
    fun `offline falls back to the cache, then to unavailable`() {
        val entry = song("abcdefghijk")
        assertEquals(
            ReplayResolution.PlayCached(cached),
            decide(entry, offline = true, cachedPool = listOf(cached)),
        )

        // Cached copy found by title + artist for a local-uri entry.
        val localEntry = song("content://media/external/audio/media/1")
        assertEquals(
            ReplayResolution.PlayCached(cached),
            decide(localEntry, offline = true, cachedPool = listOf(cached)),
        )

        // Nothing on the device: the only offline-unavailable case.
        assertEquals(
            ReplayResolution.UnavailableOffline,
            decide(entry, offline = true),
        )
        assertEquals(
            ReplayResolution.UnavailableOffline,
            decide(localEntry, offline = true),
        )
    }

    @Test
    fun `cover art prefers sidecar and embedded, drops stale files`() {
        val sidecar = "file:///data/files/download-artwork/abcdefghijk.jpg"
        assertEquals(
            sidecar,
            ReplaySourceResolution.chooseArtwork(
                sidecar = sidecar,
                embeddedOrCachedLocal = "local_art:///storage/Patola.mp3",
                matchedCopyArt = "https://example.com/a.jpg",
                cachedCopyArt = "https://example.com/b.jpg",
                entryArt = "https://example.com/c.jpg",
            ),
        )
        assertEquals(
            "local_art:///storage/Patola.mp3",
            ReplaySourceResolution.chooseArtwork(
                sidecar = null,
                embeddedOrCachedLocal = "local_art:///storage/Patola.mp3",
                matchedCopyArt = null,
                cachedCopyArt = null,
                entryArt = "file:///storage/deleted.jpg",
                entryArtFileExists = false,
            ),
        )
        // Cached thumbnail beats a stale entry file; blank/cache art never wins.
        assertEquals(
            "https://example.com/b.jpg",
            ReplaySourceResolution.chooseArtwork(
                sidecar = null,
                embeddedOrCachedLocal = "/data/cache/local_art_1.jpg",
                matchedCopyArt = "",
                cachedCopyArt = "https://example.com/b.jpg",
                entryArt = "file:///storage/deleted.jpg",
                entryArtFileExists = false,
            ),
        )
        // Online thumbnail is the last resort; a lone stale file is dropped.
        assertEquals(
            "https://example.com/c.jpg",
            ReplaySourceResolution.chooseArtwork(
                sidecar = null,
                embeddedOrCachedLocal = null,
                matchedCopyArt = null,
                cachedCopyArt = null,
                entryArt = "https://example.com/c.jpg",
            ),
        )
        assertNull(
            ReplaySourceResolution.chooseArtwork(
                sidecar = null,
                embeddedOrCachedLocal = null,
                matchedCopyArt = null,
                cachedCopyArt = null,
                entryArt = "file:///storage/deleted.jpg",
                entryArtFileExists = false,
            ),
        )
        // Online title+artist cover beats matched/entry thumbnails and
        // folder-grouped albumart never wins any slot.
        val online = "file:///data/files/online-art/abc.jpg"
        assertEquals(
            online,
            ReplaySourceResolution.chooseArtwork(
                sidecar = "content://media/external/audio/albumart/999",
                embeddedOrCachedLocal = null,
                matchedCopyArt = "https://example.com/a.jpg",
                cachedCopyArt = null,
                entryArt = "https://example.com/c.jpg",
                onlineArt = online,
            ),
        )
        assertEquals(
            "local_art:///storage/Patola.mp3",
            ReplaySourceResolution.chooseArtwork(
                sidecar = null,
                embeddedOrCachedLocal = "local_art:///storage/Patola.mp3",
                matchedCopyArt = null,
                cachedCopyArt = null,
                entryArt = null,
                onlineArt = online,
            ),
        )
    }

    @Test
    fun `fast stream skips pools for catalogue entry online`() {
        val entry = song("abcdefghijk", localUri = "content://media/external/audio/media/9")
        val fast = ReplaySourceResolution.fastStream(entry, isOffline = false, permanentSnapshot = emptyList())
        assertEquals("abcdefghijk", fast?.videoId)
        assertNull(fast?.localUri)
        // No snapshot yet: still streams, no scan in front of playback.
        assertEquals(
            "abcdefghijk",
            ReplaySourceResolution.fastStream(entry, false, null)?.videoId,
        )
    }

    @Test
    fun `fast stream yields to exact device copy and never runs offline or for device files`() {
        val entry = song("abcdefghijk")
        assertNull(ReplaySourceResolution.fastStream(entry, false, listOf(download)))
        assertNull(ReplaySourceResolution.fastStream(entry, true, emptyList()))
        assertNull(
            ReplaySourceResolution.fastStream(
                song("content://media/external/audio/media/1"), false, emptyList(),
            ),
        )
    }
}
